package com.vidzy.app.log

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** How a run ended. */
enum class Status(val he: String) {
    RUNNING("רץ"), OK("הצליח"), FAILED("נכשל"), THERMAL("נעצר בגלל חום"), CANCELLED("בוטל"),
    KILLED("האפליקציה נסגרה באמצע");
}

/** One timed step of a run, with memory at its start and end. */
data class StageRec(
    val name: String, val ms: Long, val ok: Boolean,
    val rssStart: Long, val rssEnd: Long, val availStart: Long, val availEnd: Long,
    val thermal: Int, val note: String? = null,
) {
    fun json() = JSONObject().put("name", name).put("ms", ms).put("ok", ok)
        .put("rss0", rssStart).put("rss1", rssEnd).put("avail0", availStart).put("avail1", availEnd)
        .put("thermal", thermal).apply { note?.let { put("note", it) } }

    companion object {
        fun parse(o: JSONObject) = StageRec(o.getString("name"), o.getLong("ms"), o.optBoolean("ok", true),
            o.optLong("rss0"), o.optLong("rss1"), o.optLong("avail0"), o.optLong("avail1"),
            o.optInt("thermal", -1), o.optString("note").ifEmpty { null })
    }
}

/** Summary of one generation or benchmark run: what ran, how it ended, and its timeline. */
data class RunRec(
    val id: String,
    val start: Long,
    val kind: String,          // "generate" | "benchmark" | "canary"
    val model: String,
    val params: Map<String, Any?>,
    val status: Status,
    val totalMs: Long,
    val failedStage: String?,
    val error: String?,
    val stages: List<StageRec>,
    val peakRss: Long,
    val thermalStart: Int, val thermalEnd: Int,
    val batteryStart: Int, val batteryEnd: Int, val charging: Boolean,
) {
    fun json(): String = JSONObject().put("id", id).put("start", start).put("kind", kind).put("model", model)
        .put("params", JSONObject(params.mapValues { it.value ?: JSONObject.NULL }))
        .put("status", status.name).put("total_ms", totalMs)
        .put("failed_stage", failedStage ?: JSONObject.NULL).put("error", error ?: JSONObject.NULL)
        .put("stages", JSONArray(stages.map { it.json() })).put("peak_rss", peakRss)
        .put("thermal0", thermalStart).put("thermal1", thermalEnd)
        .put("battery0", batteryStart).put("battery1", batteryEnd).put("charging", charging).toString()

    companion object {
        fun parse(line: String): RunRec? = runCatching {
            val o = JSONObject(line)
            val p = o.optJSONObject("params") ?: JSONObject()
            val params = p.keys().asSequence().associateWith { k -> p.get(k).takeIf { it != JSONObject.NULL } }
            val st = o.optJSONArray("stages") ?: JSONArray()
            RunRec(o.getString("id"), o.getLong("start"), o.optString("kind", "generate"), o.optString("model"),
                params, Status.valueOf(o.getString("status")), o.optLong("total_ms"),
                o.optString("failed_stage").takeIf { o.has("failed_stage") && !o.isNull("failed_stage") },
                o.optString("error").takeIf { o.has("error") && !o.isNull("error") },
                (0 until st.length()).map { StageRec.parse(st.getJSONObject(it)) }, o.optLong("peak_rss"),
                o.optInt("thermal0", -1), o.optInt("thermal1", -1), o.optInt("battery0", -1), o.optInt("battery1", -1),
                o.optBoolean("charging"))
        }.getOrNull()
    }
}

/** Thrown to stop a run because the phone is too hot (recorded as [Status.THERMAL]). */
class ThermalStop(msg: String) : Exception(msg)

/**
 * A run in progress. Every step goes through [stage]: one line that times it, records memory
 * before and after, logs it, and on failure remembers which step failed.
 *
 *     run.stage("text encoder") { ... }
 */
class Run internal constructor(val id: String, val kind: String, val model: String, val params: Map<String, Any?>) {
    val start = System.currentTimeMillis()
    private val stages = ArrayList<StageRec>()
    @Volatile var current: String? = null; private set
    private var peak = Mem.rssMb()
    private val thermal0 = Sensors.thermal()
    private val bat0 = Sensors.battery()

    fun stages(): List<StageRec> = synchronized(stages) { stages.toList() }

    fun <T> stage(name: String, note: String? = null, body: () -> T): T {
        val rss0 = Mem.rssMb(); val av0 = Mem.availMb()
        current = name
        L.log(Level.DEBUG, "run", "▶ $name", id, name, extra = mapOf("rss_mb" to rss0, "avail_mb" to av0))
        val t0 = System.nanoTime()
        var ok = false
        try {
            val r = body()
            ok = true
            return r
        } finally {
            val ms = (System.nanoTime() - t0) / 1_000_000
            val rss1 = Mem.rssMb()
            peak = maxOf(peak, rss0, rss1)
            val rec = StageRec(name, ms, ok, rss0, rss1, av0, Mem.availMb(), Sensors.thermal(), note)
            synchronized(stages) { stages += rec }
            L.log(if (ok) Level.INFO else Level.ERROR, "run", "${if (ok) "✓" else "✗"} $name ${ms} ms", id, name, ms,
                mapOf("rss_mb" to rss1, "avail_mb" to rec.availEnd, "thermal" to rec.thermal))
            if (ok) current = null
            Runs.saveRunning(this)
        }
    }

