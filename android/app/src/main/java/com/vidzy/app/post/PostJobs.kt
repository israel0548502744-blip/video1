package com.vidzy.app.post

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.JobKind
import com.vidzy.app.JobState
import com.vidzy.app.Jobs
import com.vidzy.app.Prefs
import com.vidzy.app.engine.EncodedAudio
import com.vidzy.app.engine.FastWanEngine
import com.vidzy.app.engine.HeatGate
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.ThermalGuard
import com.vidzy.app.engine.VideoEncoder
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.log.L
import com.vidzy.app.log.Run
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Runs
import com.vidzy.app.log.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Edits and continuations as background jobs: the same foreground service, reports, cancel button
 * and one-job-at-a-time rule as a generation. The source file is only ever read; the result is a new
 * file that appears in the gallery once it is complete.
 */
object PostJobs {
    /** The name edits have in the reports. */
    const val MODEL = "post"
    private const val COOL_MS = 3 * 60_000L

    /** The last finished edit, shown in the editor. */
    var last by mutableStateOf<File?>(null); internal set

    private fun tmpDir(ctx: Context) = File(ctx.cacheDir, "post").apply { deleteRecursively(); mkdirs() }

    private fun room(ctx: Context, bytes: Long) {
        val free = ctx.cacheDir.usableSpace; val need = bytes + (300L shl 20)
        if (free < need) throw IllegalStateException("אין מספיק מקום פנוי לעריכה: צריך זמנית ${need shr 20} MB, פנויים ${free shr 20} MB")
    }

    fun edit(ctx: Context, source: File, spec: EditSpec, prompt: String?, model: String?) = Jobs.launch(ctx, JobKind.EDIT) {
        val before = PostMeta.read(source)
        val params = mapOf("source" to source.name, "motion" to spec.motion.name, "speed" to spec.speed, "repeat" to spec.repeat,
            "trim" to "${spec.start}-${spec.end}", "smooth" to spec.smooth.name, "upscale" to spec.upscale, "strength" to spec.strength,
            "format" to spec.format.name, "gif" to spec.gif, "music" to (spec.music != null), "text_len" to (spec.text?.text?.length ?: 0))
        val (rec, res) = Runs.track("edit", MODEL, params) { run ->
            withContext(Dispatchers.Default) {
                val dir = tmpDir(ctx)
                try {
                    val part = File(dir, run.id + if (spec.gif) ".gif" else ".mp4")
                    val frames = render(ctx, source, spec, run, dir, part)
                    finish(ctx, part, prompt, model, before.copy(
                        edit = listOfNotNull(before.edit, spec.describe(frames)).joinToString(" · "), source = source.name))
                } finally { dir.deleteRecursively() }
            }
        }
        report(rec, res, "העותק הערוך מוכן. המקור לא השתנה.")
    }

    /** Moves the finished file into the library: until then the gallery does not see it. */
    private fun finish(ctx: Context, part: File, prompt: String?, model: String?, meta: PostMeta): File {
        val out = File(VideoLibrary.dir(ctx).apply { mkdirs() }, part.name)
        PostMeta.write(out, prompt, model, meta)
        if (!part.renameTo(out)) { part.copyTo(out, overwrite = true); part.delete() }
        return out
    }

    private fun report(rec: RunRec, res: File?, done: String) {
        if (res != null) { last = res; Jobs.message = done; return }
        Jobs.message = when (rec.status) {
            Status.CANCELLED -> "העריכה בוטלה. המקור לא השתנה."
            Status.THERMAL -> (rec.error?.substringAfter(": ") ?: rec.status.he) + ". המקור לא השתנה."
            else -> when {
                rec.error?.startsWith("OutOfMemoryError") == true -> "נגמר הזיכרון בעריכה. כדאי לסגור אפליקציות אחרות ולנסות שוב, או לבחור הגדלה קטנה יותר."
                // Our own messages are in Hebrew and say what to do; anything else is in the report.
                else -> rec.error?.substringAfter(": ")?.takeIf { m -> m.any { it in '\u0590'..'\u05FF' } }
                    ?: ("העריכה נכשלה" + (rec.failedStage?.let { " בשלב \"$it\"" } ?: "") + ". הפרטים במסך דוחות. המקור לא השתנה.")
            }
        }
    }

    private fun show(step: String, f: Float, detail: String) = Jobs.update(JobState(JobKind.EDIT, step, f, detail, model = MODEL))

