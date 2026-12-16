package com.vidzy.app.engine

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableIntStateOf
import androidx.documentfile.provider.DocumentFile
import com.vidzy.app.log.L
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Element type of a graph input or output, as the compiled NPU graph stores it. */
enum class DType(val bytes: Int) {
    FLOAT32(4), FLOAT16(2), INT32(4), INT64(8), UINT8(1), UINT16(2), INT8(1), INT16(2);
    companion object {
        fun of(s: String) = when (s.lowercase()) {
            "float32", "float" -> FLOAT32; "float16" -> FLOAT16; "int32" -> INT32; "int64" -> INT64
            "uint8" -> UINT8; "uint16" -> UINT16; "int8" -> INT8; "int16" -> INT16
            else -> throw IllegalArgumentException("unknown dtype $s")
        }
    }
}

/**
 * One tensor at a graph boundary. Quantized tensors ([DType.UINT8]/[DType.UINT16]/...) carry QNN's
 * encoding: real = (q + offset) · scale, with a negative offset.
 */
data class IoSpec(val name: String, val dtype: DType, val shape: LongArray, val scale: Double?, val offset: Double?) {
    val count: Int get() = shape.fold(1L) { a, b -> a * b }.toInt()
    val quantized get() = scale != null && dtype in setOf(DType.UINT8, DType.UINT16, DType.INT8, DType.INT16)

    companion object {
        fun parse(o: JSONObject) = IoSpec(
            o.getString("name"), DType.of(o.getString("dtype")),
            o.getJSONArray("shape").let { a -> LongArray(a.length()) { a.getLong(it) } },
            if (o.has("scale")) o.getDouble("scale") else null,
            if (o.has("offset")) o.getDouble("offset") else null,
        )
    }
}

/** A graph compiled for the NPU: an EPContext .onnx wrapper next to its QNN context binary. */
data class GraphSpec(val name: String, val onnx: String, val bin: String, val inputs: List<IoSpec>, val outputs: List<IoSpec>) {
    fun input(n: String) = inputs.firstOrNull { it.name == n }
}

/** [url]: where the file comes from when it isn't next to manifest.json (e.g. straight from Hugging Face). */
data class PackFile(val name: String, val size: Long, val sha256: String?, val url: String? = null)

/**
 * A model pack's manifest (manifest.json, written by convert/make_pack.py). It says which files
 * the pack has, which NPU graphs, and their tensors, so a pack can be added or updated without a
 * new app version.
 */
class Manifest(val json: JSONObject) {
    val id: String = json.getString("id")
    val title: String = json.optString("title", id)
    val version: String = json.optString("version", "1")
    val chip: String = json.optString("chip", "sm8750")
    val qairt: String = json.optString("qairt", "")
    val license: String = json.optString("license", "")
    val files: List<PackFile> = json.getJSONArray("files").let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { PackFile(it.getString("name"), it.getLong("size"), it.optString("sha256").ifEmpty { null }, it.optString("url").ifEmpty { null }) }
    }
    val graphs: Map<String, GraphSpec> = (json.optJSONObject("graphs") ?: JSONObject()).let { g ->
        g.keys().asSequence().associateWith { k ->
            val o = g.getJSONObject(k)
            fun list(key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map { IoSpec.parse(a.getJSONObject(it)) } }
            GraphSpec(k, o.getString("onnx"), o.getString("bin"), list("inputs"), list("outputs"))
        }
    }
    val totalBytes get() = files.sumOf { it.size }

    companion object {
        fun parse(text: String) = Manifest(JSONObject(text))
    }
}

/**
 * Model packs on the phone: `files/packs/<id>/`. Nothing ships inside the APK; a pack is
 * downloaded (resumable, each file checked by size and SHA-256) or imported from a folder.
 */
object Packs {
    const val NEODRAGON = "neodragon"
    val tick = mutableIntStateOf(0)

    fun dir(ctx: Context, id: String) = File(ctx.filesDir, "packs/$id").apply { mkdirs() }
    fun file(ctx: Context, id: String, name: String) = File(dir(ctx, id), name)

    fun manifest(ctx: Context, id: String): Manifest? =
        file(ctx, id, "manifest.json").takeIf { it.exists() }?.let { runCatching { Manifest.parse(it.readText()) }.getOrNull() }

    sealed class State {
        data object Missing : State()
        data class Partial(val haveBytes: Long, val totalBytes: Long, val missing: List<String>) : State()
        data class Ready(val manifest: Manifest, val bytes: Long) : State()
    }

