package com.vidzy.app

import com.vidzy.app.engine.WanSelfTest
import com.vidzy.app.log.Run

import com.vidzy.app.engine.VideoLibrary

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.engine.Checkpoint
import com.vidzy.app.engine.Dl
import com.vidzy.app.engine.Canary
import com.vidzy.app.engine.Probe
import com.vidzy.app.engine.GenRequest
import com.vidzy.app.engine.GenResult
import com.vidzy.app.engine.LivePreview
import com.vidzy.app.engine.Neodragon
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.QnnNative
import com.vidzy.app.engine.Quality
import com.vidzy.app.engine.ModelSpec
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.WanEngine
import com.vidzy.app.engine.WanPreset
import com.vidzy.app.engine.WanRequest
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Runs
import com.vidzy.app.log.Sensors
import com.vidzy.app.log.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

enum class JobKind(val he: String) { GENERATE("יצירת סרטון"), BENCHMARK("מדידת מהירות"), DOWNLOAD("הורדת מודל"), IMPORT("ייבוא מודל"),
    /** post-export: edits and continuations of a finished video (post/PostJobs.kt). */
    EDIT("עריכת סרטון"),
    /** long video: several parts, one after the other (longvideo/LongVideo.kt). */
    LONG("סרטון ארוך") }

/** What the running job is doing now, for the screens and the notification. */
data class JobState(val kind: JobKind, val step: String = "", val fraction: Float = 0f, val detail: String = "",
                    val index: Int = 0, val count: Int = 1, val startedAt: Long = System.currentTimeMillis(),
                    /** Which model's step list the progress screen shows. */
                    val model: String = Packs.NEODRAGON) {
    /** The heat guard is waiting for the phone to cool down (HeatGate's progress line). */
    val cooling get() = detail.startsWith(COOLING_PREFIX)
    companion object { const val COOLING_PREFIX = "עוצר לקירור" }
}

/** What the benchmark measures. */
enum class BenchTarget(val he: String, val detail: String) {
    CANARY("בדיקת NPU", "גרף קטן מקומפל ל-NPU, טעינה ו-20 הרצות"),
    NEODRAGON("Neodragon מלא", "אותו פרומפט ואותו seed בכל ריצה"),
    WAN21("Wan 2.1 מלא", "על המעבד הראשי; אותו פרומפט ואותו seed בכל ריצה"),
}

/**
 * Runs one long job at a time (generation, benchmark, download, import) in the background,
 * inside a foreground service so Android doesn't stop it halfway. Every job is a tracked run in
 * the reports.
 */
object Jobs {
    const val BENCH_PROMPT = "a red fox running through fresh snow at golden hour"
    const val BENCH_SEED = 42L
    /** Starts the progress line while the engine checks itself (its progress is not the video's). */
    const val SELF_TEST = "בדיקת תקינות של המנוע"

    var active by mutableStateOf<JobState?>(null); internal set
    var lastVideo by mutableStateOf<GenResult?>(null); private set
    /** The last image made in image mode; shown instead of [lastVideo] when it is newer. */
    var lastImage by mutableStateOf<com.vidzy.app.engine.ImageResult?>(null); private set
    /** The progress screen's step list for image mode. */
    const val IMAGE_MODEL = "neodragon:image"
    var lastRun by mutableStateOf<RunRec?>(null); private set
    var message by mutableStateOf<String?>(null)
    /** Typical total time of the running generation, from past runs (ui.TimeEstimate); null = no history. */
    var expectMs by mutableStateOf<Long?>(null); internal set

