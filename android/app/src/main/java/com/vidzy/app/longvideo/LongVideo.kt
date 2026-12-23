package com.vidzy.app.longvideo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.JobKind
import com.vidzy.app.JobState
import com.vidzy.app.Jobs
import com.vidzy.app.Prefs
import com.vidzy.app.engine.FrameTap
import com.vidzy.app.engine.GenRequest
import com.vidzy.app.engine.Latent
import com.vidzy.app.engine.Neodragon
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.Quality
import com.vidzy.app.engine.TextCond
import com.vidzy.app.engine.ThermalGuard
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.log.L
import com.vidzy.app.log.Runs
import com.vidzy.app.log.Sensors
import com.vidzy.app.log.Status
import com.vidzy.app.post.Frame
import com.vidzy.app.post.toBitmap
import com.vidzy.app.post.toFrame
import com.vidzy.app.ui.Txt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Long videos (10 or 20 seconds) from Neodragon: parts of 2 seconds, each starting from the last
 * picture of the one before. A page of its own, apart from the normal creation screen. Each part is
 * its own run in the reports, and is saved as soon as it is made.
 */
object LongVideo {
    /** The name long videos have in the library. */
    const val MODEL = "neodragon_long"
    private const val COOL_MS = 15 * 60_000L

    var stories by mutableStateOf<List<Story>>(emptyList()); private set
    /** The long video whose page is open, or null for the start page. */
    var open by mutableStateOf<String?>(null)
    /** When the part being made started, for the time left. 0 = none. */
    var partSince by mutableStateOf(0L); internal set
    /** Goes up when a joined video changes, so the player loads it again. */
    var version by mutableStateOf(0); private set

    /** The long video of the last job, for the notification. */
    @Volatile var lastMade: String? = null; private set

    private var files: StoryStore? = null
    fun store(ctx: Context) = files ?: StoryStore(File(ctx.applicationContext.filesDir, "long")).also { files = it; stories = it.load() }

    fun byId(id: String?) = stories.firstOrNull { it.id == id }
    val running get() = stories.firstOrNull { it.step == Step.MAKING }

    fun put(ctx: Context, s: Story) {
        store(ctx).save(s)
        stories = (stories.filter { it.id != s.id } + s).sortedByDescending { it.created }
    }

    fun create(ctx: Context, idea: String, seconds: Int, big: Boolean, smooth: Boolean): Story {
        store(ctx)
        val now = System.currentTimeMillis()
        val s = Story.new("long-" + SimpleDateFormat("yyMMdd-HHmmss", Locale.US).format(Date(now)), now, idea, seconds, big, smooth, now % 100_000)
        put(ctx, s); open = s.id
        L.i("long", "new ${s.id}: $seconds s, ${s.parts.size} parts, big=$big smooth=$smooth")
        return s
    }

    fun delete(ctx: Context, id: String) {
        if (running?.id == id) return
        store(ctx).delete(id)
        stories = stories.filter { it.id != id }
        if (open == id) open = null
        L.i("long", "$id deleted by user")
    }

    /** What one part took in past Neodragon runs on this phone, oldest first. */
    fun pastMs(): List<Long> = Runs.all().filter { it.model == "neodragon" && it.kind == "generate" && it.status == Status.OK && it.params["mode"] in listOf("text", "long") }
        .sortedBy { it.start }.map { it.totalMs }

    // ---- making ------------------------------------------------------------------------------