    /** Size check only (fast); the SHA-256 is checked once, right after each download or import. */
    fun state(ctx: Context, id: String): State {
        val m = manifest(ctx, id) ?: return State.Missing
        val missing = m.files.filter { file(ctx, id, it.name).length() != it.size }.map { it.name }
        val have = m.files.sumOf { minOf(file(ctx, id, it.name).length(), it.size) }
        return if (missing.isEmpty()) State.Ready(m, m.totalBytes) else State.Partial(have, m.totalBytes, missing)
    }

    fun delete(ctx: Context, id: String) {
        val bytes = dir(ctx, id).walkBottomUp().filter { it.isFile }.sumOf { it.length() }
        dir(ctx, id).deleteRecursively()
        L.i("pack", "deleted pack $id (${bytes shr 20} MB)")
        tick.intValue++
    }

    fun diskBytes(ctx: Context, id: String) = dir(ctx, id).walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    // ---- download ---------------------------------------------------------------------------

    data class Progress(val file: String, val fileIndex: Int, val files: Int, val done: Long, val total: Long)

    /**
     * Downloads the pack whose manifest is at `<baseUrl>/manifest.json`. Files already complete are
     * kept; a partial file continues from where it stopped (HTTP Range). Throws on any failure.
     */
    fun download(ctx: Context, id: String, baseUrl: String, cancelled: () -> Boolean, onProgress: (Progress) -> Unit) {
        val base = baseUrl.trimEnd('/')
        L.i("download", "pack $id: fetching manifest")
        val mText = String(fetchSmall("$base/manifest.json"))
        downloadManifest(ctx, id, mText, base, cancelled, onProgress)
    }

    /**
     * Downloads every file the manifest [mText] lists: from its own `url`, or else from
     * `<base>/<name>`. The manifest is saved only once every file is complete and checked.
     */
    fun downloadManifest(ctx: Context, id: String, mText: String, base: String?, cancelled: () -> Boolean, onProgress: (Progress) -> Unit) {
        val m = Manifest.parse(mText)
        require(m.id == id) { "החבילה בכתובת היא '${m.id}', לא '$id'" }
        val free = ctx.filesDir.usableSpace
        val need = m.files.sumOf { maxOf(0L, it.size - file(ctx, id, it.name).length()) }
        if (need > free - (500L shl 20)) throw IllegalStateException("אין מספיק מקום: צריך ${need shr 20} MB, פנויים ${free shr 20} MB")
        file(ctx, id, "manifest.json.new").writeText(mText)
        var done = m.files.sumOf { minOf(file(ctx, id, it.name).length(), it.size) }
        L.i("download", "pack $id v${m.version}: ${m.files.size} files, ${m.totalBytes shr 20} MB, ${need shr 20} MB to fetch")
        for ((i, f) in m.files.withIndex()) {
            val out = file(ctx, id, f.name)
            if (out.length() == f.size && verified(ctx, id, f)) continue
            if (shareFrom(ctx, id, f)) { done += f.size; continue }
            if (out.length() > f.size) out.delete()
            var attempt = 0
            while (true) {
                if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("download cancelled")
                try {
                    val before = out.length()
                    if (before > 0) L.i("download", "resume ${f.name} at ${before shr 20} MB")
                    fetchTo(f.url ?: "$base/${f.name}", out, f.size, cancelled) { n -> onProgress(Progress(f.name, i, m.files.size, done + n, m.totalBytes)) }
                    done += f.size - before
                    break
                } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
                catch (e: Exception) {
                    attempt++
                    L.w("download", "${f.name} attempt $attempt failed: ${e.message}")
                    if (attempt >= 4) throw e
                    Thread.sleep(2000L * attempt)
                }
            }
            if (!verified(ctx, id, f, force = true)) {
                out.delete()
                throw IllegalStateException("הקובץ ${f.name} הגיע פגום (בדיקת תקינות נכשלה), יורד מחדש בניסיון הבא")
            }
        }
        file(ctx, id, "manifest.json.new").renameTo(file(ctx, id, "manifest.json"))
        L.i("download", "pack $id ready")
        tick.intValue++
    }

    /**
     * The same file (same size and SHA-256, already checked) in another pack, e.g. the umT5 text
     * encoder both Wan models use: hard-linked instead of downloaded again. Deleting one pack
     * leaves the other's copy intact.
     */
    private fun shareFrom(ctx: Context, id: String, f: PackFile): Boolean {
        val sha = f.sha256 ?: return false
        val root = File(ctx.filesDir, "packs")
        val src = root.listFiles()?.filter { it.isDirectory && it.name != id }?.map { File(it, f.name) }?.firstOrNull { cand ->
            cand.length() == f.size && File(cand.parentFile, ".ok_${f.name}").let { it.exists() && it.readText() == "${f.size}:$sha" }
        } ?: return false
        val out = file(ctx, id, f.name)
        out.delete()
        return try {
            android.system.Os.link(src.absolutePath, out.absolutePath)
            File(dir(ctx, id), ".ok_${f.name}").writeText("${f.size}:$sha")
            L.i("download", "${f.name}: linked from ${src.parentFile?.name} (no download)")
            true
        } catch (e: Exception) {
            L.w("download", "${f.name}: could not link from ${src.parentFile?.name}: ${e.message}")
            false
        }
    }

