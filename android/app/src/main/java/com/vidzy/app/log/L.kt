package com.vidzy.app.log

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import org.json.JSONObject
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** How serious a log line is. ERROR/WARN/INFO are always written; DEBUG/TRACE only in test mode. */
enum class Level(val code: String, val he: String) {
    ERROR("E", "שגיאה"), WARN("W", "אזהרה"), INFO("I", "מידע"), DEBUG("D", "פירוט"), TRACE("T", "פירוט מלא");
    companion object { fun of(code: String) = entries.firstOrNull { it.code == code } ?: INFO }
}

/** One log line, as kept in memory and written to disk (one JSON object per line). */
data class Event(
    val time: Long,
    val level: Level,
    val area: String,
    val msg: String,
    val run: String? = null,
    val stage: String? = null,
    val ms: Long? = null,
    val extra: Map<String, Any?> = emptyMap(),
) {
    fun json(): String = JSONObject().apply {
        put("t", L.iso(time)); put("lvl", level.code); put("area", area); put("msg", msg)
        run?.let { put("run", it) }; stage?.let { put("stage", it) }; ms?.let { put("ms", it) }
        for ((k, v) in extra) put(k, v ?: JSONObject.NULL)
    }.toString()

    companion object {
        fun parse(line: String): Event? = runCatching {
            val o = JSONObject(line)
            val extra = HashMap<String, Any?>()
            for (k in o.keys()) if (k !in setOf("t", "lvl", "area", "msg", "run", "stage", "ms")) extra[k] = o.get(k)
            Event(L.parseIso(o.getString("t")), Level.of(o.getString("lvl")), o.optString("area"), o.optString("msg"),
                o.optString("run").ifEmpty { null }, o.optString("stage").ifEmpty { null },
                if (o.has("ms")) o.getLong("ms") else null, extra)
        }.getOrNull()
    }
}

/**
 * The app's one logger. Every part of the app calls it; nothing is sent anywhere.
 *
 * Lines go to a queue and a background thread writes them in batches (so logging never slows a
 * generation down), to `files/logs/log-<day>-<n>.jsonl`: a new file every day or at 5 MB, and
 * the oldest files are deleted once the folder passes 50 MB. ERROR lines are flushed at once,
 * so the line just before a crash is on disk.
 */
object L {
    const val FILE_MAX = 5L shl 20
    const val TOTAL_MAX = 50L shl 20
    private const val RING = 3000

    lateinit var dir: File; private set
    private val queue = LinkedBlockingQueue<String>()
    private val ring = ArrayDeque<Event>()
    /** Bumped on every new line, so screens showing the log refresh. */
    val tick = mutableIntStateOf(0)

    /** "Test mode" (Settings): also keep DEBUG and TRACE lines, e.g. every MMDiT call. */
    @Volatile var verbose = false

