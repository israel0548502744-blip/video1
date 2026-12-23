package com.vidzy.app.longvideo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * How a long video is cut into parts. The video model makes 49 pictures (2 seconds) at a time; every
 * part after the first starts from the previous part's last picture, so that picture is left out.
 */
object Plan {
    const val FPS = 24
    /** Pictures the model makes in one go. */
    const val MADE = 49
    /** Pictures in one of the model's own steps ("units"). */
    const val UNIT = 8
    /** Smooth join: how many of the previous part's last units the next part sees. */
    const val SMOOTH_UNITS = 2

    /** The picture of a new part that is the same moment as the previous part's last one. */
    fun joint(smooth: Boolean) = if (smooth) SMOOTH_UNITS * UNIT else 0

    /** New pictures that part number [i] adds. */
    fun adds(i: Int, smooth: Boolean) = if (i == 0) MADE else MADE - 1 - joint(smooth)

    /** How many parts reach [seconds]. 10 s = 5 parts, 20 s = 10 parts (7 and 15 with smooth joins). */
    fun parts(seconds: Int, smooth: Boolean): Int {
        var frames = 0; var n = 0
        while (frames < seconds * FPS) { frames += adds(n, smooth); n++ }
        return n
    }
}

/** One part: what happens in it, and whether it is made. [frames] = pictures in its file. */
data class Part(val he: String = "", val en: String = "", val seed: Long, val made: Boolean = false, val ms: Long = 0, val frames: Int = 0)

/** Where a long video stands. The screen shows one page for each. */
enum class Step { ASK, REVIEW, MAKING, STOPPED, DONE }

/**
 * A long video: the idea, the fixed description of who and where, and its parts. Saved after every
 * change, so a closed app or a stop never loses a finished part.
 */
data class Story(
    val id: String, val created: Long, val idea: String, val seconds: Int, val big: Boolean, val smooth: Boolean,
    val parts: List<Part>, val scene: String = "", val step: Step = Step.ASK,
    /** Why it stopped, for the user. */
    val note: String? = null,
) {
    /** Parts ready in a row from the start: what can be watched and saved now. */
    val ready get() = parts.takeWhile { it.made }.size
    val readySeconds get() = parts.take(ready).sumOf { it.frames } / Plan.FPS.toDouble()
    val complete get() = parts.isNotEmpty() && ready == parts.size
    /** The next part to make, or null when all are made. */
    val next get() = parts.indexOfFirst { !it.made }.takeIf { it >= 0 }

    fun with(i: Int, p: Part) = copy(parts = parts.toMutableList().also { it[i] = p })

    /** Why it can't be started, in Hebrew, or null when the texts are fine. */
    fun missing(): String? {
        val empty = parts.indices.filter { parts[it].en.isBlank() }
        val heb = parts.indices.filter { com.vidzy.app.ui.Txt.hasHebrew(parts[it].en) }
        return when {
            scene.isBlank() -> "חסר התיאור הקבוע: מי רואים ואיפה."
            com.vidzy.app.ui.Txt.hasHebrew(scene) -> "התיאור הקבוע צריך להיות באנגלית."
            empty.isNotEmpty() -> "חסר טקסט ב" + StoryAi.numbers(empty) + "."
            heb.isNotEmpty() -> "הטקסט ב" + StoryAi.numbers(heb) + " צריך להיות באנגלית."
            else -> null
        }
    }

    /**
     * Marks part [i] to be made again with [en] and a new seed. [onward]: also everything after it,
     * because the parts after it continue from its old last picture.
     */
    fun redo(i: Int, en: String, onward: Boolean): Story {
        val changed = en.trim() != parts[i].en
        return copy(step = Step.STOPPED, note = null, parts = parts.mapIndexed { k, p ->
            when {
                // A Hebrew line that described the old text would now be wrong.
                k == i -> p.copy(en = en.trim(), he = if (changed) "" else p.he, seed = p.seed + 1000, made = false)
                k > i && onward -> p.copy(made = false)
                else -> p
            }
        })
    }

    fun json(): JSONObject = JSONObject().put("id", id).put("created", created).put("idea", idea).put("seconds", seconds)
        .put("big", big).put("smooth", smooth).put("scene", scene).put("step", step.name).put("note", note ?: "")
        .put("parts", JSONArray().also { a ->
            parts.forEach { a.put(JSONObject().put("he", it.he).put("en", it.en).put("seed", it.seed).put("made", it.made).put("ms", it.ms).put("frames", it.frames)) }
        })

    companion object {
        fun new(id: String, now: Long, idea: String, seconds: Int, big: Boolean, smooth: Boolean, seed: Long) =
            Story(id, now, idea.trim(), seconds, big, smooth, List(Plan.parts(seconds, smooth)) { Part(seed = seed + it) })

        fun parse(o: JSONObject): Story {
            val a = o.getJSONArray("parts")
            return Story(o.getString("id"), o.optLong("created"), o.optString("idea"), o.optInt("seconds", 10), o.optBoolean("big"),
                o.optBoolean("smooth"), List(a.length()) { i ->
                    a.getJSONObject(i).let { Part(it.optString("he"), it.optString("en"), it.optLong("seed"), it.optBoolean("made"), it.optLong("ms"), it.optInt("frames")) }
                }, o.optString("scene"), Step.entries.firstOrNull { it.name == o.optString("step") } ?: Step.ASK, o.optString("note").ifBlank { null })
        }
    }
}

/** The long videos on the phone: one folder each, with story.json and the files of its parts. */
class StoryStore(private val root: File) {
    fun dir(id: String) = File(root, id)
    /** The part's piece of the video, without the picture it shares with the part before. */
    fun video(id: String, i: Int) = File(dir(id), "part$i.mp4")
    /** The part's last picture as it is seen in the video, in the size the model works in. */
    fun last(id: String, i: Int) = File(dir(id), "part$i.png")
    /** Smooth join: the picture and the model's own state from shortly before the part's end. */
    fun tailPicture(id: String, i: Int) = File(dir(id), "part$i-tail.png")
    fun tailState(id: String, i: Int) = File(dir(id), "part$i-tail.bin")
    /** The video's very first picture: later parts are kept close to its colours. */
    fun first(id: String) = File(dir(id), "first.png")
    /** The finished parts in one file. */
    fun joined(id: String) = File(dir(id), "joined.mp4")

    fun save(s: Story) {
        val d = dir(s.id).apply { mkdirs() }
        val f = File(d, "story.json"); val tmp = File(d, "story.json.tmp")
        tmp.writeText(s.json().toString())
        if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "could not save ${f.name}" } }
    }

    /**
     * Newest first. A video that was being made when the app closed is shown as stopped, and a part
     * whose files are gone is made again.
     */
    fun load(): List<Story> = root.listFiles { f -> f.isDirectory }.orEmpty().mapNotNull { d ->
        runCatching { Story.parse(JSONObject(File(d, "story.json").readText())) }.getOrNull()?.let { s ->
            val parts = s.parts.mapIndexed { i, p -> if (p.made && (video(s.id, i).length() == 0L || last(s.id, i).length() == 0L)) p.copy(made = false) else p }
            if (s.step == Step.MAKING) s.copy(parts = parts, step = Step.STOPPED, note = "האפליקציה נסגרה באמצע. מה שכבר מוכן נשמר.")
            else s.copy(parts = parts)
        }
    }.sortedByDescending { it.created }

    fun delete(id: String) = dir(id).deleteRecursively()
}