    /** SHA-256 check, remembered per file (a marker with the size and hash) so it runs once. */
    private fun verified(ctx: Context, id: String, f: PackFile, force: Boolean = false): Boolean {
        val out = file(ctx, id, f.name)
        if (out.length() != f.size) return false
        if (f.sha256 == null) return true
        val mark = File(dir(ctx, id), ".ok_${f.name}")
        if (!force && mark.exists() && mark.readText() == "${f.size}:${f.sha256}") return true
        val t0 = System.currentTimeMillis()
        val h = sha256(out)
        val ok = h.equals(f.sha256, ignoreCase = true)
        if (ok) mark.writeText("${f.size}:${f.sha256}")
        else L.e("download", "hash mismatch ${f.name}: got $h")
        L.d("download", "sha256 ${f.name} ${System.currentTimeMillis() - t0} ms")
        return ok
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered(1 shl 20).use { s ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun open(url: String, from: Long): HttpURLConnection {
        var u = url
        repeat(6) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20000; c.readTimeout = 30000
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val code = c.responseCode
            if (code in 300..399) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); return@repeat }
            return c
        }
        throw IllegalStateException("too many redirects")
    }

    private fun fetchSmall(url: String): ByteArray {
        val c = open(url, 0)
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode} ל-${url.substringAfterLast('/')}")
            return c.inputStream.readBytes()
        } finally { c.disconnect() }
    }

    private fun fetchTo(url: String, out: File, size: Long, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        val from = out.length()
        val c = open(url, from)
        try {
            val code = c.responseCode
            val append = code == 206
            if (code != 200 && code != 206) throw IllegalStateException("HTTP $code")
            RandomAccessFile(out, "rw").use { raf ->
                if (append) raf.seek(from) else raf.setLength(0)
                var have = if (append) from else 0L
                val buf = ByteArray(1 shl 18)
                var last = 0L
                c.inputStream.use { ins ->
                    while (true) {
                        if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("download cancelled")
                        val n = ins.read(buf); if (n < 0) break
                        raf.write(buf, 0, n); have += n
                        if (have - last > (4 shl 20)) { last = have; progress(have - from) }
                    }
                }
                if (have != size) throw IllegalStateException("התקבלו ${have} מתוך ${size} בתים")
            }
        } finally { c.disconnect() }
    }

    // ---- import from a folder ---------------------------------------------------------------

    /** Copies a pack from a folder the user picked (e.g. copied to the phone over USB). */
    fun importFolder(ctx: Context, id: String, tree: Uri, onProgress: (Progress) -> Unit) {
        val root = DocumentFile.fromTreeUri(ctx, tree) ?: throw IllegalStateException("לא ניתן לפתוח את התיקייה")
        val mf = root.findFile("manifest.json") ?: throw IllegalStateException("אין בתיקייה manifest.json")
        val mText = ctx.contentResolver.openInputStream(mf.uri)!!.use { String(it.readBytes()) }
        val m = Manifest.parse(mText)
        require(m.id == id) { "החבילה בתיקייה היא '${m.id}', לא '$id'" }
        L.i("import", "pack $id from folder: ${m.files.size} files")
        var done = 0L
        for ((i, f) in m.files.withIndex()) {
            val out = file(ctx, id, f.name)
            if (out.length() == f.size && verified(ctx, id, f)) { done += f.size; continue }
            val src = root.findFile(f.name) ?: throw IllegalStateException("חסר בתיקייה: ${f.name}")
            ctx.contentResolver.openInputStream(src.uri)!!.use { ins ->
                out.outputStream().use { os ->
                    val buf = ByteArray(1 shl 20); var n: Int; var w = 0L
                    while (ins.read(buf).also { n = it } >= 0) {
                        os.write(buf, 0, n); w += n
                        if (w % (32 shl 20) < n) onProgress(Progress(f.name, i, m.files.size, done + w, m.totalBytes))
                    }
                }
            }
            done += f.size
            if (!verified(ctx, id, f, force = true)) throw IllegalStateException("הקובץ ${f.name} פגום")
        }
        file(ctx, id, "manifest.json").writeText(mText)
        L.i("import", "pack $id ready")
        tick.intValue++
    }

}