    /** Makes every part that is missing, joins them, and puts the finished video in the gallery tab. */
    fun start(ctx: Context, id: String) {
        val s0 = byId(id) ?: return
        s0.missing()?.let { Jobs.message = it; return }
        val app = ctx.applicationContext
        Jobs.launch(app, JobKind.LONG) {
            lastMade = id
            val maker = Maker(app)
            L.i("long", "$id: start at part ${s0.next?.plus(1)}/${s0.parts.size}")
            // Every change is saved before the next part starts.
            val s = try { StoryQueue(maker) { put(app, it) }.run(s0) } finally { partSince = 0L }
            // From here on nothing waits, so it also runs after the user pressed stop.
            var end = s
            if (s.ready > 0) {
                Jobs.update(JobState(JobKind.LONG, "join", 0.99f, "מחבר את החלקים", s.ready - 1, s.parts.size))
                runCatching { join(app, s) }.onFailure {
                    L.e("long", "join failed", it)
                    end = s.copy(step = Step.STOPPED, note = "החלקים מוכנים, אבל החיבור שלהם נכשל. " + Txt.whyFailed(it))
                }
            }
            put(app, end)
            L.i("long", "$id: ${end.step.name}, ${end.ready}/${end.parts.size} parts ready" + (end.note?.let { " ($it)" } ?: ""))
        }
    }

    /** Joins what is ready. A complete video also goes to the gallery tab. */
    private fun join(ctx: Context, s: Story) {
        val st = store(ctx)
        Remux.join((0 until s.ready).map { st.video(s.id, it) }, st.joined(s.id))
        version++
        if (s.complete) toLibrary(ctx, s)
    }

    private fun toLibrary(ctx: Context, s: Story) {
        val out = File(VideoLibrary.dir(ctx).apply { mkdirs() }, "${s.id}.mp4")
        store(ctx).joined(s.id).copyTo(out, overwrite = true)
        VideoLibrary.writeMeta(out, s.idea.ifBlank { s.scene }, MODEL)
    }

    /** The user is happy with what there is: the video ends here. */
    fun finishHere(ctx: Context, id: String) {
        val s = byId(id) ?: return
        if (s.ready == 0 || Jobs.busy) return
        runCatching { toLibrary(ctx, s) }
            .onSuccess { put(ctx, s.copy(step = Step.DONE, note = null)) }
            .onFailure { L.e("long", "saving failed", it); Jobs.message = "השמירה נכשלה. " + Txt.whyFailed(it) }
    }

    fun redo(ctx: Context, id: String, i: Int, en: String, onward: Boolean) {
        val s = byId(id) ?: return
        if (Jobs.busy) { Jobs.message = "רצה עכשיו משימה אחרת. אפשר ליצור שוב כשהיא תסתיים"; return }
        put(ctx, s.redo(i, en, onward))
        start(ctx, id)
    }

    private class Maker(private val ctx: Context) : PartMaker {
        /** The texts of all parts, encoded together before the first one. */
        private val texts = HashMap<Int, TextCond>()

        override suspend fun make(s: Story, i: Int): Outcome {
            val quality = if (s.big) Quality.NORMAL else Quality.DRAFT
            val p = s.parts[i]
            val prompt = StoryAi.prompt(s.scene, p.en)
            val params = mapOf("prompt" to Prefs.promptForLog(prompt), "seed" to p.seed, "quality" to quality.name, "mode" to "long",
                "story" to s.id, "part" to i + 1, "parts" to s.parts.size, "smooth" to s.smooth)
            partSince = System.currentTimeMillis()
            var frames = 0
            val (rec, _) = Runs.track("generate", "neodragon", params) { run ->
                withContext(Dispatchers.Default) {
                    val st = store(ctx); val check = Jobs.cancelCheck()
                    show(s, i, "text", 0f, "")
                    val e = Jobs.neodragon(ctx)
                    if (i !in texts) {
                        val todo = s.parts.indices.filter { !s.parts[it].made }
                        e.encodeTexts(todo.map { StoryAi.prompt(s.scene, s.parts[it].en) }, run, check).forEachIndexed { k, t -> texts[todo[k]] = t }
                    }
                    val tap = Tap(st, s, i)
                    val part = File(st.dir(s.id), "making.mp4")
                    val res = e.generate(GenRequest(prompt, p.seed, quality, tap.start?.toBitmap(), checkpoint = false,
                        text = texts.getValue(i), prior = tap.prior, tap = tap), run, part, check) { q -> show(s, i, q.step, q.fraction, q.detail) }
                    frames = res.frames
                    // The part counts only once all its files are in place.
                    run.stage("שמירת החלק") {
                        tap.save()
                        val out = st.video(s.id, i)
                        if (!part.renameTo(out)) { out.delete(); check(part.renameTo(out)) { "לא ניתן לשמור את החלק" } }
                    }
                }
            }
            return when (rec.status) {
                Status.OK -> Outcome.Made(rec.totalMs, frames)
                Status.CANCELLED -> Outcome.Cancelled
                Status.THERMAL -> Outcome.Hot(rec.error?.substringAfter(": ") ?: "הטלפון התחמם. כדאי לחכות שיתקרר ואז להמשיך.")
                else -> if (rec.error?.startsWith("OutOfMemoryError") == true) {
                    L.e("memory", "out of memory in '${rec.failedStage}': closing the engine", run = rec.id)
                    Jobs.closeAll(); System.gc()
                    Outcome.NoMemory("נגמר הזיכרון בטלפון. כדאי לסגור אפליקציות אחרות ואז להמשיך.")
                } else Outcome.Failed(rec.error?.substringAfter(": ")?.takeIf { Txt.hasHebrew(it) } ?: "חלק ${i + 1} לא הצליח. הפרטים במסך דוחות.")
            }
        }

