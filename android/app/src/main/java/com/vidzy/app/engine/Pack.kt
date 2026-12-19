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
    fun file(ctx: Context, id: String, name: String) = File(dir(ctx, id), safeName(name))

    /**
     * A file name inside a pack may hold folders ("dit/c0/model.bin", FastWan), never ".." or a
     * leading "/", so a manifest can't write outside its pack.
     */
    fun safeName(name: String): String {
        require(name.isNotEmpty() && !name.startsWith("/") && name.split('/').none { it == ".." || it.isEmpty() }) { "שם קובץ לא תקין בחבילה: $name" }
        return name
    }

    /** The marker that remembers a file's SHA-256 check (one flat name, also for files in folders). */
    fun okMark(packDir: File, name: String) = File(packDir, ".ok_" + name.replace('/', '_'))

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
        // Bytes counted as done: every file's bytes on disk, up to its size. While a file is fetched,
        // the progress is the other files' share plus this file's bytes, so retries and a server
        // that restarts the file (200 instead of 206) don't make the bar jump or go backwards.
        var done = m.files.sumOf { Dl.counted(file(ctx, id, it.name).length(), it.size) }
        L.i("download", "pack $id v${m.version}: ${m.files.size} files, ${m.totalBytes shr 20} MB, ${need shr 20} MB to fetch")
        for ((i, f) in m.files.withIndex()) {
            val out = file(ctx, id, f.name)
            out.parentFile?.mkdirs()
            if (out.length() == f.size && verified(ctx, id, f)) continue
            val others = done - Dl.counted(out.length(), f.size)
            if (shareFrom(ctx, id, f)) { done = others + f.size; continue }
            var attempt = 0
            while (true) {
                if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("ההורדה בוטלה")
                val start = Dl.resumeFrom(out.length(), f.size)
                if (start == 0L && out.exists()) out.delete()
                try {
                    if (start > 0) L.i("download", "resume ${f.name} at ${start shr 20} MB")
                    fetchTo(f.url ?: "$base/${f.name}", f.name, out, f.size, cancelled) { have ->
                        onProgress(Progress(f.name, i, m.files.size, others + have, m.totalBytes))
                    }
                    break
                } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
                catch (e: Exception) {
                    if (Dl.isNoSpace(e)) { L.e("download", "${f.name}: disk full", e); throw IllegalStateException(Dl.NO_SPACE, e) }
                    if (e is HttpError && !Dl.retryable(e.code)) throw IllegalStateException(e.message, e)
                    // A try that brought new bytes starts the count again: a long download over a
                    // shaky connection is not given up after a few drops.
                    attempt = if (out.length() > start) 1 else attempt + 1
                    L.w("download", "${f.name} attempt $attempt failed: ${e.message}")
                    if (attempt >= Dl.MAX_TRIES_WITHOUT_PROGRESS)
                        throw IllegalStateException("ההורדה של ${f.name} נכשלה כמה פעמים ברצף (${e.message}). מה שכבר ירד נשמר, ואפשר להמשיך אחר כך", e)
                    sleep(Dl.backoffMs(attempt), cancelled)
                }
            }
            done = others + f.size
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
        val src = root.listFiles()?.filter { it.isDirectory && it.name != id }?.firstOrNull { d ->
            File(d, f.name).length() == f.size && okMark(d, f.name).let { it.exists() && it.readText() == "${f.size}:$sha" }
        }?.let { File(it, f.name) } ?: return false
        val out = file(ctx, id, f.name)
        out.delete()
        out.parentFile?.mkdirs()
        return try {
            android.system.Os.link(src.absolutePath, out.absolutePath)
            okMark(dir(ctx, id), f.name).writeText("${f.size}:$sha")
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
        val mark = okMark(dir(ctx, id), f.name)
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
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) throw HttpError(code, "השרת הפנה להורדה בלי כתובת (HTTP $code)")
                u = URL(URL(u), loc).toString(); return@repeat
            }
            return c
        }
        throw HttpError(310, "יותר מדי הפניות בדרך לקובץ")
    }

    private fun fetchSmall(url: String): ByteArray {
        val c = open(url, 0)
        try {
            if (c.responseCode != 200) throw HttpError(c.responseCode, Dl.httpMessage(c.responseCode, url.substringAfterLast('/')))
            return c.inputStream.readBytes()
        } finally { c.disconnect() }
    }

    /** Waits [ms], but returns as soon as the user cancels. */
    private fun sleep(ms: Long, cancelled: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("ההורדה בוטלה")
            Thread.sleep(250)
        }
    }

    /** Fetches [url] into [out] from its current length; [progress] gets this file's bytes so far. */
    private fun fetchTo(url: String, name: String, out: File, size: Long, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        val from = out.length()
        val c = open(url, from)
        try {
            val code = c.responseCode
            if (code == 416 && from > 0) out.delete()  // the next try starts from 0
            if (code != 200 && code != 206) throw HttpError(code, Dl.httpMessage(code, name))
            val append = code == 206
            RandomAccessFile(out, "rw").use { raf ->
                if (append) raf.seek(from) else raf.setLength(0)
                var have = if (append) from else 0L
                progress(have)
                val buf = ByteArray(1 shl 18)
                var last = have
                c.inputStream.use { ins ->
                    while (true) {
                        if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("ההורדה בוטלה")
                        val n = ins.read(buf); if (n < 0) break
                        raf.write(buf, 0, n); have += n
                        if (have - last > (4 shl 20)) { last = have; progress(have) }
                    }
                }
                progress(have)
                if (have != size) throw IllegalStateException("התקבלו ${have} מתוך ${size} בתים")
            }
        } finally { c.disconnect() }
    }

    // ---- import from a folder ---------------------------------------------------------------

    /** Copies a pack from a folder the user picked (e.g. copied to the phone over USB). */
    fun importFolder(ctx: Context, id: String, tree: Uri, cancelled: () -> Boolean, onProgress: (Progress) -> Unit) {
        val root = DocumentFile.fromTreeUri(ctx, tree) ?: throw IllegalStateException("לא ניתן לפתוח את התיקייה")
        val mf = root.findFile("manifest.json") ?: throw IllegalStateException("אין בתיקייה manifest.json")
        fun open(d: DocumentFile) = ctx.contentResolver.openInputStream(d.uri)
            ?: throw IllegalStateException("לא ניתן לקרוא את ${d.name} מהתיקייה")
        val mText = open(mf).use { String(it.readBytes()) }
        val m = runCatching { Manifest.parse(mText) }.getOrElse { throw IllegalStateException("הקובץ manifest.json בתיקייה פגום: ${it.message}", it) }
        require(m.id == id) { "החבילה בתיקייה היא '${m.id}', לא '$id'" }
        val todo = m.files.filterNot { file(ctx, id, it.name).length() == it.size && verified(ctx, id, it) }
        val need = todo.sumOf { it.size }
        val free = ctx.filesDir.usableSpace
        if (need > free - (500L shl 20)) throw IllegalStateException("אין מספיק מקום: צריך ${need shr 20} MB, פנויים ${free shr 20} MB")
        // The old manifest goes first: a half-copied pack must not look installed.
        if (todo.isNotEmpty()) file(ctx, id, "manifest.json").delete()
        L.i("import", "pack $id from folder: ${m.files.size} files, ${todo.size} to copy (${need shr 20} MB)")
        var done = m.totalBytes - need
        for ((i, f) in m.files.withIndex()) {
            if (f !in todo) continue
            if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("הייבוא בוטל")
            val out = file(ctx, id, f.name)
            out.parentFile?.mkdirs()
            val src = f.name.split('/').fold<String, DocumentFile?>(root) { d, part -> d?.findFile(part) }
                ?: throw IllegalStateException("חסר בתיקייה: ${f.name}")
            try {
                open(src).use { ins ->
                    out.outputStream().use { os ->
                        val buf = ByteArray(1 shl 20); var n: Int; var w = 0L
                        while (ins.read(buf).also { n = it } >= 0) {
                            if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("הייבוא בוטל")
                            os.write(buf, 0, n); w += n
                            if (w % (32 shl 20) < n) onProgress(Progress(f.name, i, m.files.size, done + minOf(w, f.size), m.totalBytes))
                        }
                    }
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) { out.delete(); throw e }
            catch (e: Exception) {
                out.delete()
                if (Dl.isNoSpace(e)) throw IllegalStateException("אין מספיק מקום פנוי בטלפון כדי לסיים את הייבוא", e)
                throw e
            }
            done += f.size
            if (!verified(ctx, id, f, force = true)) throw IllegalStateException("הקובץ ${f.name} פגום")
        }
        file(ctx, id, "manifest.json").writeText(mText)
        L.i("import", "pack $id ready")
        tick.intValue++
    }

}