    /** Runs [spec] on [source] into [part]. Returns how many frames the source has. */
    private fun render(ctx: Context, source: File, spec: EditSpec, run: Run, dir: File, part: File): Int {
        val check = Jobs.cancelCheck()
        val info = VideoInfo.of(source)
        val range = Timeline.range(info.frames, spec)
        room(ctx, DecodedVideo.bytes(info, range))
        L.i("post", "source ${info.w}x${info.h}, ${info.frames} frames at ${info.fps}, sound=${info.sound}", run.id)
        show("open", 0f, "קורא את הסרטון")
        val video = run.stage("קריאת הסרטון") {
            DecodedVideo(source, info, range, File(dir, "source.raw"), check) { i, n -> show("open", 0.2f * i / n, "קורא את הסרטון: פריים $i מתוך $n") }
        }
        video.use {
            PostModels.Session(ctx, run).use { models ->
                val interp = if (spec.smooth != Smooth.OFF) models.interpolator() ?: throw IllegalStateException("המודל לתנועה חלקה לא מותקן") else null
                if (interp != null && !interp.fits(info.w, info.h)) throw IllegalStateException("הסרטון גדול מדי להחלקת התנועה. אפשר להחליק את המקור ואז לערוך.")
                val up = if (spec.upscale > 1) models.upscaler(spec.upscale, spec.strength) else null
                val out = Pipeline.outSize(info.w, info.h, spec)
                val text = spec.text?.takeIf { it.text.isNotBlank() }?.let { t -> run.stage("ציור הטקסט") { TextOverlay.draw(ctx, t, out.w, out.h, spec.tall) } }
                val pipe = Pipeline(video, spec, interp, up, text) { w, h ->
                    room(ctx, w.toLong() * h * 4 * (range.last - range.first + 1))
                    DiskFrames(File(dir, "done.raw"), w, h)
                }
                val sound = if (spec.gif) null else sound(ctx, source, info, spec, range, pipe.plan.seconds, run, check)
                write(run, pipe, part, sound, dir, check, heavy = interp != null || up != null)
            }
        }
        return info.frames
    }

    private fun write(run: Run, pipe: Pipeline, part: File, sound: EncodedAudio?, dir: File, check: () -> Unit, heavy: Boolean) {
        val gif = part.extension == "gif"
        var slow = false; var made = 0
        val gate = {
            check()
            // The models heat the phone: look at the temperature about once a second of video.
            if (heavy && made++ % 24 == 0) slow = HeatGate.gate(run, check, ThermalGuard.NPU, COOL_MS, slowOnTimeout = true,
                slowPauseMs = 10_000, slow = slow, resumable = false) { show("make", 0.2f, it) }
        }
        val progress = { i: Int, n: Int -> show("make", 0.2f + 0.75f * i / n, "מכין פריים $i מתוך $n") }
        if (gif) {
            val sink = GifSink(part, File(dir, "gif.raw"), pipe.plan.fps, check)
            try {
                run.stage("הכנת הפריימים") { pipe.run(sink, gate, progress) }
                show("save", 0.96f, "כותב GIF")
                run.stage("שמירת GIF") { sink.finish() }
            } finally { sink.close() }
        } else {
            val enc = VideoEncoder(part, pipe.out.w, pipe.out.h, pipe.plan.fps, sound)
            try {
                run.stage("הכנת הפריימים וקידוד") { pipe.run(EncoderSink(enc, pipe.out.w, pipe.out.h), gate, progress) }
                show("save", 0.97f, "שומר")
                run.stage("שמירת MP4") { enc.finish() }
            } catch (e: Throwable) { enc.abort(); throw e }
        }
        run.note("post_interpolate", pipe.interpolateMs, mapOf("frames" to pipe.interpolated, "cuts" to pipe.cuts))
        run.note("post_upscale", pipe.upscaleMs, mapOf("frames" to pipe.upscaled))
        run.note("post_compose", pipe.composeMs)
        L.i("post", "made ${pipe.out.w}x${pipe.out.h}, ${pipe.plan.shots.size} frames at ${pipe.plan.fps}, sound=${sound != null}, ${part.length() shr 10} KB", run.id)
    }

    /** The video's own sound (edited like the picture) and the chosen song, mixed. Null = a silent video. */
    private fun sound(ctx: Context, source: File, info: VideoInfo, spec: EditSpec, range: IntRange, seconds: Double, run: Run, check: () -> Unit): EncodedAudio? {
        val parts = ArrayList<Pair<Pcm, Float>>()
        if (info.sound && spec.sound > 0f) run.stage("הצליל של הסרטון") {
            AudioIn.fromVideo(source, check)?.let { parts += Sound.follow(it, range, info.fps, spec, seconds) to spec.sound }
        }
        spec.music?.let { m -> run.stage("מוזיקה") {
            show("sound", 0.2f, "מוסיף את השיר")
            parts += Sound.music(AudioIn.fromUri(ctx, Uri.parse(m.uri), m.startSec.toDouble(), seconds, check), seconds) to m.volume
        } }
        if (parts.isEmpty()) return null
        return run.stage("קידוד הצליל") { AudioOut.aac(Sound.mix(parts), check) }
    }

    // ---- continuing a video -----------------------------------------------------------------

