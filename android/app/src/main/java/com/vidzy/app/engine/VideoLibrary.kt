package com.vidzy.app.engine

import android.content.Context
import android.media.MediaMetadataRetriever
import com.vidzy.app.log.L
import com.vidzy.app.log.RunRec
import org.json.JSONObject
import java.io.File

/**
 * Every video the app made, kept in files/videos as <run id>.mp4. Next to each one a small
 * <run id>.json holds what the list shows (prompt, model, from a benchmark or not). The prompt
 * stays inside the app's private folder: it is the user's own text, never written to the logs
 * unless they allowed it (see Prefs.promptForLog), and reports do not include this folder.
 * Videos made before the .json existed fall back to their run record.
 */
object VideoLibrary {
    /**
     * What a result was made with. [setting]: Wan preset id or Neodragon quality name (null for
     * FastWan); [mode]: "text", or "image" when it started from a picture (not kept); [totalMs]: the
     * whole run. Files from before these fields existed have them null.
     */
    data class Meta(val prompt: String?, val model: String?, val bench: Boolean, val seed: Long? = null,
                    val setting: String? = null, val mode: String? = null, val totalMs: Long? = null)

    data class Item(
        val file: File,
        val prompt: String?,
        val model: String?,
        val bench: Boolean,
        val created: Long,
        val bytes: Long,
        val seed: Long? = null,
        val setting: String? = null,
        val mode: String? = null,
        val totalMs: Long? = null,
    ) { val isImage get() = VideoLibrary.isImage(file) }

    /** Image mode saves PNGs next to the videos. */
    fun isImage(f: File) = f.extension.equals("png", ignoreCase = true) || isGif(f)
    /** post-export: the editor can save a GIF; the phone's gallery treats it as an image. */
    fun isGif(f: File) = f.extension.equals("gif", ignoreCase = true)
    fun isMedia(f: File) = f.isFile && f.length() > 0 && (f.name.endsWith(".mp4") || isImage(f))
    fun mime(f: File) = if (isGif(f)) "image/gif" else if (isImage(f)) "image/png" else "video/mp4"

    fun dir(ctx: Context) = File(ctx.filesDir, "videos")
    fun metaFile(video: File) = File(video.parentFile, video.nameWithoutExtension + ".json")

    fun writeMeta(video: File, prompt: String, model: String, bench: Boolean = false, seed: Long? = null,
                  setting: String? = null, mode: String? = null, totalMs: Long? = null) {
        runCatching {
            metaFile(video).writeText(metaJson(Meta(prompt, model, bench, seed, setting, mode, totalMs)))
        }.onFailure { L.w("videos", "could not write details for ${video.name}: ${it.javaClass.simpleName}") }
    }

    internal fun metaJson(m: Meta): String = JSONObject().put("prompt", m.prompt).put("model", m.model).put("bench", m.bench).apply {
        m.seed?.let { put("seed", it) }; m.setting?.let { put("setting", it) }
        m.mode?.let { put("mode", it) }; m.totalMs?.let { put("total_ms", it) }
    }.toString()

    /** Reads every version of the file: missing fields stay null. */
    internal fun parseMeta(text: String): Meta? = runCatching {
        val o = JSONObject(text)
        fun long(k: String) = if (o.has(k) && !o.isNull(k)) o.optLong(k, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE } else null
        fun str(k: String) = if (o.has(k) && !o.isNull(k)) o.optString(k).ifBlank { null } else null
        Meta(str("prompt"), str("model"), o.optBoolean("bench", false), long("seed"), str("setting"), str("mode"), long("total_ms"))
    }.getOrNull()

    fun readMeta(video: File): Meta? = runCatching { parseMeta(metaFile(video).readText()) }.getOrNull()

    /** Prompt as the run record has it, unless the log only kept its length and hash. */
    internal fun promptFromRun(r: RunRec?): String? =
        (r?.params?.get("prompt") as? String)?.takeIf { it.isNotBlank() && !it.startsWith("len=") }

    /** Newest first. [runs] lets old videos (no .json) show their model and prompt. */
    fun list(ctx: Context, runs: List<RunRec>): List<Item> {
        val byId = runs.associateBy { it.id }
        return dir(ctx).listFiles { f -> isMedia(f) }.orEmpty()
            .map { f ->
                val m = readMeta(f)
                val r = byId[f.nameWithoutExtension]
                // Older files: seed, setting and time come from the run record when it is still there.
                val p = r?.params.orEmpty()
                val runSetting = (p["preset"] ?: p["quality"])?.toString()
                Item(f, m?.prompt ?: promptFromRun(r), m?.model ?: r?.model, m?.bench ?: (r?.kind == "benchmark"),
                    r?.start ?: f.lastModified(), f.length(),
                    seed = m?.seed ?: (p["seed"] as? Number)?.toLong(),
                    setting = m?.setting ?: runSetting,
                    mode = m?.mode ?: (p["mode"] as? String)?.takeIf { r?.kind == "generate" && it in setOf("text", "image") && !isImage(f) },
                    totalMs = m?.totalMs ?: r?.takeIf { it.status == com.vidzy.app.log.Status.OK }?.totalMs?.takeIf { it > 0 })
            }
            .sortedByDescending { it.created }
    }

    fun durationMs(f: File): Long? = runCatching {
        MediaMetadataRetriever().use { it.setDataSource(f.path); it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() }
    }.getOrNull()

    fun delete(item: File): Boolean {
        metaFile(item).delete()
        val ok = item.delete()
        L.i("videos", "${if (isImage(item)) "image" else "video"} ${item.name} deleted by user (ok=$ok)")
        return ok
    }
}
