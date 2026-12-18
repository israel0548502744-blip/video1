package com.vidzy.app.engine

import android.graphics.Bitmap
import com.vidzy.app.log.L
import com.vidzy.app.ui.Fmt
import com.vidzy.app.log.Run
import java.io.File

data class WanRequest(val prompt: String, val seed: Long, val preset: WanPreset)

/**
 * Wan text-to-video on the CPU through stable-diffusion.cpp (see [SdNative]). One native call
 * does the whole generation; its progress events are turned into report stages, and the heat
 * guard runs between sampling steps (the native thread waits while the phone cools).
 */
class WanEngine(private val spec: ModelSpec, private val dir: File) : AutoCloseable {
    companion object {
        const val MAX_COOL_MS = 5 * 60_000L
        /**
         * Extra context options for stable-diffusion.cpp. Empty on purpose: its defaults already turn
         * flash attention on for the CPU ("auto") and keep the last 4 prompt encodings. Kept as one
         * place to try options on the phone (e.g. "vae_conv_direct=b:1").
         */
        const val CONTEXT_EXTRAS = ""
        /** Wan's usual negative prompt, in short English form. */
        const val NEGATIVE = "static, still image, blurry, low quality, worst quality, jpeg artifacts, deformed, ugly, extra fingers, watermark, subtitles"

        /** Steps shown on the progress screen, in order. */
        val STEPS = listOf("load" to "טעינת המודל", "text" to "קידוד הטקסט", "sample" to "יצירת התנועה",
            "decode" to "פענוח", "save" to "שמירת MP4")

        private fun stepOf(stage: String) = when (stage) {
            "loading" -> "load"; "preparing" -> "text"; "sampling" -> "sample"; "vae_decode" -> "decode"; else -> null
        }
        private fun heOf(step: String) = STEPS.firstOrNull { it.first == step }?.second ?: step

        /**
         * Worker threads for the CPU engine. Using every core keeps all of them busy (and spinning
         * between operations), which heats the phone fast and leaves nothing for the UI. Leaving
         * two cores free costs little speed on 8-core phones (S25: 2 prime + 6 performance cores).
         */
        fun threadsFor(cores: Int, preset: Int = 0): Int =
            if (preset > 0) preset.coerceIn(1, cores) else (cores - 2).coerceIn(2, 6).coerceAtMost(cores)
    }

    private var handle = 0L
    private var handleVae: Boolean? = null

    private fun file(name: String) = File(dir, name).absolutePath

    private fun context(fullVae: Boolean, threads: Int): Long {
        if (handle != 0L && handleVae == fullVae) return handle
        close()
        if (!SdNative.loaded) throw IllegalStateException("רכיב ה-CPU של Wan לא נטען בטלפון הזה. הפרטים במסך דוחות")
        val names = spec.files.map { it.name }
        val diff = names.first { it.startsWith("Wan") }
        val vae = names.firstOrNull { it.endsWith("_vae.safetensors") }
        val tae = names.firstOrNull { it.startsWith("taew") }
        // run_once: each part (text encoder, model, decoder) is freed right after its last use,
        // so the 3.6 GB text encoder is not held while the video model runs.
        val h = SdNative.create(file(diff), file(Models.UMT5.name), if (fullVae) vae?.let(::file) else null,
            if (fullVae) null else tae?.let(::file), threads, true, true, CONTEXT_EXTRAS)
        if (h == 0L) throw IllegalStateException("טעינת Wan נכשלה: ${SdNative.lastError()}")
        L.i("wan", "context ready: $diff, ${if (fullVae) "full VAE" else "tiny decoder"}, $threads threads")
        handle = h; handleVae = fullVae
        return h
    }

