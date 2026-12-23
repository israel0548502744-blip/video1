package com.vidzy.app.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One compiled size of LTX-Video. The NPU graphs have fixed shapes, so every size is its own set of
 * files. [vaeFrames]: frames the decoder graph makes per call; fewer than [frames] means the video is
 * decoded in overlapping windows.
 */
data class LtxShape(val width: Int, val height: Int, val frames: Int, val vaeFrames: Int = frames) {
    val latT get() = (frames - 1) / LtxMath.TIME_SCALE + 1
    val latH get() = height / LtxMath.SPACE_SCALE
    val latW get() = width / LtxMath.SPACE_SCALE
    val vaeLatT get() = (vaeFrames - 1) / LtxMath.TIME_SCALE + 1
    val frameTokens get() = latH * latW
    val tokens get() = latT * frameTokens
    init {
        require(width % LtxMath.SPACE_SCALE == 0 && height % LtxMath.SPACE_SCALE == 0) { "size ${width}x$height" }
        require(frames % LtxMath.TIME_SCALE == 1 && vaeFrames % LtxMath.TIME_SCALE == 1 && vaeFrames <= frames) { "frames $frames/$vaeFrames" }
    }
}

/**
 * The math around LTX-Video 2B 0.9.8 distilled, written from the published model (Lightricks'
 * paper arXiv 2501.00103 and the Apache-2.0 implementation in Hugging Face diffusers). Pure Kotlin,
 * tested on the JVM against values from that implementation (tools/ltx/reference.py).
 *
 * The VAE shrinks 32x32x8 pixels to one latent of 128 channels and the transformer takes every
 * latent as one token (no patches), so the app keeps latents as tokens: value [n·128 + c], with
 * n = (t·H + y)·W + x.
 */
object LtxMath {
    const val SPACE_SCALE = 32
    const val TIME_SCALE = 8
    const val CHANNELS = 128
    const val HIDDEN = 2048
    const val TEXT_DIM = 4096
    const val FPS = 24

    /** The distilled model's 8 noise levels (model card); no guidance, so one pass per step. */
    val SIGMAS = floatArrayOf(1f, 0.9937f, 0.9875f, 0.9812f, 0.975f, 0.9094f, 0.725f, 0.4219f, 0f)

    /** The decoder wants a little fresh noise and is told how much is left (LTX-Video 0.9.1 and later). */
    const val DECODE_TIMESTEP = 0.05f
    const val DECODE_NOISE = 0.025f
    /** Noise on the start picture's tokens, times sigma²: keeps the picture from freezing the motion. */
    const val IMAGE_NOISE = 0.15f

    fun noise(rng: java.util.Random, n: Int) = FloatArray(n) { rng.nextGaussian().toFloat() }

    // ---- layouts -------------------------------------------------------------------------------

    /** Tokens [N, 128] -> channels first [128, N], which is also NCTHW. Works both ways with [rows]/[cols] swapped. */
    fun transpose(a: FloatArray, rows: Int, cols: Int): FloatArray {
        require(a.size == rows * cols) { "transpose: ${a.size} values for ${rows}x$cols" }
        val out = FloatArray(a.size)
        for (r in 0 until rows) for (c in 0 until cols) out[c * rows + r] = a[r * cols + c]
        return out
    }

    // ---- conditioning --------------------------------------------------------------------------

    /**
     * Timestep per token: [sigma]·[scale], and 0 for the first [clean] tokens (the start picture is
     * not noisy). [count] is what the graph asks for: one value, one per latent frame or one per token.
     */
    fun timesteps(sigma: Float, scale: Float, shape: LtxShape, clean: Int, count: Int): FloatArray {
        val t = sigma * scale
        return when (count) {
            1 -> { require(clean == 0) { "הגרף מקבל זמן אחד לכל הסרטון, ולכן אי אפשר להתחיל מתמונה" }; floatArrayOf(t) }
            shape.latT -> FloatArray(count) { if (it * shape.frameTokens < clean) 0f else t }
            shape.tokens -> FloatArray(count) { if (it < clean) 0f else t }
            else -> throw IllegalArgumentException("timestep input with $count values")
        }
    }

    /** Pixel coordinates of every token, [3, N]: seconds, y, x. The first latent frame covers one video frame. */
    fun coords(shape: LtxShape, fps: Float = FPS.toFloat()): FloatArray {
        val n = shape.tokens
        val out = FloatArray(3 * n)
        for (t in 0 until shape.latT) for (y in 0 until shape.latH) for (x in 0 until shape.latW) {
            val i = (t * shape.latH + y) * shape.latW + x
            out[i] = maxOf(0, t * TIME_SCALE + 1 - TIME_SCALE) / fps
            out[n + i] = (y * SPACE_SCALE).toFloat()
            out[2 * n + i] = (x * SPACE_SCALE).toFloat()
        }
        return out
    }

    /**
     * Rotary position tables cos and sin, [N, 2048]: 341 frequencies per axis, 2 leading pads
     * (cos 1, sin 0), every value twice. With [half], each value once: [N, 1024].
     */
    fun rope(shape: LtxShape, fps: Float = FPS.toFloat(), half: Boolean = false): Pair<FloatArray, FloatArray> {
        val n = shape.tokens
        val per = HIDDEN / 6
        val pad = HIDDEN % 6
        val rep = if (half) 1 else 2
        val dim = HIDDEN / 2 * rep
        val padN = pad / 2 * rep
        val c = coords(shape, fps)
        val max = floatArrayOf(20f, 2048f, 2048f)
        val freq = DoubleArray(per) { 10000.0.pow(it.toDouble() / (per - 1)) * PI / 2 }
        val cos = FloatArray(n * dim); val sin = FloatArray(n * dim)
        for (i in 0 until n) {
            val row = i * dim
            for (k in 0 until padN) cos[row + k] = 1f
            for (a in 0 until 3) {
                val pos = c[a * n + i] / max[a] * 2.0 - 1.0
                for (f in 0 until per) {
                    val v = freq[f] * pos
                    val at = row + padN + (f * 3 + a) * rep
                    for (r in 0 until rep) { cos[at + r] = cos(v).toFloat(); sin[at + r] = sin(v).toFloat() }
                }
            }
        }
        return cos to sin
    }