        private fun show(s: Story, i: Int, step: String, f: Float, detail: String) {
            val k = (from[step] ?: 0f) + (share[step] ?: 0f) * f.coerceIn(0f, 1f)
            // A cooling pause and the like: shown as it is. The engine's own technical details are not.
            val say = if ("קירור" in detail || "לאט" in detail) detail else words[step] ?: ""
            Jobs.update(JobState(JobKind.LONG, step, (i + k) / s.parts.size, say, i, s.parts.size))
        }

        override suspend fun cool(): Boolean {
            val t0 = System.currentTimeMillis()
            while (true) {
                val r = Sensors.reading()
                if (ThermalGuard.decide(r, paused = true, ThermalGuard.NPU) == ThermalGuard.Action.RUN) return true
                if (System.currentTimeMillis() - t0 > COOL_MS) return false
                Jobs.active?.let { Jobs.update(it.copy(detail = "הטלפון חם, אז מחכים שיתקרר וממשיכים לבד" + if (r.charging) ". כדאי לנתק את המטען" else "")) }
                delay(5000)
            }
        }

        companion object {
            /** Roughly how a part's time is divided, from the run reports. */
            private val share = linkedMapOf("text" to 0.03f, "frame" to 0.07f, "vae" to 0.02f, "mmdit" to 0.76f, "decode" to 0.11f, "save" to 0.01f)
            private val from = HashMap<String, Float>().also { m -> var at = 0f; share.forEach { (k, v) -> m[k] = at; at += v } }
            private val words = mapOf("text" to "קורא את הסיפור", "frame" to "מצייר את התמונה", "vae" to "ממשיך מהתמונה האחרונה",
                "mmdit" to "יוצר את התנועה", "decode" to "מכין את התמונות", "save" to "שומר את החלק")
        }
    }

    /**
     * One part's frames on their way to the file: leaves out what the part before already showed,
     * matches the colours ([PartColors]), and keeps what the next part will start from.
     */
    internal class Tap(private val st: StoryStore, private val s: Story, private val i: Int) : FrameTap {
        private val last: Frame? = if (i == 0) null else read(st.last(s.id, i - 1))
        private val first: Frame? = if (i == 0) null else read(st.first(s.id))
        /** Smooth join: the previous part's last units, when it saved them. */
        val prior: List<Latent> = if (i > 0 && s.smooth && st.tailPicture(s.id, i - 1).exists())
            runCatching { readUnits(st.tailState(s.id, i - 1)) }.onFailure { L.w("long", "no smooth join: ${it.message}") }.getOrDefault(emptyList()) else emptyList()
        /** The picture the model starts from; null for the first part, which draws its own. */
        val start: Frame? = when {
            last == null || first == null -> null
            prior.isNotEmpty() -> read(st.tailPicture(s.id, i - 1))
            else -> Chain.start(last, first)
        }
        private val joint = prior.size * Plan.UNIT
        private val end = Plan.MADE - 1
        private val tailAt = end - Plan.SMOOTH_UNITS * Plan.UNIT

