package com.vidzy.app.post

import com.vidzy.app.engine.VideoLibrary
import org.json.JSONObject
import java.io.File

/**
 * What the gallery needs to know about an edited file, kept in the same small .json the library
 * writes for every video (the library ignores the fields it does not know).
 */
data class PostMeta(
    /** What was done, in Hebrew ("בומרנג · לאורך"), or null for an original. */
    val edit: String? = null,
    /** The file it was made from (its name only). */
    val source: String? = null,
    /** How many continuations were already joined to this video. */
    val extensions: Int = 0,
) {
    companion object {
        fun read(f: File): PostMeta = runCatching {
            val o = JSONObject(VideoLibrary.metaFile(f).readText())
            PostMeta(o.optString("edit").ifBlank { null }, o.optString("source").ifBlank { null }, o.optInt("extensions", 0))
        }.getOrDefault(PostMeta())

        fun write(f: File, prompt: String?, model: String?, m: PostMeta) {
            VideoLibrary.metaFile(f).writeText(JSONObject().put("prompt", prompt ?: "").put("model", model ?: "").put("bench", false)
                .put("edit", m.edit ?: "").put("source", m.source ?: "").put("extensions", m.extensions).toString())
        }
    }
}
