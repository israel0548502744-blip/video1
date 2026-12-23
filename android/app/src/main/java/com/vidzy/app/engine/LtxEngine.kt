package com.vidzy.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import com.vidzy.app.log.Device
import com.vidzy.app.log.L
import com.vidzy.app.log.Run
import org.json.JSONObject
import java.io.File
import java.util.Random

/**
 * LTX-Video 2B 0.9.8 distilled on the Snapdragon 8 Elite NPU: text to video, and image to video
 * when a start picture is given. 8 steps, no guidance.
 *
 *  1. text:   T5-XXL (4-bit) on the CPU ([T5Native]), freed before anything else loads
 *  2. image:  ltxv_vae_enc_<W>x<H>.bin (NPU), only with a start picture
 *  3. motion: ltxv_chunk0..3.bin (NPU), 28 transformer blocks in 4 files, run 8 times
 *  4. decode: ltxv_vae_<W>x<H>x<F>.bin (NPU), in windows when F is shorter than the video
 *
 * The files are raw QNN context binaries, run by the same in-process runner as Neodragon
 * ([QnnDirectCache]). Tensor names and shapes are read from the files ([LtxBind]). Written from the
 * published model, not from LLM-Hub's runner (that code is under a non-commercial license).
 */
class LtxEngine(private val ctx: Context?, private val packDir: File, private val variant: LtxVariant,
                /** Tests put stand-ins here for the NPU and for T5. */
                graphs: NpuGraphs? = null,
                private val t5: (path: String, text: String, maxLen: Int, pad: Boolean, threads: Int) -> T5Native.Encoded = T5Native::encode) : AutoCloseable {
    companion object {
        const val MAX_COOL_MS = 5 * 60_000L
        const val SPEC_FILE = "ltx_spec.json"
        /** Per-channel latent statistics, made by tools/ltx/latent_stats.py: in the app's assets or in the pack. */
        const val STATS_FILE = "ltx_latent_stats.json"
        val CHUNKS = (0..3).map { "ltxv_chunk$it" }

        /** Steps shown on the progress screen, in order. */
        val STEPS = listOf("text" to "קידוד הטקסט", "image" to "קידוד התמונה", "dit" to "יצירת התנועה (NPU)",
            "decode" to "פענוח הפריימים", "save" to "שמירת MP4")

        const val NO_NPU = "LTX-Video רץ רק על ה-NPU של Snapdragon 8 Elite (כמו ב-Galaxy S25)"

        fun stats(json: String): LtxMath.Stats = JSONObject(json).let { o ->
            fun arr(k: String) = o.getJSONArray(k).let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
            LtxMath.Stats(arr("mean"), arr("std"))
        }
    }

    data class Progress(val step: String, val fraction: Float, val detail: String)

    private val shape = variant.shape
    private val spec: JSONObject = File(packDir, SPEC_FILE).takeIf { it.exists() }?.let { JSONObject(it.readText()) } ?: JSONObject()
    private val explicit: Map<String, String> = spec.optJSONObject("bind")?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } } ?: emptyMap()
    /** Whether the decoder and encoder graphs leave the per-channel statistics to the app. */
    private val appNormalizes = spec.optBoolean("app_normalizes", true)

    private val cache: NpuGraphs = graphs ?: QnnDirectCache(ctx!!, packDir) { "${variant.folder}/$it.bin" }

    private val stats: LtxMath.Stats by lazy {
        val f = File(packDir, STATS_FILE)
        stats(if (f.exists()) f.readText() else try { ctx!!.assets.open("ltx/$STATS_FILE").bufferedReader().use { it.readText() } }
            catch (e: java.io.IOException) { throw IllegalStateException("חסר הקובץ $STATS_FILE (הממוצעים של המפענח). בלעדיו הצבעים יוצאים שגויים") })
    }

    /** What is wrong before anything runs, in Hebrew; null when all is well. */
    private fun blocked(): String? {
        if (Device.chip() != "sm8750") return NO_NPU
        return QnnNative.check(ctx!!)?.replace("Neodragon", "LTX-Video")
    }

    // ---- text ----------------------------------------------------------------------------------

    /** What the transformer needs to know about the prompt. */
    private class Text(val hidden: FloatArray, val len: Int, val real: Int)

    private fun encodeText(prompt: String, inputs: List<IoSpec>, run: Run): Text {
        val len = LtxBind.textLen(inputs) ?: throw IllegalStateException("${CHUNKS[0]}: אין קלט טקסט של ${LtxMath.TEXT_DIM}")
        // With a mask the padding never counts, so only the prompt's own words are encoded (faster).
        val masked = inputs.any { LtxBind.role(it, shape, len).let { r -> r == LtxBind.Role.MASK_ONES || r == LtxBind.Role.MASK_BIAS } }
        val e = run.stage("מקודד טקסט T5-XXL") {
            t5(File(packDir, variant.t5File).absolutePath, prompt, len, !masked, WanEngine.threadsFor(Runtime.getRuntime().availableProcessors()))
        }
        require(e.dim == LtxMath.TEXT_DIM) { "T5: ${e.dim}" }
        return Text(if (e.rows == len) e.hidden else e.hidden.copyOf(len * e.dim), len, e.real)
    }

    // ---- start picture -------------------------------------------------------------------------

    /** Centre crop to the video's shape, scaled, planar RGB in [-1, 1]. */
    private fun picture(b: Bitmap): FloatArray {
        val w = shape.width; val h = shape.height
        val k = minOf(b.width.toFloat() / w, b.height.toFloat() / h)
        val cw = (w * k).toInt().coerceIn(1, b.width); val ch = (h * k).toInt().coerceIn(1, b.height)
        val x0 = (b.width - cw) / 2; val y0 = (b.height - ch) / 2
        val s = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(s).drawBitmap(b, Rect(x0, y0, x0 + cw, y0 + ch), Rect(0, 0, w, h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return Pixels.toPlanar(s)
    }

    /** The start picture as normalized latent tokens of one frame. */
    private fun encodeImage(planar: FloatArray, run: Run): FloatArray {
        val g = "ltxv_vae_enc_${shape.width}x${shape.height}"
        val s = cache.spec(g, run)
        val io = s.inputs.singleOrNull() ?: throw IllegalStateException("$g: ציפיתי לקלט אחד, יש ${s.inputs.map { it.name }}")
        require(io.count == planar.size) { "$g: קלט ${io.shape.joinToString("×")}" }
        val hw = shape.width * shape.height
        val x = if (io.shape.last() == 3L) LtxMath.transpose(planar, 3, hw) else planar
        val res = run.stage("קידוד התמונה") { cache.run(g, mapOf(io.name to x), run) }
        val n = shape.frameTokens
        val o = s.outputs.firstOrNull { it.count == n * LtxMath.CHANNELS } ?: throw IllegalStateException("$g: אין פלט בגודל של פריים אחד")
        val v = res.getValue(o.name)
        val tokens = if (LtxBind.latentRole(o) == LtxBind.Role.LATENT_TOKENS) v else LtxMath.transpose(v, LtxMath.CHANNELS, n)
        cache.release(g)
        return if (appNormalizes) LtxMath.normalize(tokens, stats) else tokens
    }

    // ---- transformer ---------------------------------------------------------------------------

    private val fps = spec.optDouble("rope_fps", LtxMath.FPS.toDouble()).toFloat()
    private val rope by lazy { LtxMath.rope(shape, fps) }
    private val ropeHalf by lazy { LtxMath.rope(shape, fps, half = true) }
    private var planLogged = false

    private fun made(role: LtxBind.Role, io: IoSpec, lat: FloatArray, sigma: Float, scale: Float, clean: Int, text: Text): FloatArray = when (role) {
        LtxBind.Role.LATENT_TOKENS -> lat
        LtxBind.Role.LATENT_CHANNELS_FIRST -> LtxMath.transpose(lat, shape.tokens, LtxMath.CHANNELS)
        LtxBind.Role.TIMESTEP -> LtxMath.timesteps(sigma, scale, shape, clean, io.count)
        LtxBind.Role.TEXT -> text.hidden
        LtxBind.Role.MASK_ONES -> FloatArray(text.len) { if (it < text.real) 1f else 0f }
        LtxBind.Role.MASK_BIAS -> FloatArray(text.len) { if (it < text.real) 0f else -10000f }
        LtxBind.Role.ROPE_COS -> rope.first
        LtxBind.Role.ROPE_SIN -> rope.second
        LtxBind.Role.ROPE_COS_HALF -> ropeHalf.first
        LtxBind.Role.ROPE_SIN_HALF -> ropeHalf.second
        LtxBind.Role.COORDS -> LtxMath.coords(shape, fps).let { if (io.shape.last() == 3L) LtxMath.transpose(it, 3, shape.tokens) else it }
    }

    /** One pass of the 28 blocks: the flow v for [lat] at [sigma], as tokens. */
    private fun transformer(lat: FloatArray, sigma: Float, scale: Float, clean: Int, text: Text, run: Run, checkCancel: () -> Unit,
                            show: (String) -> Unit, onPart: (Int) -> Unit): FloatArray {
        val pool = HashMap<String, FloatArray>()
        val avail = ArrayList<LtxBind.Avail>()
        for ((i, name) in CHUNKS.withIndex()) {
            checkCancel()
            HeatGate.check(run, checkCancel, MAX_COOL_MS, resumable = false, show = show)
            onPart(i)
            val g = cache.spec(name, run)
            val plan = LtxBind.plan(name, g.inputs, avail, shape, text.len, explicit)
            if (!planLogged) L.i("ltx", "bind $name: " + g.inputs.joinToString { io ->
                "${io.name}[${io.shape.joinToString("x")}]<-" + when (val s = plan.getValue(io.name)) { is LtxBind.Source.Pool -> s.key; is LtxBind.Source.Made -> s.role.name } } +
                " => " + g.outputs.joinToString { "${it.name}[${it.shape.joinToString("x")}]" }, run.id)
            val feed = g.inputs.associate { io ->
                io.name to when (val s = plan.getValue(io.name)) {
                    is LtxBind.Source.Pool -> pool[s.key] ?: throw IllegalStateException("$name: אין ערך ל-${s.key}")
                    is LtxBind.Source.Made -> made(s.role, io, lat, sigma, scale, clean, text)
                }
            }
            val out = cache.run(name, feed, run)
            for (o in g.outputs) { pool["$name.${o.name}"] = out.getValue(o.name); avail += LtxBind.Avail(name, o.name, o.count) }
            if (i == CHUNKS.lastIndex) {
                planLogged = true
                val forced = spec.optString("final").takeIf { it.isNotEmpty() }?.substringAfter('.')
                val f = g.outputs.firstOrNull { it.name == forced } ?: LtxBind.finalOutput(g.outputs, shape)
                val v = out.getValue(f.name)
                return if (LtxBind.latentRole(f) == LtxBind.Role.LATENT_TOKENS) v else LtxMath.transpose(v, LtxMath.CHANNELS, shape.tokens)
            }
        }
        error("no chunks")
    }

    /** The 8 steps. Returns clean, normalized latent tokens. */
    private fun sample(text: Text, image: FloatArray?, rng: Random, run: Run, checkCancel: () -> Unit, onProgress: (Progress) -> Unit): FloatArray {
        cache.cycle = CHUNKS
        val sig = LtxMath.SIGMAS
        val steps = sig.size - 1
        val clean = if (image != null) shape.frameTokens else 0
        var lat = LtxMath.noise(rng, shape.tokens * LtxMath.CHANNELS)
        // Two conventions exist for the timestep a graph takes (0..1000 or 0..1), and the file does
        // not say which: the first step tells (LtxMath.MIN_FIRST_CORRELATION).
        var scales = if (spec.has("timestep_scale")) listOf(spec.getDouble("timestep_scale").toFloat()) else listOf(1000f, 1f)
        for (k in 0 until steps) {
            if (image != null) LtxMath.putPicture(lat, image, sig[k], rng)
            fun pass(scale: Float) = run.stage("LTX צעד ${k + 1}/$steps") {
                transformer(lat, sig[k], scale, clean, text, run, checkCancel, show = { msg -> onProgress(Progress("dit", k / steps.toFloat(), msg)) }) { i ->
                    onProgress(Progress("dit", (k * CHUNKS.size + i) / (steps * CHUNKS.size).toFloat(), "צעד ${k + 1} מתוך $steps, חלק ${i + 1} מתוך ${CHUNKS.size}"))
                }
            }
            val v: FloatArray
            if (k == 0) {
                val tried = ArrayList<Triple<Float, Double, FloatArray>>()
                for (s in scales) {
                    val r = pass(s)
                    val c = LtxMath.correlation(r, lat, clean * LtxMath.CHANNELS)
                    L.i("ltx", "first step, timestep scale $s: correlation with the noise %.3f".format(c), run.id)
                    tried += Triple(s, if (c.isNaN()) -2.0 else c, r)
                    if (c >= 0.6) break
                }
                val best = tried.maxBy { it.second }
                if (best.second < LtxMath.MIN_FIRST_CORRELATION) throw IllegalStateException(
                    "LTX-Video עונה תשובה לא הגיונית בצעד הראשון (${"%.2f".format(best.second)}), אז עצרתי במקום ליצור סרטון של רעש. הפרטים בדוח")
                scales = listOf(best.first); v = best.third
            } else v = pass(scales[0])
            lat = LtxMath.euler(lat, v, sig[k], sig[k + 1])
        }
        if (image != null) LtxMath.putPicture(lat, image, 0f, null)
        cache.cycle = emptyList()
        return lat
    }

    // ---- decode --------------------------------------------------------------------------------

    private fun decode(tokens: FloatArray, rng: Random, run: Run, checkCancel: () -> Unit, onFrame: (IntArray) -> Unit): Int {
        val g = "ltxv_vae_${shape.width}x${shape.height}x${shape.vaeFrames}"
        val s = cache.spec(g, run)
        val win = shape.vaeLatT; val per = shape.frameTokens * LtxMath.CHANNELS
        val latIo = s.inputs.firstOrNull { it.count == win * per } ?: throw IllegalStateException("$g: אין קלט בגודל של $win פריימים סמויים")
        val rest = s.inputs - latIo
        rest.firstOrNull { it.count != 1 }?.let { throw IllegalStateException("$g: קלט לא מוכר '${it.name}' (${it.shape.joinToString("×")})") }
        val w = shape.width; val h = shape.height; val hw = w * h
        val o = s.outputs.firstOrNull { it.count == 3 * hw * shape.vaeFrames } ?: throw IllegalStateException("$g: אין פלט בגודל של ${shape.vaeFrames} פריימים")
        val dt = spec.optDouble("decode_timestep", LtxMath.DECODE_TIMESTEP.toDouble()).toFloat()

        var x = LtxMath.mixNoise(tokens, rng, spec.optDouble("decode_noise", LtxMath.DECODE_NOISE.toDouble()).toFloat())
        if (appNormalizes) x = LtxMath.denormalize(x, stats)
        val windows = LtxMath.decodeWindows(shape.latT, win)
        /** The last frames shown to be blended with the next window, by video frame number. */
        val tail = HashMap<Int, IntArray>()
        var made = 0
        for ((wi, wd) in windows.withIndex()) {
            checkCancel()
            HeatGate.check(run, checkCancel, MAX_COOL_MS, resumable = false) { L.i("ltx", it, run.id) }
            val part = x.copyOfRange(wd.start * per, (wd.start + win) * per)
            val feed = HashMap<String, FloatArray>()
            feed[latIo.name] = if (LtxBind.latentRole(latIo) == LtxBind.Role.LATENT_TOKENS) part else LtxMath.transpose(part, win * shape.frameTokens, LtxMath.CHANNELS)
            for (r in rest) feed[r.name] = floatArrayOf(dt)
            val v = run.stage("פענוח" + if (windows.size > 1) " חלק ${wi + 1}/${windows.size}" else "") { cache.run(g, feed, run) }.getValue(o.name)
            // Frames of the next window's overlap wait here instead of going out now.
            val next = windows.getOrNull(wi + 1)
            val holdFrom = next?.let { LtxMath.videoFrame(it.start, it.fadeFrom) } ?: Int.MAX_VALUE
            for (f in wd.fadeFrom until shape.vaeFrames) {
                val at = LtxMath.videoFrame(wd.start, f)
                val px = Pixels.frame(v, o.shape, f, shape.vaeFrames, w, h)
                if (f < wd.keepFrom) tail.remove(at)?.let { old -> LtxMath.fade(old, px, (f - wd.fadeFrom + 1f) / (wd.keepFrom - wd.fadeFrom + 1f)) }
                if (at >= holdFrom) tail[at] = px else { onFrame(px); made++ }
            }
        }
        return made
    }

    // ---- the whole run -------------------------------------------------------------------------

    fun generate(prompt: String, seed: Long, image: Bitmap?, run: Run, out: File, checkCancel: () -> Unit, onProgress: (Progress) -> Unit): GenResult {
        blocked()?.let { throw IllegalStateException(it) }
        run.stage("בדיקת גרסת הקבצים") { QnnVersion.check(ctx!!, File(packDir, "${variant.folder}/${CHUNKS[0]}.bin")) }
        var encoder: VideoEncoder? = null
        var poster: Bitmap? = null
        val count: Int
        try {
            count = render(prompt, seed, image?.let { picture(it) }, run, checkCancel, onProgress) { px ->
                val bmp = Bitmap.createBitmap(px, shape.width, shape.height, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
                AiMark.draw(bmp)
                if (poster == null) poster = bmp
                val e = encoder ?: VideoEncoder(out, shape.width, shape.height, LtxMath.FPS).also { encoder = it }
                e.add(bmp)
            }
            onProgress(Progress("save", 0f, ""))
            run.stage("שמירת MP4") { encoder!!.finish() }
        } catch (e: Throwable) { encoder?.abort(); throw e }
        return GenResult(out, poster!!, count, shape.width, shape.height, LtxMath.FPS)
    }

    /** Everything but the phone's own parts: from the words (and [picture], planar RGB in [-1, 1]) to ARGB frames. */
    internal fun render(prompt: String, seed: Long, picture: FloatArray?, run: Run, checkCancel: () -> Unit,
                        onProgress: (Progress) -> Unit, onFrame: (IntArray) -> Unit): Int {
        if (appNormalizes) stats  // missing statistics must stop the run now, not after the transformer
        val rng = Random(seed)

        // The transformer's own inputs say how long the text must be, so its first part opens for a look.
        onProgress(Progress("text", 0f, "T5"))
        val inputs = cache.spec(CHUNKS[0], run).inputs
        cache.release(CHUNKS[0])  // T5 needs the room
        val text = encodeText(prompt, inputs, run)
        checkCancel()

        val pic = picture?.let { onProgress(Progress("image", 0f, "")); encodeImage(it, run) }
        checkCancel()
        val lat = sample(text, pic, rng, run, checkCancel, onProgress)
        CHUNKS.forEach { cache.release(it) }
        checkCancel()

        onProgress(Progress("decode", 0f, ""))
        var n = 0
        return decode(lat, rng, run, checkCancel) { px ->
            onFrame(px); n++
            onProgress(Progress("decode", n / shape.frames.toFloat(), "פריים $n מתוך ${shape.frames}"))
        }
    }

    override fun close() = cache.close()
}