    // ---- sampling ------------------------------------------------------------------------------

    /** Writes the picture's tokens over the first latent frame, with [noiseScale]·sigma² of noise on them. */
    fun putPicture(lat: FloatArray, picture: FloatArray, sigma: Float, rng: java.util.Random?, noiseScale: Float = IMAGE_NOISE) {
        val k = if (rng == null) 0f else noiseScale * sigma * sigma
        for (i in picture.indices) lat[i] = picture[i] + if (k > 0f) k * rng!!.nextGaussian().toFloat() else 0f
    }

    /** One Euler step of the flow: the model predicts v = noise − video, so x moves by (next − sigma)·v. */
    fun euler(x: FloatArray, v: FloatArray, sigma: Float, next: Float): FloatArray {
        require(x.size == v.size)
        val d = next - sigma
        return FloatArray(x.size) { x[it] + d * v[it] }
    }

    /** Pearson correlation of [a] and [b] from value [from] on; NaN inputs give NaN. */
    fun correlation(a: FloatArray, b: FloatArray, from: Int = 0): Double {
        require(a.size == b.size && from < a.size)
        val n = a.size - from
        var ma = 0.0; var mb = 0.0
        for (i in from until a.size) { ma += a[i]; mb += b[i] }
        ma /= n; mb /= n
        var sab = 0.0; var saa = 0.0; var sbb = 0.0
        for (i in from until a.size) { val x = a[i] - ma; val y = b[i] - mb; sab += x * y; saa += x * x; sbb += y * y }
        if (saa.isNaN() || sbb.isNaN()) return Double.NaN
        return if (saa == 0.0 || sbb == 0.0) 0.0 else sab / sqrt(saa * sbb)
    }

    /**
     * At the first step the input is pure noise and the model answers v = noise − video, so a
     * working engine's answer must resemble its input. A wrong timestep scale, wrong wiring or a
     * broken graph gives a low or negative correlation: better to stop there than to finish a
     * video of noise.
     */
    const val MIN_FIRST_CORRELATION = 0.35

    // ---- decode --------------------------------------------------------------------------------

    /** LTX's per-channel latent statistics (128 values each), stored in the VAE file. */
    class Stats(val mean: FloatArray, val std: FloatArray) {
        init { require(mean.size == CHANNELS && std.size == CHANNELS && std.all { it > 0f }) { "bad latent statistics" } }
    }

    fun normalize(tokens: FloatArray, s: Stats) = FloatArray(tokens.size) { val c = it % CHANNELS; (tokens[it] - s.mean[c]) / s.std[c] }
    fun denormalize(tokens: FloatArray, s: Stats) = FloatArray(tokens.size) { val c = it % CHANNELS; tokens[it] * s.std[c] + s.mean[c] }

    fun mixNoise(tokens: FloatArray, rng: java.util.Random, k: Float = DECODE_NOISE) =
        FloatArray(tokens.size) { tokens[it] * (1 - k) + rng.nextGaussian().toFloat() * k }

    /** [start]: first latent of the window. [fadeFrom] and [keepFrom]: its frames before fadeFrom are
     *  dropped, frames up to keepFrom are blended over the previous window's, the rest are new. */
    data class Window(val start: Int, val fadeFrom: Int, val keepFrom: Int)

    /**
     * Decoder windows of [win] latents over [total], sharing [overlap] latents. The decoder is
     * causal: latent 0 of a window makes 1 frame and every other one makes 8, so window frame
     * 8·k − 7 .. 8·k belongs to its latent k, and the video frame is 8·start higher.
     */
    fun decodeWindows(total: Int, win: Int, overlap: Int = 2): List<Window> {
        if (win >= total) return listOf(Window(0, 0, 0))
        require(overlap in 1 until win)
        val out = arrayListOf(Window(0, 0, 0))
        var end = win
        while (end < total) {
            val start = minOf(end - overlap, total - win)
            val shared = end - start                       // latents already decoded
            val keep = TIME_SCALE * (shared - 1) + 1       // first new frame of this window
            // The first frame of a window comes from a latent without its past: never use it.
            out += Window(start, 1.coerceAtMost(keep), keep)
            end = start + win
        }
        return out
    }

    /** ARGB pixels moving from [old] to [new]: [k] = 0 is all old, 1 all new. Writes into [new]. */
    fun fade(old: IntArray, new: IntArray, k: Float) {
        require(old.size == new.size)
        fun ch(o: Int, n: Int, shift: Int) = (((o shr shift) and 0xFF) * (1 - k) + ((n shr shift) and 0xFF) * k + 0.5f).toInt().coerceIn(0, 255) shl shift
        for (i in new.indices) new[i] = (0xFF shl 24) or ch(old[i], new[i], 16) or ch(old[i], new[i], 8) or ch(old[i], new[i], 0)
    }

    /** Video frame that frame [f] of a window starting at latent [start] is. */
    fun videoFrame(start: Int, f: Int) = start * TIME_SCALE + f
}