    /** Adds a step measured somewhere else (e.g. in the separate probe process). */
    fun addStage(name: String, ms: Long, ok: Boolean, note: String? = null) {
        val rss = Mem.rssMb(); val av = Mem.availMb()
        synchronized(stages) { stages += StageRec(name, ms, ok, rss, rss, av, av, Sensors.thermal(), note) }
        L.log(if (ok) Level.INFO else Level.ERROR, "run", "${if (ok) "✓" else "✗"} $name ${ms} ms", id, name, ms)
        if (!ok) current = name
        Runs.saveRunning(this)
    }

    /** Notes a figure without timing a block (e.g. one MMDiT call measured elsewhere). */
    fun note(name: String, ms: Long, extra: Map<String, Any?> = emptyMap()) {
        L.log(Level.DEBUG, "run", "$name $ms ms", id, name, ms, extra)
    }

    internal fun record(status: Status, error: Throwable?): RunRec {
        val bat1 = Sensors.battery()
        return RunRec(id, start, kind, model, params, status, System.currentTimeMillis() - start,
            if (status == Status.OK) null else current, error?.let { "${it::class.simpleName}: ${it.message}" },
            stages(), maxOf(peak, Mem.rssMb()), thermal0, Sensors.thermal(), bat0.percent, bat1.percent, bat0.charging)
    }
}

/** All runs, kept in `files/logs/runs.jsonl`; the reports and benchmark screens read them. */
object Runs {
    private lateinit var store: File
    private lateinit var runningFile: File
    val tick = mutableIntStateOf(0)

    fun init(ctx: Context) {
        val dir = File(ctx.filesDir, "logs").apply { mkdirs() }
        store = File(dir, "runs.jsonl")
        runningFile = File(dir, "running.json")
        // A run still marked as running means the app died in the middle of it.
        if (runningFile.exists()) {
            RunRec.parse(runningFile.readText())?.let { r ->
                append(r.copy(status = Status.KILLED, error = "האפליקציה נסגרה בזמן השלב הזה (ראה קריסות)"))
                L.w("run", "previous run ${r.id} never finished: app was closed during '${r.failedStage}'", r.id)
            }
            runningFile.delete()
        }
    }

    fun begin(kind: String, model: String, params: Map<String, Any?>): Run {
        val id = "r" + java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) +
            "-" + UUID.randomUUID().toString().take(4)
        val run = Run(id, kind, model, params)
        L.i("run", "start $kind $model", id, params + ("thermal" to Sensors.thermal()) +
            ("battery" to Sensors.battery().percent) + ("avail_mb" to Mem.availMb()))
        saveRunning(run)
        return run
    }

    /** Runs [body] as a run: records success, failure (with the step it failed in), thermal stop or cancel. */
    suspend fun <T> track(kind: String, model: String, params: Map<String, Any?>, body: suspend (Run) -> T): Pair<RunRec, T?> {
        val run = begin(kind, model, params)
        return try {
            val r = body(run)
            finish(run, Status.OK, null) to r
        } catch (e: CancellationException) {
            finish(run, Status.CANCELLED, null) to null
        } catch (e: ThermalStop) {
            finish(run, Status.THERMAL, e) to null
        } catch (e: Throwable) {
            L.e("run", "failed in '${run.current}': ${e.message}", e, run.id, run.current)
            finish(run, Status.FAILED, e) to null
        }
    }

    fun finish(run: Run, status: Status, error: Throwable?): RunRec {
        val rec = run.record(status, error)
        append(rec)
        runningFile.delete()
        L.i("run", "end ${status.name} in ${rec.totalMs} ms", run.id, mapOf("peak_rss_mb" to rec.peakRss))
        return rec
    }

    internal fun saveRunning(run: Run) {
        // Written whole and then renamed: a kill in the middle of the write must not leave half a
        // record (it is read at the next start to report the run that was cut off).
        runCatching {
            val tmp = File(runningFile.path + ".tmp")
            tmp.writeText(run.record(Status.RUNNING, null).json())
            if (!tmp.renameTo(runningFile)) { runningFile.delete(); tmp.renameTo(runningFile) }
        }
    }

    private fun append(r: RunRec) {
        synchronized(this) {
            store.appendText(r.json() + "\n")
            if (store.length() > MAX_BYTES) compact()
        }
        tick.intValue++
    }

    fun all(): List<RunRec> = if (!::store.isInitialized || !store.exists()) emptyList()
        else synchronized(this) { store.readLines() }.mapNotNull { RunRec.parse(it) }

    fun clear() { synchronized(this) { store.delete() }; tick.intValue++ }

    /** runs.jsonl is read whole by the reports and benchmark screens; past [MAX_BYTES], the oldest runs go. */
    private const val MAX_BYTES = 8L shl 20
    private const val KEEP_RUNS = 3000

    private fun compact() {
        val keep = store.useLines { Tail.last(it, KEEP_RUNS) }
        val tmp = File(store.path + ".tmp")
        tmp.writeText(keep.joinToString("\n", postfix = "\n"))
        if (!tmp.renameTo(store)) { store.delete(); tmp.renameTo(store) }
        L.i("run", "runs file compacted to the last ${keep.size} runs")
    }

    fun file(): File = store
}