    private val isoFmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US) }
    private val dayFmt = ThreadLocal.withInitial { SimpleDateFormat("yyyyMMdd", Locale.US) }
    fun iso(t: Long): String = isoFmt.get()!!.format(Date(t))
    fun parseIso(s: String): Long = runCatching { isoFmt.get()!!.parse(s)!!.time }.getOrDefault(0L)

    private var current: File? = null
    private var writer: FileWriter? = null
    @Volatile private var started = false
    private val lock = Object()

    fun init(ctx: Context) {
        if (started) return
        dir = File(ctx.filesDir, "logs").apply { mkdirs() }
        started = true
        Thread({ writerLoop() }, "log-writer").apply { isDaemon = true; start() }
    }

    fun e(area: String, msg: String, t: Throwable? = null, run: String? = null, stage: String? = null, extra: Map<String, Any?> = emptyMap()) =
        log(Level.ERROR, area, msg, run, stage, null, if (t != null) extra + ("error" to t.stackTraceToString().take(6000)) else extra)
    fun w(area: String, msg: String, run: String? = null, extra: Map<String, Any?> = emptyMap()) = log(Level.WARN, area, msg, run, extra = extra)
    fun i(area: String, msg: String, run: String? = null, extra: Map<String, Any?> = emptyMap()) = log(Level.INFO, area, msg, run, extra = extra)
    fun d(area: String, msg: String, run: String? = null, extra: Map<String, Any?> = emptyMap()) = log(Level.DEBUG, area, msg, run, extra = extra)
    fun t(area: String, msg: String, run: String? = null, extra: Map<String, Any?> = emptyMap()) = log(Level.TRACE, area, msg, run, extra = extra)

    fun log(level: Level, area: String, msg: String, run: String? = null, stage: String? = null, ms: Long? = null,
            extra: Map<String, Any?> = emptyMap()) {
        if (!verbose && level.ordinal > Level.INFO.ordinal) return
        val ev = Event(System.currentTimeMillis(), level, area, Redact.line(msg), run, stage, ms,
            extra.mapValues { (_, v) -> if (v is String) Redact.line(v) else v })
        synchronized(ring) {
            ring.addLast(ev)
            while (ring.size > RING) ring.removeFirst()
        }
        tick.intValue++
        if (started) {
            queue.put(ev.json())
            if (level == Level.ERROR) flush()
        }
        android.util.Log.println(when (level) {
            Level.ERROR -> android.util.Log.ERROR; Level.WARN -> android.util.Log.WARN
            Level.INFO -> android.util.Log.INFO; else -> android.util.Log.DEBUG
        }, "Vidzy/$area", ev.msg)
    }

    /** The lines of this session still in memory, oldest first. */
    fun recent(): List<Event> = synchronized(ring) { ring.toList() }

    /** Every line on disk (older sessions too), oldest first; capped so the screen stays fast. */
    fun readAll(limit: Int = 20000): List<Event> {
        flush()
        // Up to 50 MB of logs: keep only the last [limit] lines while reading, or a full log folder
        // runs the reports screen out of memory.
        val q = ArrayDeque<Event>(minOf(limit, 4096))
        for (f in files()) f.useLines { lines ->
            lines.forEach { l -> Event.parse(l)?.let { if (q.size == limit) q.removeFirst(); q.addLast(it) } }
        }
        return q.toList()
    }

    fun files(): List<File> = (dir.listFiles { f -> f.name.startsWith("log-") && f.name.endsWith(".jsonl") } ?: emptyArray())
        .sortedWith(compareBy({ it.name.substring(4, 12) }, { it.lastModified() }))

    /** Writes everything queued, now (before a crash report, an export, or reading the files). */
    fun flush() {
        if (!started) return
        synchronized(lock) { drain() }
    }

    fun clear() {
        synchronized(lock) {
            queue.clear()
            runCatching { writer?.close() }; writer = null; current = null
            files().forEach { it.delete() }
        }
        synchronized(ring) { ring.clear() }
        tick.intValue++
    }

    private fun writerLoop() {
        while (true) {
            val first = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
            synchronized(lock) {
                write(first)
                drain()
            }
        }
    }

    private fun drain() {
        while (true) { write(queue.poll() ?: break) }
        runCatching { writer?.flush() }
    }

    private fun write(line: String) {
        try {
            val w = fileFor(line.length + 1L)
            w.write(line); w.write("\n")
        } catch (_: Throwable) { /* never let logging take the app down */ }
    }

    private fun fileFor(bytes: Long): FileWriter {
        val day = dayFmt.get()!!.format(Date())
        val cur = current
        val w = writer
        if (cur != null && w != null && cur.name.substring(4, 12) == day && cur.length() + bytes <= FILE_MAX) return w
        runCatching { w?.close() }
        val n = (files().filter { it.name.substring(4, 12) == day }
            .maxOfOrNull { it.name.substringAfterLast('-').removeSuffix(".jsonl").toIntOrNull() ?: 0 } ?: 0)
        var f = File(dir, "log-$day-$n.jsonl")
        if (f.exists() && f.length() + bytes > FILE_MAX) f = File(dir, "log-$day-${n + 1}.jsonl")
        current = f
        prune()
        return FileWriter(f, true).also { writer = it }
    }

    /** Keeps the folder under [TOTAL_MAX] by deleting the oldest files (never the one in use). */
    private fun prune() {
        val all = files()
        var total = all.sumOf { it.length() }
        for (f in all) {
            if (total <= TOTAL_MAX) break
            if (f == current) continue
            total -= f.length(); f.delete()
        }
    }
}

/** A last filter on every line: no secret-looking values reach the disk. */
object Redact {
    private val patterns = listOf(
        Regex("(?i)(bearer)\\s+[A-Za-z0-9._\\-]{8,}") to "$1 ***",
        Regex("(?i)\\b(token|password|passwd|secret|api[_-]?key|authorization)\\b(\\s*[:=]\\s*)\\S+") to "$1$2***",
        Regex("\\bhf_[A-Za-z0-9]{20,}\\b") to "hf_***",
        Regex("\\bgh[pousr]_[A-Za-z0-9]{20,}\\b") to "gh*_***",
    )
    fun line(s: String): String = patterns.fold(s) { acc, (re, rep) -> re.replace(acc, rep) }
}