    /** Looks up how long runs like this one took before; done at the start of each generation. */
    private fun expect(model: String, setting: String, image: Boolean = false) {
        expectMs = runCatching { com.vidzy.app.ui.TimeEstimate.typicalMs(Runs.all(), com.vidzy.app.ui.TimeEstimate.key(model, setting, image)) }.getOrNull()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    @Volatile private var cancelFlag = false
    /** Kept between runs, so a second run finds its graphs already loaded ("warm"). */
    private var engine: Neodragon? = null
    private var enginePack: String? = null
    /** Wan engines by model id; each holds its native context between runs. */
    private val wan = HashMap<String, WanEngine>()

    @Synchronized
    private fun wanFor(ctx: Context, spec: ModelSpec): WanEngine {
        if (Packs.state(ctx, spec.id) !is Packs.State.Ready) throw IllegalStateException("המודל ${spec.title} לא מותקן. אפשר להוריד אותו במסך המודלים")
        return wan.getOrPut(spec.id) { WanEngine(spec, Packs.dir(ctx, spec.id)).also { it.mode = WanSelfTest.mode(Prefs.wanMode) } }
    }

    @Synchronized
    internal fun closeAll() {  // post-export: also used by PostJobs
        closeWan(); closeNeodragon()
        prewarm = com.vidzy.app.engine.Prewarm.State.IDLE
    }

    @Synchronized private fun closeWan() { wan.values.forEach { it.close() }; wan.clear() }
    @Synchronized private fun closeNeodragon() { engine?.close(); engine = null; enginePack = null }

    /**
     * Closes every model unless a job is running. [busy] is checked while holding the lock every job
     * takes to get its engine, so a job that starts meanwhile can never have its engine closed under it.
     * Returns only when the memory is free. Not on the main thread: it can wait for a prewarm load.
     */
    @Synchronized
    fun closeIdle() { if (!busy) closeAll() }

    val busy get() = active != null

    internal fun launch(ctx: Context, kind: JobKind, body: suspend () -> Unit) {
        if (busy) { message = "כבר רצה משימה: ${active?.kind?.he}"; return }
        com.vidzy.app.lab.Lab.refuse()?.let { message = it; return }  // LAB: nothing starts between two models of a comparison
        // A prewarm stops issuing loads (one in flight finishes and is reused by a generation).
        stopPrewarm("${kind.name.lowercase()} started")
        prewarm = com.vidzy.app.engine.Prewarm.State.IDLE
        cancelFlag = false
        message = null
        expectMs = null
        active = JobState(kind)
        LivePreview.begin(kind == JobKind.GENERATE)
        val service = WorkService.start(ctx, kind)
        job = scope.launch {
            try { body() }
            catch (e: kotlinx.coroutines.CancellationException) {
                val why = cancelReason ?: "העבודה נעצרה"
                L.w("job", "${kind.name} stopped: $why")
                message = stoppedMessage(kind, why)
            }
            catch (e: Throwable) {
                L.e("job", "${kind.name} failed: ${e.message}", e)
                message = "${kind.he} נכשל: ${e.message ?: e.javaClass.simpleName}" +
                    if (kind == JobKind.DOWNLOAD) ". אפשר להמשיך מאותה נקודה עם \"המשך הורדה\" במסך המודלים." else ""
            }
            // The service is let go before the next job can start, so a new job's service is never
            // stopped by the one that just ended.
            finally { WorkService.stop(ctx, service); LivePreview.end(); active = null; cancelReason = null }
        }
    }

    /** Why the running job was stopped, shown to the user instead of the coroutine's own message. */
    @Volatile private var cancelReason: String? = null

    internal fun stoppedMessage(kind: JobKind, why: String) =
        "${kind.he} נעצר: $why." + if (kind == JobKind.DOWNLOAD)
            " מה שכבר ירד נשמר; \"המשך הורדה\" במסך המודלים ממשיך מאותה נקודה." else ""

    fun cancel(reason: String = "בוטל בלחיצה על ביטול") {
        if (!busy) return
        L.i("job", "cancel: $reason")
        cancelReason = reason
        cancelFlag = true
        job?.cancel()
    }

    /** Keeps the job's start time (every progress update builds a new JobState) and clamps a NaN or
     *  out-of-range fraction (e.g. a 0-byte total), which would break the progress ring and bar. */
    internal fun update(s: JobState) {
        val keep = active?.takeIf { it.kind == s.kind }?.startedAt ?: s.startedAt
        val f = if (s.fraction.isNaN() || s.fraction !in 0f..1f) Dl.clamp(s.fraction) else s.fraction
        val next = s.copy(startedAt = keep, fraction = f)
        active = next; WorkService.progress(next)
    }

    internal fun cancelCheck(): () -> Unit = { if (cancelFlag) throw kotlinx.coroutines.CancellationException("בוטל") }

    /** long video: Neodragon, with Wan's CPU weights out of the way. */
    internal fun neodragon(ctx: Context): Neodragon {
        closeWan()
        return engineFor(ctx)
    }

    @Synchronized
    private fun engineFor(ctx: Context): Neodragon {
        val m = Packs.manifest(ctx, Packs.NEODRAGON) ?: throw IllegalStateException("המודל Neodragon לא מותקן. אפשר להוריד אותו במסך המודלים")
        // Raw QNN binaries (no graphs in the manifest): check the chip and the NPU runner before
        // anything loads, so the user gets one clear sentence instead of an error mid-way.
        if (m.graphs.isEmpty()) QnnNative.check(ctx)?.let { throw IllegalStateException(it) }
        val key = "${m.id}:${m.version}"
        if (engine == null || enginePack != key) {
            engine?.close()
            engine = Neodragon(ctx, Packs.dir(ctx, m.id), m); enginePack = key
        }
        return engine!!
    }

    /**
     * Android asks for memory back. Idle: close every loaded model ([evictIdle]). During a run:
     * close only the Neodragon graphs kept for later (the one running stays); they load again
     * when needed. Off the main thread: a close can wait for a graph that is loading.
     */
    fun trim(level: Int, evictIdle: Boolean) {
        if (!busy) {
            stopPrewarm("onTrimMemory level $level")
            if (!evictIdle) {
                // Running low while idle: let go of prewarmed / kept NPU graphs, keep the engines.
                val e = engine ?: return
                Thread({ runCatching { e.cache.trim("onTrimMemory level $level (idle)") } }, "vidzy-trim").start()
                return
            }
            if (engine != null || wan.isNotEmpty()) L.i("job", "trim memory (level $level): closing loaded models")
            // Off the main thread: a close waits for a prewarm load in flight.
            Thread({ closeIdle() }, "vidzy-trim").start()
            return
        }
        val e = engine ?: return
        Thread({ runCatching { e.cache.trim("onTrimMemory level $level") }.onFailure { L.w("job", "trim failed: ${it.message}") } },
            "vidzy-trim").start()
    }

    private fun videoFile(ctx: Context, runId: String) = File(ctx.filesDir, "videos/$runId.mp4")

    // ---- prewarm ---------------------------------------------------------------------------

    /**
     * Loads Neodragon's first-frame graphs in the background while the user types (see
     * [com.vidzy.app.engine.Prewarm]): the first video then starts warm instead of spending ~5 s
     * loading CLIP-G and the SSD-1B UNet. Best effort: loads only what fits without closing
     * anything, stops when a job starts, on low memory, or when another model is chosen.
     */
    var prewarm by mutableStateOf(com.vidzy.app.engine.Prewarm.State.IDLE); private set
    private var prewarmJob: Job? = null
    private var prewarmWant: List<String> = emptyList()
    @Volatile private var prewarmStopFlag = false
    /** What the last prewarm loaded (graph -> ms), noted into the next generation's run. */
    private val prewarmed = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val prewarmLock = Any()

    /** From the main thread (the create screen): only launches, never waits for a load. */
    fun startPrewarm(ctx: Context, graphs: List<String>): Unit = synchronized(prewarmLock) {
        if (busy || graphs.isEmpty()) return
        if (prewarmJob?.isActive == true && prewarmWant == graphs) return
        prewarmStopFlag = true            // a different list: the running one stops after its load
        val prev = prewarmJob
        prewarmWant = graphs
        prewarmJob = scope.launch(Dispatchers.IO) {
            prev?.join()
            prewarmStopFlag = false
            prewarm = com.vidzy.app.engine.Prewarm.State.LOADING
            L.i("prewarm", "start: $graphs", extra = mapOf("avail_mb" to Mem.availMb()))
            val e = try { engineFor(ctx) } catch (t: Throwable) {
                L.i("prewarm", "skipped: ${t.message}"); prewarm = com.vidzy.app.engine.Prewarm.State.IDLE; return@launch
            }
            var done = 0
            for (g in graphs) {
                if (prewarmStopFlag || busy) { L.i("prewarm", "stopped before $g"); break }
                val ms = try { e.cache.preload(g) } catch (t: Throwable) { L.w("prewarm", "$g failed: ${t.message}"); null }
                if (ms == null) break                  // no room (or no runner): don't push further
                if (ms > 0) prewarmed[g] = ms
                L.i("prewarm", if (ms > 0) "loaded $g in $ms ms" else "$g already loaded", extra = mapOf("avail_mb" to Mem.availMb()))
                done++
            }
            prewarm = com.vidzy.app.engine.Prewarm.after(done, graphs.size, prewarmStopFlag)
        }
    }

    /** Stops issuing prewarm loads; what is loaded stays (a generation reuses it). */
    fun stopPrewarm(why: String) {
        if (prewarmJob?.isActive != true) return
        prewarmStopFlag = true
        L.i("prewarm", "stop: $why")
    }

    /** Another model was chosen: stop and close the Neodragon graphs (nothing runs meanwhile). */
    fun dropPrewarm(why: String) {
        stopPrewarm(why)
        if (busy) return
        val e = engine ?: return
        prewarmed.clear()
        prewarm = com.vidzy.app.engine.Prewarm.State.IDLE
        scope.launch(Dispatchers.IO) {
            prewarmJob?.join()
            if (!busy) runCatching { e.cache.trim("prewarm dropped: $why") }
        }
    }

    /** Notes the prewarm's loads into [run] (they happened before it started) and forgets them. */
    private fun notePrewarm(run: Run) {
        if (prewarmed.isEmpty()) return
        val all = HashMap(prewarmed); prewarmed.clear()
        run.note("prewarm", all.values.sum(), mapOf("graphs" to all.entries.joinToString(",") { "${it.key}:${it.value}ms" }))
        L.i("prewarm", "run ${run.id} starts with prewarmed graphs: ${all.keys}", run.id)
    }

    // ---- generate --------------------------------------------------------------------------

    /** A generation that was cut off (the app was killed, or it stopped for heat) and can go on. */
    var pending by mutableStateOf<Checkpoint?>(null); internal set

    fun loadPending(ctx: Context) { pending = Checkpoint.load(ctx) }
    fun dropPending(ctx: Context) { Checkpoint.clear(ctx); pending = null; L.i("resume", "checkpoint dropped by user") }

    fun generate(ctx: Context, prompt: String, seed: Long, quality: Quality, image: Bitmap?) =
        runGenerate(ctx, GenRequest(prompt, seed, quality, image), image != null)

    fun resume(ctx: Context) {
        val cp = pending ?: return
        // A checkpoint from another app version may name a quality that no longer exists.
        val quality = Quality.entries.firstOrNull { it.name == cp.quality } ?: run {
            L.w("resume", "checkpoint has unknown quality '${cp.quality}', dropped")
            dropPending(ctx); message = "אי אפשר להמשיך את היצירה הקודמת בגרסה הזאת. אפשר להתחיל אותה מחדש"; return
        }
        runGenerate(ctx, GenRequest(cp.prompt, cp.seed, quality, null, resume = cp), false)
    }

    private fun runGenerate(ctx: Context, req: GenRequest, fromImage: Boolean) = launch(ctx, JobKind.GENERATE) {
        val params = mapOf("prompt" to Prefs.promptForLog(req.prompt), "seed" to req.seed, "quality" to req.quality.name,
            "mode" to if (fromImage) "image" else "text", "resumed_from" to req.resume?.runId)
        if (req.resume == null) expect("neodragon", req.quality.name)
        val (rec, res) = Runs.track("generate", "neodragon", params) { run ->
            withContext(Dispatchers.Default) {
                closeWan()  // Wan's CPU weights are not needed meanwhile
                val e = engineFor(ctx)
                notePrewarm(run)
                e.generate(req, run, videoFile(ctx, run.id), cancelCheck()) { p ->
                    update(JobState(JobKind.GENERATE, p.step, p.fraction, p.detail))
                }
            }
        }
        lastRun = rec
        res?.let { VideoLibrary.writeMeta(it.video, req.prompt, "neodragon", seed = req.seed, setting = req.quality.name,
            mode = if (fromImage) "image" else "text", totalMs = rec.totalMs.takeIf { req.resume == null }) }
        // Keep the checkpoint when heat stopped the run (it can go on later); drop it otherwise.
        if (rec.status != Status.THERMAL) Checkpoint.clear(ctx)
        loadPending(ctx)
        afterFailure(rec)
        if (res != null) { lastVideo = res; lastImage = null }
        else message = when (rec.status) {
            Status.THERMAL -> (rec.error?.substringAfter(": ") ?: rec.status.he) + ". אפשר להמשיך מהמסך הראשי"
            Status.CANCELLED -> "היצירה בוטלה"
            else -> friendly(rec)
        }
    }

    /** Image mode: Neodragon's first stage only (SSD-1B on the NPU), saved as a PNG in the library. */
    fun generateImage(ctx: Context, prompt: String, seed: Long, quality: Quality) = launch(ctx, JobKind.GENERATE) {
        val params = mapOf("prompt" to Prefs.promptForLog(prompt), "seed" to seed, "quality" to quality.name, "mode" to "image",
            "output" to "image")
        expect("neodragon", quality.name, image = true)
        val (rec, res) = Runs.track("generate", "neodragon", params) { run ->
            withContext(Dispatchers.Default) {
                closeWan()
                notePrewarm(run)
                engineFor(ctx).image(GenRequest(prompt, seed, quality), run, File(ctx.filesDir, "videos/${run.id}.png"), cancelCheck()) { p ->
                    update(JobState(JobKind.GENERATE, p.step, p.fraction, p.detail, model = IMAGE_MODEL))
                }
            }
        }
        lastRun = rec
        res?.let { VideoLibrary.writeMeta(it.file, prompt, "neodragon", seed = seed, setting = quality.name, mode = "text", totalMs = rec.totalMs) }
        afterFailure(rec)
        if (res != null) { lastImage = res; lastVideo = null }
        else message = when (rec.status) {
            Status.THERMAL -> rec.error?.substringAfter(": ") ?: rec.status.he
            Status.CANCELLED -> "היצירה בוטלה"
            else -> friendly(rec)
        }
    }

    /** Wan on the CPU: no resume (one native call), the same reports and heat guard. */
    fun generateWan(ctx: Context, spec: ModelSpec, prompt: String, seed: Long, preset: WanPreset) = launch(ctx, JobKind.GENERATE) {
        val params = mapOf("prompt" to Prefs.promptForLog(prompt), "seed" to seed, "preset" to preset.id,
            "size" to "${preset.width}x${preset.height}", "frames" to preset.frames, "steps" to preset.steps, "mode" to "text")
        expect(spec.id, preset.id)
        val (rec, res) = Runs.track("generate", spec.id, params) { run ->
            withContext(Dispatchers.Default) {
                closeNeodragon()  // the NPU graphs are not needed meanwhile
                if (spec.id == Models.WAN21.id) wanSelfTest(ctx, spec, run)
                val engine = wanFor(ctx, spec)
                // Hidden diagnostic (reports > test mode): keep the model's final latent for the report.
                val latent = if (Prefs.debugMode && Prefs.saveLatent) com.vidzy.app.engine.Latents.fileFor(ctx, run.id).also { f ->
                    f.parentFile?.mkdirs()
                    File(f.parentFile, "${run.id}.json").writeText(com.vidzy.app.engine.Latents.meta(spec, preset, seed, engine.mode, engine.threadsFor(preset), run.id))
                    com.vidzy.app.engine.Latents.prune(ctx)
                } else null
                engine.generate(WanRequest(prompt, seed, preset), run, videoFile(ctx, run.id), cancelCheck(), latent) { p ->
                    update(JobState(JobKind.GENERATE, p.step, p.fraction, p.detail, model = spec.id))
                }
            }
        }
        lastRun = rec
        res?.let { VideoLibrary.writeMeta(it.video, prompt, spec.id, seed = seed, setting = preset.id, mode = "text", totalMs = rec.totalMs) }
        afterFailure(rec)
        if (res != null) { lastVideo = res; lastImage = null }
        else message = when (rec.status) {
            Status.THERMAL -> rec.error?.substringAfter(": ") ?: rec.status.he
            Status.CANCELLED -> "היצירה בוטלה"
            else -> friendly(rec)
        }
    }

    /**
     * FastWan 2.2 TI2V 5B on the NPU: image to video only (480×480, 49 frames, 3 steps). The
     * engine is made for each run and closed after it: its DiT parts take ~7 GB.
     */
    fun generateFastWan(ctx: Context, prompt: String, seed: Long, image: Bitmap) = launch(ctx, JobKind.GENERATE) {
        val spec = com.vidzy.app.engine.Models.FASTWAN
        val params = mapOf("prompt" to Prefs.promptForLog(prompt), "seed" to seed, "size" to "480x480",
            "frames" to 49, "steps" to 3, "mode" to "image")
        expect(spec.id, "")
        val (rec, res) = Runs.track("generate", spec.id, params) { run ->
            withContext(Dispatchers.Default) {
                closeAll()  // the other engines' graphs and native contexts are not needed meanwhile
                if (Packs.state(ctx, spec.id) !is Packs.State.Ready) throw IllegalStateException("המודל ${spec.title} לא מותקן. אפשר להוריד אותו במסך המודלים")
                com.vidzy.app.engine.FastWanEngine(Packs.dir(ctx, spec.id)).use { e ->
                    e.generate(prompt, seed, image, run, videoFile(ctx, run.id), cancelCheck()) { p ->
                        update(JobState(JobKind.GENERATE, p.step, p.fraction, p.detail, model = spec.id))
                    }
                }
            }
        }
        lastRun = rec
        res?.let { VideoLibrary.writeMeta(it.video, prompt, spec.id, seed = seed, mode = "image", totalMs = rec.totalMs) }
        afterFailure(rec)
        if (res != null) { lastVideo = res; lastImage = null }
        else message = when (rec.status) {
            Status.THERMAL -> rec.error?.substringAfter(": ") ?: rec.status.he
            Status.CANCELLED -> "היצירה בוטלה"
            // The engine's own Hebrew message says what to do (no NPU, missing file, ...).
            else -> rec.error?.substringAfter(": ")?.takeIf { it.any { c -> c in '\u0590'..'\u05FF' } } ?: friendly(rec)
        }
    }

    // ---- LTX-Video and image edit (NewModels.kt) -------------------------------------------------

    /** Runs a model whose engine lives for one run only, and shows its result. */
    private fun <T : Any> launchOnce(ctx: Context, spec: ModelSpec, prompt: String, params: Map<String, Any?>,
                                     show: (T) -> File, body: (Run) -> T) = launch(ctx, JobKind.GENERATE) {
        val (rec, res) = Runs.track("generate", spec.id, params + ("prompt" to Prefs.promptForLog(prompt))) { run ->
            withContext(Dispatchers.Default) {
                closeAll()  // the other engines' graphs and native contexts are not needed meanwhile
                if (Packs.state(ctx, spec.id) !is Packs.State.Ready) throw IllegalStateException("המודל ${spec.title} לא מותקן. אפשר להוריד אותו במסך המודלים")
                body(run)
            }
        }
        lastRun = rec
        res?.let { VideoLibrary.writeMeta(show(it), prompt, spec.id) }
        afterFailure(rec)
        if (res == null) message = when (rec.status) {
            Status.THERMAL -> rec.error?.substringAfter(": ") ?: rec.status.he
            Status.CANCELLED -> "היצירה בוטלה"
            // The engine's own Hebrew message says what to do (no NPU, missing file, ...).
            else -> rec.error?.takeIf { !it.startsWith("OutOfMemoryError") }?.substringAfter(": ")?.takeIf { com.vidzy.app.ui.Txt.hasHebrew(it) } ?: friendly(rec)
        }
    }

    /** LTX-Video on the NPU: from text, or from a start picture when [image] is given. */
    fun generateLtx(ctx: Context, spec: ModelSpec, prompt: String, seed: Long, image: Bitmap?) {
        val v = com.vidzy.app.engine.NewModels.ltxVariant(spec.id) ?: return
        val params = mapOf("seed" to seed, "size" to "${v.shape.width}x${v.shape.height}", "frames" to v.shape.frames, "steps" to 8,
            "mode" to if (image != null) "image" else "text")
        launchOnce<GenResult>(ctx, spec, prompt, params, { lastVideo = it; lastImage = null; it.video }) { run ->
            com.vidzy.app.engine.LtxEngine(ctx, Packs.dir(ctx, spec.id), v).use { e ->
                e.generate(prompt, seed, image, run, videoFile(ctx, run.id), cancelCheck()) { p ->
                    update(JobState(JobKind.GENERATE, p.step, p.fraction, p.detail, model = spec.id))
                }
            }
        }
    }

    /** InstructPix2Pix on the NPU: changes [image] by a written instruction. */
    fun editImage(ctx: Context, instruction: String, seed: Long, image: Bitmap, keepPicture: Float) {
        val spec = com.vidzy.app.engine.NewModels.EDIT
        val params = mapOf("seed" to seed, "mode" to "edit", "steps" to com.vidzy.app.engine.EditMath.STEPS, "keep_picture" to keepPicture)
        launchOnce<com.vidzy.app.engine.ImageResult>(ctx, spec, instruction, params, { lastImage = it; lastVideo = null; it.file }) { run ->
            com.vidzy.app.engine.EditEngine(Packs.dir(ctx, spec.id)).use { e ->
                e.edit(image, instruction, seed, run, File(ctx.filesDir, "videos/${run.id}.png"), cancelCheck(), keepPicture) { p ->
                    update(JobState(JobKind.GENERATE, p.step, p.fraction, p.detail, model = spec.id))
                }
            }
        }
    }

    /**
     * Once per app version (and per CPU/GPU choice): a one-minute known-answer run before the first
     * Wan 2.1 video, so an engine that makes noise on this phone stops here with a clear message
     * instead of after a 20-minute run (see WanSelfTest).
     */
    /**
     * Runs the one-minute known-answer check before the first Wan 2.1 video of this app version.
     * On a wrong picture it first drops the experimental GPU, then tries the safer engine modes
     * (see [WanSelfTest.MODES]); the first mode that passes is kept for every later run.
     */
    private fun wanSelfTest(ctx: Context, spec: ModelSpec, run: Run) {
        val gpu = Prefs.gpuExperimental && com.vidzy.app.engine.Gpu.failedThisSession == null
        val key = "${BuildConfig.VERSION_CODE}:${if (gpu) "gpu" else "cpu"}"
        if (Prefs.wanSelfTestPassed == key) return
        val engine = wanFor(ctx, spec)
        val ref = WanSelfTest.reference(ctx)
        fun test(what: String): WanSelfTest.Result {
            val r = try {
                engine.selfTest(ref, run, cancelCheck()) { p ->
                    update(JobState(JobKind.GENERATE, p.step, p.fraction, "$SELF_TEST ($what) · " + p.detail, model = spec.id))
                }
            } catch (e: Exception) {
                // A diagnostic mode the engine rejects counts as a failed try; cancel and the heat stop still end the run.
                if (e is kotlinx.coroutines.CancellationException || e is com.vidzy.app.log.ThermalStop || cancelFlag ||
                    engine.mode == WanSelfTest.MODES[0]) throw e
                L.w("wan", "self-test in mode ${engine.mode.id} failed to run: ${e.message}", run.id)
                engine.close()
                WanSelfTest.Result(255f, 0f, 0)
            }
            L.i("wan", "self-test [$what, mode ${engine.mode.id}]: ${r.summary()}", run.id)
            return r
        }
        var r = test(if (gpu) "GPU" else engine.mode.label)
        if (r.ok) { L.i("wan", "self-test passed in mode ${engine.mode.id}", run.id); Prefs.saveWanSelfTestPassed(key); return }
        val notes = mutableListOf<String>()
        if (gpu) {
            // The GPU is the likeliest culprit: stop using it and check the CPU instead.
            L.w("gpu", "self-test failed on the GPU, trying the CPU", run.id)
            com.vidzy.app.engine.Gpu.markFailed("self-test: ${r.summary()}")
            notes += "ה-GPU הניסיוני יצר תמונה שגויה, אז היצירה רצה על ה-CPU."
            r = test(engine.mode.label)
        }
        // Try each safer mode after the one in use, in order.
        val start = WanSelfTest.MODES.indexOf(engine.mode)
        for (m in WanSelfTest.MODES.drop(start + 1)) {
            if (r.ok) break
            L.w("wan", "self-test failed in mode ${engine.mode.id}, trying ${m.id}", run.id)
            engine.mode = m
            r = test(m.label)
        }
        if (!r.ok) {
            engine.mode = WanSelfTest.MODES[0]
            throw IllegalStateException("בדיקת התקינות של Wan נכשלה בכל דרכי ההרצה: המנוע מייצר תמונה שגויה בטלפון הזה (${r.summary()}). " +
                "הפרטים במסך דוחות. כדאי להעתיק את הדוח ולשלוח אותו.")
        }
        L.i("wan", "self-test passed in mode ${engine.mode.id} (after failing in the modes before it)", run.id)
        if (engine.mode != WanSelfTest.MODES[0]) notes += "המנוע עובר לדרך הרצה בטוחה יותר: ${engine.mode.label}."
        Prefs.saveWanMode(engine.mode.id)
        wan.values.forEach { it.mode = engine.mode }
        Prefs.saveWanSelfTestPassed("${BuildConfig.VERSION_CODE}:cpu")
        if (notes.isNotEmpty()) message = notes.joinToString(" ")
    }

    /**
     * Test mode: run Wan in [id] (see [WanSelfTest.MODES]) from now on. The self-test runs again before
     * the next Wan 2.1 video, starting from this mode, so a phone-side diagnostic run says in the log
     * whether this mode passes.
     */
    fun setWanMode(id: String) {
        val m = WanSelfTest.mode(id)
        Prefs.saveWanMode(m.id)
        Prefs.saveWanSelfTestPassed("")
        wan.values.forEach { it.mode = m }
        L.i("wan", "engine mode set by hand: ${m.id}; the self-test runs again before the next video")
    }

    /** Out of memory: close every loaded graph so the app stays alive, and say so plainly. */
    private fun afterFailure(rec: RunRec) {
        if (rec.error?.startsWith("OutOfMemoryError") == true) {
            L.e("memory", "out of memory in '${rec.failedStage}': closing the engine", run = rec.id)
            closeAll()
            System.gc()
        }
    }

    private fun friendly(rec: RunRec): String = when {
        rec.error?.startsWith("OutOfMemoryError") == true -> "נגמר הזיכרון בשלב \"${rec.failedStage}\". סגרתי את המודל כדי לשחרר זיכרון. כדאי לסגור אפליקציות אחרות ולנסות שוב"
        else -> "היצירה נכשלה" + (rec.failedStage?.let { " בשלב \"$it\"" } ?: "") + ". הפרטים במסך דוחות"
    }

    // ---- benchmark -------------------------------------------------------------------------

    /**
     * Runs [target] [count] times in a row with the same input. The first Neodragon run starts
     * cold (graphs closed first), the rest are warm; heat and battery are recorded per run, so the
     * first and the fifth run can be compared.
     */
    fun benchmark(ctx: Context, target: BenchTarget, count: Int, quality: Quality, cooldownSec: Int) = launch(ctx, JobKind.BENCHMARK) {
        L.i("bench", "start ${target.name} x$count (${quality.name}), thermal ${Sensors.thermalName()}, battery ${Sensors.battery().percent}%")
        if (target != BenchTarget.CANARY) closeAll()
        for (i in 0 until count) {
            coroutineContext.ensureActive()
            if (i > 0 && cooldownSec > 0) {
                update(JobState(JobKind.BENCHMARK, "cooldown", 0f, "הפסקה של $cooldownSec שניות", i, count))
                delay(cooldownSec * 1000L)
            }
            val params = mapOf("mode" to target.name.lowercase(), "series_index" to i + 1, "series_count" to count,
                "cold" to (i == 0), "quality" to quality.name, "seed" to BENCH_SEED, "prompt" to Prefs.promptForLog(BENCH_PROMPT),
                "avail_mb" to Mem.availMb())
            val (rec, res) = Runs.track("benchmark", when (target) { BenchTarget.CANARY -> "canary"; BenchTarget.NEODRAGON -> "neodragon"; BenchTarget.WAN21 -> Models.WAN21.id }, params) { run ->
                withContext(Dispatchers.Default) {
                    when (target) {
                        BenchTarget.CANARY -> {
                            update(JobState(JobKind.BENCHMARK, "canary", 0.5f, "בדיקת NPU בתהליך נפרד", i, count))
                            val t0 = System.currentTimeMillis()
                            val r = try { Probe.canary(ctx) } catch (e: Exception) {
                                if (e !is kotlinx.coroutines.CancellationException || e is kotlinx.coroutines.TimeoutCancellationException)
                                    run.addStage("בדיקת NPU (תהליך נפרד)", System.currentTimeMillis() - t0, false, e.message)
                                if (e is com.vidzy.app.engine.ProbeCrashed) { delay(1500); com.vidzy.app.log.Crashes.refresh() }
                                if (e is kotlinx.coroutines.TimeoutCancellationException) throw IllegalStateException("בדיקת ה-NPU לא הסתיימה תוך 3 דקות")
                                throw e
                            }
                            run.addStage("טעינת canary ל-NPU", r.loadMs, true)
                            run.addStage("הרצת canary ×${r.execMs.size}", r.execMs.sum(), r.ok, "חציון ${r.medianMs} מ\"ש · SNR %.1f dB".format(r.snrDb))
                            if (!r.ok) throw IllegalStateException("תוצאת ה-NPU לא תואמת (SNR %.1f dB)".format(r.snrDb))
                            r
                        }
                        BenchTarget.NEODRAGON -> engineFor(ctx).generate(GenRequest(BENCH_PROMPT, BENCH_SEED, quality, null, checkpoint = false), run,
                            videoFile(ctx, run.id), cancelCheck()) { p ->
                            update(JobState(JobKind.BENCHMARK, p.step, p.fraction, p.detail, i, count))
                        }.also { lastVideo = it; lastImage = null; VideoLibrary.writeMeta(it.video, BENCH_PROMPT, run.model, bench = true,
                            seed = BENCH_SEED, setting = quality.name, mode = "text") }
                        BenchTarget.WAN21 -> {
                            val preset = Models.WAN21.presets.first { it.id == (if (quality == Quality.DRAFT) "draft" else "normal") }
                            wanFor(ctx, Models.WAN21).generate(WanRequest(BENCH_PROMPT, BENCH_SEED, preset), run, videoFile(ctx, run.id), cancelCheck()) { p ->
                                update(JobState(JobKind.BENCHMARK, p.step, p.fraction, p.detail, i, count, model = Models.WAN21.id))
                            }.also { lastVideo = it; lastImage = null; VideoLibrary.writeMeta(it.video, BENCH_PROMPT, run.model, bench = true,
                                seed = BENCH_SEED, setting = preset.id, mode = "text") }
                        }
                    }
                }
            }
            lastRun = rec
            afterFailure(rec)
            if (rec.status != Status.OK) { message = if (rec.status == Status.CANCELLED) "המדידה נעצרה" else rec.error ?: rec.status.he; break }
            if (res == null) break
        }
        L.i("bench", "series done, thermal ${Sensors.thermalName()}, battery ${Sensors.battery().percent}%")
    }

    // ---- packs -----------------------------------------------------------------------------

    /** A model whose files come from fixed addresses (Wan): the manifest is built into the app. */
    fun downloadModel(ctx: Context, spec: ModelSpec) = launch(ctx, JobKind.DOWNLOAD) {
        closeAll()
        withContext(Dispatchers.IO) {
            Packs.downloadManifest(ctx, spec.id, spec.manifestJson(), null, { cancelFlag }) { p ->
                update(JobState(JobKind.DOWNLOAD, p.file, Dl.fraction(p.done, p.total), com.vidzy.app.ui.Fmt.ltr("${p.done shr 20} / ${p.total shr 20} MB"),
                    p.fileIndex, p.files))
            }
        }
        message = "המודל הותקן: ${spec.title}"
    }

    fun deleteModel(ctx: Context, id: String) {
        if (busy) return
        com.vidzy.app.lab.Lab.refuse()?.let { message = it; return }  // LAB
        closeAll(); Packs.delete(ctx, id)
    }

    fun download(ctx: Context, url: String) = launch(ctx, JobKind.DOWNLOAD) {
        if (url.isBlank()) throw IllegalStateException("צריך כתובת של חבילת המודל")
        closeAll()
        withContext(Dispatchers.IO) {
            Packs.download(ctx, Packs.NEODRAGON, url, { cancelFlag }) { p ->
                update(JobState(JobKind.DOWNLOAD, p.file, Dl.fraction(p.done, p.total), com.vidzy.app.ui.Fmt.ltr("${p.done shr 20} / ${p.total shr 20} MB"),
                    p.fileIndex, p.files))
            }
        }
        message = "המודל הותקן"
    }

    fun import(ctx: Context, tree: Uri) = launch(ctx, JobKind.IMPORT) {
        withContext(Dispatchers.IO) {
            closeNeodragon()
            Packs.importFolder(ctx, Packs.NEODRAGON, tree, { cancelFlag }) { p ->
                update(JobState(JobKind.IMPORT, p.file, Dl.fraction(p.done, p.total), com.vidzy.app.ui.Fmt.ltr("${p.done shr 20} / ${p.total shr 20} MB"),
                    p.fileIndex, p.files))
            }
        }
        message = "המודל הותקן"
    }
}
