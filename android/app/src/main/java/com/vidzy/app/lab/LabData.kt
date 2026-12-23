package com.vidzy.app.lab

import com.vidzy.app.log.L
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the user thinks of a model. */
enum class Verdict(val he: String) { KEEP("להשאיר"), UNSURE("לא בטוח"), BAD("לא טוב") }

data class Rating(val verdict: Verdict?, val note: String, val time: Long)

enum class LabStatus(val he: String) {
    WAITING("ממתין"), RUNNING("רץ עכשיו"), OK("מוכן"), FAILED("נכשל"), THERMAL("נעצר בגלל חום"),
    SKIPPED("לא רץ"), CANCELLED("נעצר"), KILLED("האפליקציה נסגרה באמצע");
    /** Worth another try with "run what didn't finish". */
    val retry get() = this == FAILED || this == THERMAL || this == SKIPPED || this == CANCELLED || this == KILLED
}

/** One model's part in a comparison: what it made and what it cost. Unknown figures are 0 or NaN. */
data class LabItem(
    /** [LabEntry.key]. */
    val key: String,
    val status: LabStatus = LabStatus.WAITING,
    val runId: String? = null,
    /** File name inside files/videos. */
    val file: String? = null,
    val ms: Long = 0,
    /** The part of [ms] spent waiting for the phone to cool. */
    val coolMs: Long = 0,
    val width: Int = 0, val height: Int = 0, val frames: Int = 0,
    val peakMb: Long = 0,
    /** Hottest thermal status during the run (-1 = unknown) and hottest battery reading. */
    val heat: Int = -1, val batteryC: Float = Float.NaN,
    val note: String? = null,
)

/** One prompt given to several models. */
data class Comparison(
    val id: String, val created: Long, val prompt: String, val seed: Long, val fast: Boolean,
    val items: List<LabItem>,
    /** File name of the start image inside files/lab, if there was one. */
    val image: String? = null,
    /** Names stay hidden until the user picks a winner. */
    val blind: Boolean = false,
    /** Key of the model the user liked best here. */
    val winner: String? = null,
) {
    val done get() = items.none { it.status == LabStatus.WAITING || it.status == LabStatus.RUNNING }
    val finished get() = items.count { it.status != LabStatus.WAITING && it.status != LabStatus.RUNNING }
    fun with(i: Int, item: LabItem) = copy(items = items.toMutableList().also { it[i] = item })
    /** Back in line: everything that did not end with a result. */
    fun retry() = copy(items = items.map { if (it.status.retry) LabItem(it.key) else it })
}

/** The lab's memory on the phone: files/lab. The prompts in it are never logged or exported. */
class LabStore(private val dir: File) {
    private val comparisonsFile = File(dir, "comparisons.json")
    private val modelsFile = File(dir, "models.json")

    data class ModelNotes(val ratings: Map<String, Rating> = emptyMap(), val hidden: Set<String> = emptySet())

    fun file(name: String) = File(dir, name)

    @Synchronized fun saveComparisons(list: List<Comparison>) =
        write(comparisonsFile, JSONArray(list.take(KEEP).map { toJson(it) }).toString())

    /** A comparison that was running when the app closed is marked as cut off, never as still running. */
    @Synchronized fun loadComparisons(): List<Comparison> = read(comparisonsFile) { text ->
        val a = JSONArray(text)
        (0 until a.length()).mapNotNull { i -> runCatching { parse(a.getJSONObject(i)) }.getOrNull() }.map { c ->
            c.copy(items = c.items.map {
                when (it.status) {
                    LabStatus.RUNNING -> it.copy(status = LabStatus.KILLED)
                    LabStatus.WAITING -> it.copy(status = LabStatus.SKIPPED)
                    else -> it
                }
            })
        }
    } ?: emptyList()

    @Synchronized fun saveModels(n: ModelNotes) = write(modelsFile, JSONObject()
        .put("ratings", JSONObject().apply { n.ratings.forEach { (k, r) ->
            put(k, JSONObject().put("verdict", r.verdict?.name ?: "").put("note", r.note).put("time", r.time)) } })
        .put("hidden", JSONArray(n.hidden.sorted())).toString())

    @Synchronized fun loadModels(): ModelNotes = read(modelsFile) { text ->
        val o = JSONObject(text)
        val r = o.optJSONObject("ratings") ?: JSONObject()
        val h = o.optJSONArray("hidden") ?: JSONArray()
        ModelNotes(
            r.keys().asSequence().toList().associateWith { k ->
                val v = r.getJSONObject(k)
                Rating(Verdict.entries.firstOrNull { it.name == v.optString("verdict") }, v.optString("note"), v.optLong("time"))
            },
            (0 until h.length()).map { h.getString(it) }.toSet())
    } ?: ModelNotes()

    private fun toJson(c: Comparison) = JSONObject().put("id", c.id).put("created", c.created).put("prompt", c.prompt)
        .put("seed", c.seed).put("fast", c.fast).put("blind", c.blind)
        .apply { c.image?.let { put("image", it) }; c.winner?.let { put("winner", it) } }
        .put("items", JSONArray(c.items.map { i ->
            JSONObject().put("key", i.key).put("status", i.status.name).put("ms", i.ms).put("cool", i.coolMs)
                .put("w", i.width).put("h", i.height).put("frames", i.frames).put("peak", i.peakMb).put("heat", i.heat)
                .apply {
                    i.runId?.let { put("run", it) }; i.file?.let { put("file", it) }; i.note?.let { put("note", it) }
                    if (!i.batteryC.isNaN()) put("battery", i.batteryC.toDouble())  // JSON has no NaN
                }
        }))

    private fun parse(o: JSONObject): Comparison {
        val a = o.getJSONArray("items")
        return Comparison(o.getString("id"), o.optLong("created"), o.optString("prompt"), o.optLong("seed"), o.optBoolean("fast", true),
            (0 until a.length()).map { a.getJSONObject(it) }.map { i ->
                LabItem(i.getString("key"), LabStatus.entries.firstOrNull { it.name == i.optString("status") } ?: LabStatus.SKIPPED,
                    i.optString("run").ifEmpty { null }, i.optString("file").ifEmpty { null }, i.optLong("ms"), i.optLong("cool"),
                    i.optInt("w"), i.optInt("h"), i.optInt("frames"), i.optLong("peak"), i.optInt("heat", -1),
                    i.optDouble("battery").toFloat(), i.optString("note").ifEmpty { null })
            },
            o.optString("image").ifEmpty { null }, o.optBoolean("blind"), o.optString("winner").ifEmpty { null })
    }

    /** Whole file, then renamed over the old one: a kill in the middle leaves the old file as it was. */
    private fun write(f: File, text: String) {
        runCatching {
            dir.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "rename failed" } }
        }.onFailure { L.e("lab", "could not save ${f.name}", it) }
    }

    /** A damaged file is set aside (".bad"), so the lab opens empty instead of failing on every start. */
    private fun <T> read(f: File, parse: (String) -> T): T? {
        if (!f.exists()) return null
        return runCatching { parse(f.readText()) }.onFailure {
            L.e("lab", "${f.name} is damaged, set aside", it)
            f.renameTo(File(f.path + ".bad"))
        }.getOrNull()
    }

    companion object { const val KEEP = 40 }
}
