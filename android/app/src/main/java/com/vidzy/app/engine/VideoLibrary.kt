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
    data class Meta(val prompt: String?, val model: String?, val bench: Boolean)

    data class Item(
        val file: File,
        val prompt: String?,
        val model: String?,
        val bench: Boolean,
        val created: Long,
        val bytes: Long,
    ) { val isImage get() = VideoLibrary.isImage(file) }

    /** Image mode saves PNGs next to the videos. */
    fun isImage(f: File) = f.extension.equals("png", ignoreCase = true) || isGif(f)
    /** post-export: the editor can save a GIF; the phone's gallery treats it as an image. */
    fun isGif(f: File) = f.extension.equals("gif", ignoreCase = true)
    fun isMedia(f: File) = f.isFile && f.length() > 0 && (f.name.endsWith(".mp4") || isImage(f))
    fun mime(f: File) = if (isGif(f)) "image/gif" else if (isImage(f)) "image/png" else "video/mp4"

    fun dir(ctx: Context) = File(ctx.filesDir, "videos")
    fun metaFile(video: File) = File(video.parentFile, video.nameWithoutExtension + ".json")

    fun writeMeta(video: File, prompt: String, model: String, bench: Boolean = false) {
        runCatching {
            metaFile(video).writeText(JSONObject().put("prompt", prompt).put("model", model).put("bench", bench).toString())
        }.onFailure { L.w("videos", "could not write details for ${video.name}: ${it.javaClass.simpleName}") }
    }

    fun readMeta(video: File): Meta? = runCatching {
        val o = JSONObject(metaFile(video).readText())
        Meta(o.optString("prompt").ifBlank { null }, o.optString("model").ifBlank { null }, o.optBoolean("bench", false))
    }.getOrNull()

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
                Item(f, m?.prompt ?: promptFromRun(r), m?.model ?: r?.model, m?.bench ?: (r?.kind == "benchmark"),
                    r?.start ?: f.lastModified(), f.length())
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