    fun generate(req: WanRequest, run: Run, out: File, checkCancel: () -> Unit, onProgress: (Neodragon.Progress) -> Unit): GenResult {
        val p = req.preset
        val threads = threadsFor(Runtime.getRuntime().availableProcessors(), p.threads)
        val h = run.stage("הכנת המנוע") { context(p.fullVae, threads) }
        L.i("wan", "generate ${p.width}x${p.height}, ${p.frames} frames, ${p.steps} steps, ${p.method}, cfg ${p.cfg}, seed ${req.seed}, " +
            "$threads threads, extras '${p.extras}'", run.id)

        var step = "load"
        var stepStart = System.currentTimeMillis()
        var stopError: Throwable? = null
        fun closeStep(ok: Boolean, note: String? = null) =
            run.addStage(heOf(step), System.currentTimeMillis() - stepStart, ok, note)

        onProgress(Neodragon.Progress("load", 0f, ""))
        // The step shown on screen. When a step reaches 100% the engine is silent while it loads the
        // next part (the video model after the text encoder can take a while), so the screen moves on
        // to the next step as "starting" instead of sitting on 100% of the finished one.
        var shown = 0
        val listener = SdProgress { stage, detail, done, total, stepSec ->
            if (stopError != null) return@SdProgress
            try {
                val s = stepOf(stage)
                // The engine reports "preparing" again between parts; steps only move forward.
                if (s != null && STEPS.indexOfFirst { it.first == s } > STEPS.indexOfFirst { it.first == step }) {
                    val took = System.currentTimeMillis() - stepStart
                    closeStep(true)
                    L.i("wan", "stage ${heOf(step)} done in $took ms, now ${heOf(s)}", run.id)
                    step = s; stepStart = System.currentTimeMillis()
                }
                val idx = STEPS.indexOfFirst { it.first == step }
                if (idx > shown) shown = idx
                val frac = if (total > 0) done.toFloat() / total else 0f
                // A step the step cache skips takes ~0 s; show seconds only for steps the model ran.
                val text = when {
                    stage == "sampling" && total > 0 -> "צעד $done מתוך $total" + if (stepSec >= 0.5f) " · %.0f שניות לצעד".format(stepSec) else ""
                    total > 0 -> Fmt.ltr("$done / $total")
                    else -> detail
                }
                if (frac >= 1f && idx == shown && idx < STEPS.size - 1) {
                    shown = idx + 1
                    L.i("wan", "${heOf(step)} at 100%, waiting for ${heOf(STEPS[shown].first)} to start", run.id)
                }
                if (shown > idx) onProgress(Neodragon.Progress(STEPS[shown].first, 0f, "מתחיל… (טוען את החלק הבא של המודל)"))
                else onProgress(Neodragon.Progress(step, frac, text))
                checkCancel()
                if (stage == "sampling" && done > 0)
                    HeatGate.check(run, checkCancel, MAX_COOL_MS, resumable = false) { msg -> onProgress(Neodragon.Progress(step, frac, msg)) }
            } catch (e: Throwable) {
                stopError = e
                SdNative.cancel(h)
            }
        }
        val t0 = System.currentTimeMillis()
        val frames = SdNative.generate(h, req.prompt, NEGATIVE, p.width, p.height, p.frames, p.steps, p.cfg, p.flowShift,
            req.seed, p.method, p.extras, listener)
        if (frames == null) {
            val err = SdNative.lastError()
            closeStep(false, err)
            stopError?.let { throw it }
            throw IllegalStateException("Wan נכשל: $err")
        }
        closeStep(true)
        L.i("wan", "native generation ${System.currentTimeMillis() - t0} ms, ${frames.size} frames", run.id)
        // The encoder reads width·height·3 bytes per frame; a short frame would crash the app.
        val need = p.width * p.height * 3
        if (frames.isEmpty()) throw IllegalStateException("Wan סיים בלי להחזיר אף פריים")
        frames.firstOrNull { it.size < need }?.let {
            throw IllegalStateException("Wan החזיר פריים בגודל לא צפוי (${it.size} בתים במקום $need)")
        }

        onProgress(Neodragon.Progress("save", 0f, ""))
        var poster: Bitmap? = null
        run.stage("שמירת MP4") {
            val enc = VideoEncoder(out, p.width, p.height, spec.fps)
            try {
                val px = IntArray(p.width * p.height)
                for ((i, rgb) in frames.withIndex()) {
                    for (k in px.indices) {
                        val o = k * 3
                        px[k] = (0xFF shl 24) or ((rgb[o].toInt() and 0xFF) shl 16) or ((rgb[o + 1].toInt() and 0xFF) shl 8) or (rgb[o + 2].toInt() and 0xFF)
                    }
                    val bmp = Bitmap.createBitmap(px, p.width, p.height, Bitmap.Config.ARGB_8888)
                    if (poster == null) poster = bmp.copy(Bitmap.Config.ARGB_8888, false)
                    enc.add(bmp); bmp.recycle()
                    onProgress(Neodragon.Progress("save", (i + 1f) / frames.size, "פריים ${i + 1}"))
                }
                enc.finish()
            } catch (e: Throwable) { enc.abort(); throw e }
        }
        L.i("wan", "video ${p.width}x${p.height}, ${frames.size} frames, ${out.length() shr 10} KB", run.id)
        return GenResult(out, poster ?: throw IllegalStateException("לא נוצרה תמונה מהסרטון"), frames.size, p.width, p.height, spec.fps)
    }

    override fun close() {
        if (handle != 0L) { SdNative.free(handle); handle = 0L; handleVae = null; L.i("wan", "context freed") }
    }
}