        private var colors: PartColors? = null
        private var newFirst: Frame? = null
        private var newLast: Frame? = null
        private var newTail: Frame? = null
        private var tailUnits: List<Latent> = emptyList()

        override fun wants(i: Int) = i == joint || i == end || i == tailAt && s.smooth || i == 0 && last == null

        override fun raw(i: Int, frame: Bitmap) {
            val f = frame.toFrame()
            if (last == null) { if (i == 0) newFirst = f }
            else if (i == joint) colors = PartColors(f, last, first!!)
            if (i == tailAt && s.smooth) newTail = f
            if (i == end) newLast = colors?.at(1, 1)?.apply(f) ?: f
        }

        override fun show(i: Int, frame: Bitmap): Bitmap? {
            if (last == null) return frame
            if (i <= joint) return null
            return colors!!.at(i - joint, end - joint).apply(frame.toFrame()).toBitmap()
        }

        override fun units(all: List<Latent>) { if (s.smooth) tailUnits = all.takeLast(Plan.SMOOTH_UNITS) }

        fun save() {
            newFirst?.let { write(it, st.first(s.id)) }
            newTail?.let { write(it, st.tailPicture(s.id, i)) }
            if (tailUnits.isNotEmpty()) writeUnits(tailUnits, st.tailState(s.id, i))
            write(newLast ?: throw IllegalStateException("התמונה האחרונה של החלק חסרה"), st.last(s.id, i))
        }
    }

    // ---- files -------------------------------------------------------------------------------

    private fun read(f: File): Frame = (BitmapFactory.decodeFile(f.path) ?: throw IllegalStateException("התמונה האחרונה של החלק הקודם חסרה")).let { b -> b.toFrame().also { b.recycle() } }

    /** PNG, so nothing is lost between the parts. */
    private fun write(f: Frame, to: File) {
        val tmp = File(to.path + ".tmp")
        val b = f.toBitmap()
        tmp.outputStream().use { check(b.compress(Bitmap.CompressFormat.PNG, 100, it)) { "שמירת התמונה נכשלה" } }
        b.recycle()
        if (!tmp.renameTo(to)) { to.delete(); check(tmp.renameTo(to)) { "שמירת התמונה נכשלה" } }
    }

    internal fun writeUnits(l: List<Latent>, f: File) = DataOutputStream(f.outputStream().buffered()).use { o ->
        o.writeInt(l.size)
        for (x in l) { o.writeInt(x.c); o.writeInt(x.t); o.writeInt(x.h); o.writeInt(x.w); x.d.forEach { o.writeFloat(it) } }
    }

    internal fun readUnits(f: File): List<Latent> = DataInputStream(f.inputStream().buffered()).use { i ->
        List(i.readInt()) {
            val c = i.readInt(); val t = i.readInt(); val h = i.readInt(); val w = i.readInt()
            Latent(c, t, h, w, FloatArray(c * t * h * w) { i.readFloat() })
        }
    }

    /** Why a long video can't be made on this phone now, in plain Hebrew, or null. */
    fun whyNot(ctx: Context): String? =
        com.vidzy.app.engine.QnnNative.unsupportedChip(com.vidzy.app.log.Device.chip(), android.os.Build.SOC_MODEL)
            ?: if (Packs.state(ctx, Packs.NEODRAGON) !is Packs.State.Ready) NO_MODEL else null
    const val NO_MODEL = "צריך להוריד פעם אחת את המודל שמצייר את הסרטונים."
}
