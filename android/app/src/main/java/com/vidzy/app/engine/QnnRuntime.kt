package com.vidzy.app.engine

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.BuildConfig
import com.vidzy.app.Prefs
import com.vidzy.app.log.L
import java.io.File
import java.security.MessageDigest

/**
 * Which QNN runtime the in-process runner (Neodragon) opens.
 *
 * Neodragon's context binaries were compiled with QAIRT 2.49; the app ships the 2.51 runtime
 * (the qnn-runtime AAR, in nativeLibraryDir) because FastWan's binaries need 2.51. A newer runtime
 * loads older binaries, but the reference app ran these exact binaries on the matching 2.49
 * runtime. So the CI also bundles QAIRT 2.49's four runtime files as assets
 * (native/fetch_qnn_runtime.py: libQnnHtp, libQnnSystem, libQnnHtpV79Stub, libQnnHtpV79Skel),
 * they are copied to files/qnn_runtime/<version>/ on first use, and the runner opens them by path:
 *  - the stub is dlopen'd first by absolute path, so libQnnHtp's own dlopen("libQnnHtpV79Stub.so")
 *    resolves to it and not to the app's 2.51 stub (bionic matches loaded libraries by soname);
 *  - ADSP_LIBRARY_PATH starts with that folder, so the DSP loads the 2.49 skel.
 *
 * One process can hold only one of the two: once 2.49 is loaded, ONNX Runtime's QNN EP (FastWan,
 * converted packs) would get 2.49 too (it opens "libQnnHtp.so" by bare name), so it refuses
 * ([beforeOrtQnn]) and the user restarts the app; and once ORT has loaded 2.51, Neodragon uses
 * 2.51 for the rest of the process. With FastWan installed 2.51 is used for both, so the model lab
 * and "continue the video" work after a Neodragon video without a restart. If the app dies while 2.49 starts, or 2.49 fails to start,
 * the option is turned off (Settings > מנוע).
 */
object QnnRuntime {
    /** QAIRT version Neodragon's binaries were compiled with (huggingface.co/AbrahamPJ/neodragon-npu-s25u). */
    const val NEODRAGON = "2.49.0.260730"
    /** The app's own runtime (qnn-runtime AAR). */
    val APP: String get() = BuildConfig.QNN_VERSION
    /** Assets folder the CI fills; absent in local builds (no access to Qualcomm's download site). */
    const val ASSETS = "qnn_runtime"
    const val MANIFEST = "manifest.txt"
    const val STUB = "libQnnHtpV79Stub.so"

    data class Entry(val sha256: String, val size: Long, val name: String)
    data class Choice(val version: String, val why: String)

    /** Version opened in this process (null before). */
    @Volatile var active: String? = null; private set
    /** The backend's build id as it reports itself. */
    @Volatile var buildId: String = ""; private set
    /** ONNX Runtime's QNN EP was used in this process (it loaded the app's 2.51). */
    @Volatile var ortQnnUsed = false; private set
    /** Last outcome for the settings screen ("" until the NPU runner started). */
    var note by mutableStateOf(""); private set

    const val RESTART = "Neodragon פתח בתהליך הזה את ספריות ה-NPU של גרסה 2.49, ו-FastWan צריך את 2.51. " +
        "צריך לסגור את האפליקציה (גם מרשימת האפליקציות האחרונות) ולפתוח אותה שוב, ואז להריץ את FastWan"

    /** Pure: which runtime the runner opens now. */
    fun choose(enabled: Boolean, bundled: Boolean, ortQnnUsed: Boolean, crashedBefore: Boolean, fastWan: Boolean = false): Choice = when {
        crashedBefore -> Choice(APP, "the app stopped while the $NEODRAGON runtime was starting last time; option turned off")
        !enabled -> Choice(APP, "matching runtime off in settings")
        !bundled -> Choice(APP, "this build has no $NEODRAGON runtime (it is bundled by CI only)")
        ortQnnUsed -> Choice(APP, "ONNX Runtime already loaded the $APP runtime in this process")
        fastWan -> Choice(APP, "FastWan is installed and needs $APP: one runtime for both, so neither asks for a restart")
        else -> Choice(NEODRAGON, "matches the QAIRT that compiled Neodragon's binaries")
    }

    /** Pure: "sha256 size name" per line ('#' comments). */
    fun parseManifest(text: String): List<Entry> = text.lines().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { l ->
            val p = l.split(Regex("\\s+"), limit = 3)
            require(p.size == 3 && p[0].length == 64 && p[2].isNotBlank() && !p[2].contains('/')) { "bad manifest line: $l" }
            Entry(p[0].lowercase(), p[1].toLong(), p[2])
        }

    /** Pure: the manifest has everything the runner needs. */
    fun complete(entries: List<Entry>): Boolean =
        listOf("libQnnHtp.so", "libQnnSystem.so", STUB, "libQnnHtpV79Skel.so").all { n -> entries.any { it.name == n } }

    /** Called before ORT creates a QNN EP session. */
    fun beforeOrtQnn() {
        if (active == NEODRAGON) throw IllegalStateException(RESTART)
        ortQnnUsed = true
    }