    /** Why this video can't be continued now, in Hebrew, or null when it can. */
    fun whyNotExtend(ctx: Context, source: File): String? = when {
        PostMeta.read(source).extensions >= JoinedSource.MAX_EXTENSIONS -> "כבר יש ${JoinedSource.MAX_EXTENSIONS} המשכים. אחרי שלושה הצבעים והתמונה מתחילים להתקלקל."
        com.vidzy.app.log.Device.chip() != "sm8750" -> FastWanEngine.NO_NPU
        Packs.state(ctx, Models.FASTWAN.id) !is Packs.State.Ready -> "צריך את ${Models.FASTWAN.short}, שהופך תמונה לסרטון. אפשר להוריד אותו במסך המודלים."
        else -> null
    }

    /**
     * Makes two more seconds from the video's last picture (FastWan, image to video) and joins them
     * to it as a new file. The result is square, because that is the only shape FastWan makes.
     */
    fun extend(ctx: Context, source: File, prompt: String, seed: Long, model: String?) = Jobs.launch(ctx, JobKind.EDIT) {
        whyNotExtend(ctx, source)?.let { throw IllegalStateException(it) }
        val before = PostMeta.read(source)
        val params = mapOf("source" to source.name, "mode" to "extend", "extension" to before.extensions + 1, "seed" to seed, "prompt" to Prefs.promptForLog(prompt))
        val (rec, res) = Runs.track("edit", MODEL, params) { run ->
            withContext(Dispatchers.Default) {
                val dir = tmpDir(ctx); val check = Jobs.cancelCheck()
                try {
                    val info = VideoInfo.of(source)
                    val image = run.stage("הפריים האחרון") { VideoReader.one(source, info.frames - 1) }
                    Jobs.closeAll()   // FastWan needs the memory the other engines keep
                    val more = File(dir, "more.mp4")
                    FastWanEngine(Packs.dir(ctx, Models.FASTWAN.id)).use { e ->
                        e.generate(prompt, seed, image, run, more, check) { p ->
                            val i = FastWanEngine.STEPS.indexOfFirst { it.first == p.step }.coerceAtLeast(0)
                            show("extend", 0.85f * (i + p.fraction) / FastWanEngine.STEPS.size, "יוצר המשך: ${FastWanEngine.STEPS[i].second}" + if (p.detail.isBlank()) "" else " · ${p.detail}")
                        }
                    }
                    val part = File(dir, run.id + ".mp4")
                    joinFiles(source, info, more, run, dir, part, check)
                    finish(ctx, part, prompt, model, PostMeta(listOfNotNull(before.edit, "המשך").distinct().joinToString(" · "), source.name, before.extensions + 1))
                } finally { dir.deleteRecursively() }
            }
        }
        report(rec, res, "הסרטון הארוך מוכן. המקור לא השתנה.")
    }

    /** [first] followed by [more], with the joint cleaned up ([JoinedSource]) and both sounds kept. */
    private fun joinFiles(first: File, a: VideoInfo, more: File, run: Run, dir: File, part: File, check: () -> Unit) {
        val b = VideoInfo.of(more)
        show("join", 0.87f, "מחבר את שני החלקים")
        DecodedVideo(first, a, 0 until a.frames, File(dir, "a.raw"), check) { _, _ -> }.use { va ->
            DecodedVideo(more, b, 0 until b.frames, File(dir, "b.raw"), check) { _, _ -> }.use { vb ->
                val j = JoinedSource(va, vb)
                val pipe = Pipeline(j, EditSpec())
                val sound = if (!a.sound && !b.sound) null else run.stage("הצליל של שני החלקים") {
                    fun part(f: File, has: Boolean, from: Int, sec: Double): Pcm {
                        val p = if (has) AudioIn.fromVideo(f, check)?.let { Sound.normalize(it) } else null
                        val n = (sec * Sound.RATE).toInt()
                        return if (p == null) Pcm(Sound.RATE, Sound.CH, FloatArray(n * Sound.CH)) else Sound.slice(p, from, n)
                    }
                    val skip = j.dropped / b.fps.toDouble()
                    AudioOut.aac(Sound.join(listOf(part(first, a.sound, 0, j.firstCount / j.fps.toDouble()),
                        part(more, b.sound, (skip * Sound.RATE).toInt(), (j.count - j.firstCount) / j.fps.toDouble()))), check)
                }
                val enc = VideoEncoder(part, pipe.out.w, pipe.out.h, pipe.plan.fps, sound)
                try {
                    run.stage("חיבור וקידוד") { pipe.run(EncoderSink(enc, pipe.out.w, pipe.out.h), check) { i, n -> show("join", 0.87f + 0.1f * i / n, "מחבר: פריים $i מתוך $n") } }
                    run.stage("שמירת MP4") { enc.finish() }
                } catch (e: Throwable) { enc.abort(); throw e }
            }
        }
    }
}