    private fun marker(ctx: Context) = File(ctx.filesDir, "qnn_runtime_starting")

    private fun manifest(ctx: Context): List<Entry>? = runCatching {
        ctx.assets.open("$ASSETS/$NEODRAGON/$MANIFEST").bufferedReader().use { parseManifest(it.readText()) }
    }.getOrNull()?.takeIf(::complete)

    /**
     * Copies the bundled runtime to files/qnn_runtime/<version>/ (once; each file's SHA-256 is
     * checked against the manifest the CI wrote). Returns the folder.
     */
    private fun install(ctx: Context, entries: List<Entry>): File {
        val dir = File(ctx.filesDir, "$ASSETS/$NEODRAGON").apply { mkdirs() }
        for (e in entries) {
            val f = File(dir, e.name)
            val ok = File(dir, ".ok_${e.name}")
            if (f.length() == e.size && ok.exists() && ok.readText() == e.sha256) continue
            val tmp = File(dir, e.name + ".part")
            val md = MessageDigest.getInstance("SHA-256")
            ctx.assets.open("$ASSETS/$NEODRAGON/${e.name}").use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n); out.write(buf, 0, n) }
                }
            }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (sha != e.sha256 || tmp.length() != e.size) { tmp.delete(); error("${e.name}: copy does not match the manifest") }
            if (!tmp.renameTo(f)) error("${e.name}: rename failed")
            ok.writeText(e.sha256)
        }
        L.i("qnn", "runtime $NEODRAGON ready in $dir", extra = mapOf("files" to entries.joinToString(",") { "${it.name}:${it.size}" }))
        return dir
    }

    /**
     * Opens the QNN backend for the raw runner (once per process, from [QnnNative.check]).
     * Returns null when ready, else a Hebrew reason.
     */
    fun open(ctx: Context, appDir: String): String? {
        val crashed = marker(ctx).exists()
        if (crashed) {
            marker(ctx).delete()
            if (Prefs.qnnMatchNeodragon) Prefs.saveQnnMatchNeodragon(false)
            note = "האפליקציה נסגרה בזמן שספריות ה-NPU של 2.49 עלו, ולכן הן כובו. אפשר להפעיל אותן שוב כאן."
        }
        val entries = manifest(ctx)
        val c = choose(Prefs.qnnMatchNeodragon, entries != null, ortQnnUsed, crashed, Packs.state(ctx, Models.FASTWAN.id) is Packs.State.Ready)
        L.i("qnn", "runtime choice: ${c.version} (${c.why})")
        if (c.version == NEODRAGON && entries != null) {
            val dir = try { install(ctx, entries) } catch (e: Exception) {
                L.w("qnn", "runtime $NEODRAGON could not be installed (${e.message}); using $APP"); null
            }
            if (dir != null) {
                // The fastrpc layer may read ADSP_LIBRARY_PATH as soon as the stub pulls it in,
                // so it is set before the stub loads (native init sets the same value again).
                android.system.Os.setenv("ADSP_LIBRARY_PATH", "${dir.path};/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp", true)
                marker(ctx).writeText("${BuildConfig.VERSION_CODE}")
                if (!QnnNative.preload(File(dir, STUB).path)) {
                    // Nothing of 2.49 is loaded yet: the app's own runtime can still open cleanly.
                    marker(ctx).delete()
                    L.w("qnn", "runtime $NEODRAGON: stub did not load (${QnnNative.lastError().take(200)}); using $APP")
                } else {
                    val t0 = System.nanoTime()
                    val ok = QnnNative.init("${dir.path}/libQnnHtp.so", "${dir.path}/libQnnSystem.so", dir.path)
                    marker(ctx).delete()
                    if (ok) return opened(NEODRAGON, (System.nanoTime() - t0) / 1_000_000)
                    // 2.49's stub is in the process now: 2.51 can't start cleanly until a restart.
                    val err = QnnNative.lastError().take(160)
                    Prefs.saveQnnMatchNeodragon(false)
                    note = "ספריות ה-NPU של 2.49 לא עלו ($err), ולכן כובו."
                    L.w("qnn", "runtime $NEODRAGON failed to start: $err; turned off")
                    return "ה-NPU לא עלה עם ספריות 2.49 ($err). הן כובו בהגדרות; צריך לסגור את האפליקציה ולפתוח אותה שוב"
                }
            }
        }
        val t0 = System.nanoTime()
        return if (QnnNative.init("$appDir/libQnnHtp.so", "$appDir/libQnnSystem.so", appDir)) opened(APP, (System.nanoTime() - t0) / 1_000_000)
        else "ה-NPU לא עלה (${QnnNative.lastError().take(160)}). אפשר לנסות שוב אחרי הפעלה מחדש של האפליקציה"
    }

    private fun opened(version: String, ms: Long): String? {
        active = version
        buildId = runCatching { QnnNative.backendBuildId() }.getOrDefault("")
        if (note.isBlank() || version == NEODRAGON) note = "ספריות ה-NPU של Neodragon: $version"
        L.i("qnn", "runtime $version opened in $ms ms", extra = mapOf("runtime" to version, "build_id" to buildId, "init_ms" to ms))
        return null
    }
}
