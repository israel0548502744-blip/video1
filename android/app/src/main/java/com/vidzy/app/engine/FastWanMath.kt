package com.vidzy.app.engine

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * The math around FastWan 2.2 TI2V 5B (FastVideo's 3-step DMD distillation of Wan 2.2 TI2V 5B, as
 * converted for the Snapdragon 8 Elite NPU by Latent Divergence). Pure Kotlin, no Android, so all
 * of it is unit-tested on the JVM.
 *
 * Fixed shape of the converted model: 480×480, 49 frames at 24 fps. Wan 2.2's VAE (and taew2_2)
 * gives 48 latent channels at 1/16 of the size and 1/4 of the frames: 13 latent frames of 30×30.
 * The DiT patches 1×2×2, so there are 13·15·15 = 2925 tokens, 225 of them in the first frame.
 */
object FastWanMath {
    const val WIDTH = 480
    const val HEIGHT = 480
    const val FRAMES = 49
    const val FPS = 24
    const val LAT_C = 48
    const val LAT_T = 13
    const val LAT_H = 30
    const val LAT_W = 30
    const val PATCH_H = 2
    const val PATCH_W = 2
    const val GRID_H = LAT_H / PATCH_H
    const val GRID_W = LAT_W / PATCH_W
    const val FRAME_TOKENS = GRID_H * GRID_W
    const val TOKENS = LAT_T * FRAME_TOKENS
    const val PATCH_DIM = LAT_C * PATCH_H * PATCH_W
    const val LATENT_SIZE = LAT_C * LAT_T * LAT_H * LAT_W
    const val HEAD_DIM = 128

    /** DMD timesteps of the distilled model (model card and dit/shape.json): no guidance, 3 calls. */
    val DMD_STEPS = intArrayOf(1000, 757, 522)

    /** text/umt5_te.json of the converted pack (read from the repo on 2026-12-18). */
    const val TEXT_HIDDEN = 4096
    const val TEXT_VOCAB = 256384
    const val TEXT_MAX = 512
    const val TEXT_CHUNKS = 4
    const val T5_BUCKETS = 32
    const val T5_MAX_DISTANCE = 128

    // ---- latents: NCTHW, index ((c·T + t)·H + y)·W + x ----------------------------------------

    fun idx(c: Int, t: Int, y: Int, x: Int) = ((c * LAT_T + t) * LAT_H + y) * LAT_W + x

    /** Seeded Gaussian noise for the whole latent. */
    fun noise(rng: java.util.Random, n: Int = LATENT_SIZE) = FloatArray(n) { rng.nextGaussian().toFloat() }

    /** Writes the image latent [cond] (48·30·30, one frame) into frame 0 of [lat]: Wan 2.2 TI2V's I2V mask. */
    fun putFirstFrame(lat: FloatArray, cond: FloatArray) {
        require(cond.size == LAT_C * LAT_H * LAT_W) { "image latent has ${cond.size} values" }
        val plane = LAT_H * LAT_W
        for (c in 0 until LAT_C) System.arraycopy(cond, c * plane, lat, idx(c, 0, 0, 0), plane)
    }

    /** sigma of a DMD timestep on the shift-5 flow schedule (timestep = sigma · 1000). */
    fun sigma(t: Int) = t / 1000f

    /** Flow matching: the model predicts v = noise − x0, so x0 = x_t − sigma · v. */
    fun x0FromFlow(xt: FloatArray, v: FloatArray, sigma: Float) = FloatArray(xt.size) { xt[it] - sigma * v[it] }

    /** DMD's re-noising to the next timestep: (1 − sigma) · x0 + sigma · fresh noise. */
    fun renoise(x0: FloatArray, noise: FloatArray, sigma: Float) = FloatArray(x0.size) { (1 - sigma) * x0[it] + sigma * noise[it] }

    // ---- patches: token n = (t·15 + gy)·15 + gx, feature ((ph·2 + pw)·48 + c) -----------------

    /** [1, 2925, 192] patch tokens -> NCTHW latent (Wan's unpatchify, temporal patch 1). */
    fun unpatchify(p: FloatArray): FloatArray {
        require(p.size == TOKENS * PATCH_DIM) { "patches: ${p.size} values" }
        val out = FloatArray(LATENT_SIZE)
        for (t in 0 until LAT_T) for (gy in 0 until GRID_H) for (gx in 0 until GRID_W) {
            val n = (t * GRID_H + gy) * GRID_W + gx
            for (ph in 0 until PATCH_H) for (pw in 0 until PATCH_W) for (c in 0 until LAT_C)
                out[idx(c, t, gy * PATCH_H + ph, gx * PATCH_W + pw)] = p[n * PATCH_DIM + (ph * PATCH_W + pw) * LAT_C + c]
        }
        return out
    }

    fun patchify(lat: FloatArray): FloatArray {
        require(lat.size == LATENT_SIZE)
        val out = FloatArray(TOKENS * PATCH_DIM)
        for (t in 0 until LAT_T) for (gy in 0 until GRID_H) for (gx in 0 until GRID_W) {
            val n = (t * GRID_H + gy) * GRID_W + gx
            for (ph in 0 until PATCH_H) for (pw in 0 until PATCH_W) for (c in 0 until LAT_C)
                out[n * PATCH_DIM + (ph * PATCH_W + pw) * LAT_C + c] = lat[idx(c, t, gy * PATCH_H + ph, gx * PATCH_W + pw)]
        }
        return out
    }

    /** NCTHW <-> NTCHW for one batch ([c] channels, [t] frames, [hw] pixels per frame). */
    fun ncthwToNtchw(a: FloatArray, c: Int, t: Int, hw: Int): FloatArray {
        require(a.size == c * t * hw)
        val out = FloatArray(a.size)
        for (ci in 0 until c) for (ti in 0 until t) System.arraycopy(a, (ci * t + ti) * hw, out, (ti * c + ci) * hw, hw)
        return out
    }

    fun ntchwToNcthw(a: FloatArray, c: Int, t: Int, hw: Int): FloatArray {
        require(a.size == c * t * hw)
        val out = FloatArray(a.size)
        for (ti in 0 until t) for (ci in 0 until c) System.arraycopy(a, (ti * c + ci) * hw, out, (ci * t + ti) * hw, hw)
        return out
    }

    // ---- conditioning --------------------------------------------------------------------------

    /**
     * Per-token timestep of Wan 2.2 TI2V for image-to-video: 0 for the first frame's tokens (the
     * picture is clean), [t] for the rest. [count] is what the graph asks for: 1 (one value),
     * 13 (one per latent frame) or 2925 (one per token).
     */
    fun timesteps(t: Int, count: Int): FloatArray = when (count) {
        1 -> floatArrayOf(t.toFloat())
        LAT_T -> FloatArray(LAT_T) { if (it == 0) 0f else t.toFloat() }
        TOKENS -> FloatArray(TOKENS) { if (it < FRAME_TOKENS) 0f else t.toFloat() }
        else -> throw IllegalArgumentException("timestep input with $count values")
    }

    /**
     * The sinusoid input for [count] values. The pack's p0 takes `tsin` [2, 256]: one row for the
     * image frame (t = 0, the same rule as [timesteps]) and one for the frames being made (t).
     */
    fun sinusoidRows(t: Float, count: Int, dim: Int = 256): FloatArray = when (count) {
        dim -> sinusoid(t, dim)
        2 * dim -> sinusoid(0f, dim) + sinusoid(t, dim)
        else -> throw IllegalArgumentException("timestep sinusoid input with $count values")
    }

    /**
     * Windows of [window] latent frames that cover all [total] (the pack's tae_dec takes 9 of 13 at
     * a time). Each pair is (first latent frame, first output frame of that window to keep): taehv
     * makes 1 + 4·(n−1) frames for n latent frames, so latent j of a window is output 4j−3..4j.
     */
    fun decodeWindows(total: Int, window: Int): List<Pair<Int, Int>> {
        if (window >= total) return listOf(0 to 0)
        val out = ArrayList<Pair<Int, Int>>()
        var covered = 0
        while (covered < total) {
            val s = minOf(covered, total - window)
            out += s to (if (covered == 0) 0 else 4 * (covered - s) - 3)
            covered = s + window
        }
        return out
    }

    /** Wan's sinusoidal timestep embedding: [cos | sin], frequencies 10000^(−i/half). */
    fun sinusoid(t: Float, dim: Int = 256): FloatArray {
        val half = dim / 2
        val out = FloatArray(dim)
        for (i in 0 until half) {
            val a = t * 10000.0.pow(-i.toDouble() / half)
            out[i] = cos(a).toFloat(); out[half + i] = sin(a).toFloat()
        }
        return out
    }

    /**
     * Wan's 3-D rotary embedding for the fixed token grid, as diffusers' WanRotaryPosEmbed builds it:
     * per head dim 128 = 44 (time) + 42 (height) + 42 (width), each pair of values sharing one
     * frequency (repeat-interleaved), theta 10000. Returns (cos, sin), each [2925 · 128].
     * With [half] the values are not repeated: [2925 · 64], the complex form of the original Wan.
     */
    fun rope(half: Boolean = false, theta: Double = 10000.0): Pair<FloatArray, FloatArray> {
        val hDim = 2 * (HEAD_DIM / 6)
        val wDim = hDim
        val tDim = HEAD_DIM - hDim - wDim
        val dims = intArrayOf(tDim, hDim, wDim)
        val per = if (half) HEAD_DIM / 2 else HEAD_DIM
        val cosA = FloatArray(TOKENS * per); val sinA = FloatArray(TOKENS * per)
        for (t in 0 until LAT_T) for (gy in 0 until GRID_H) for (gx in 0 until GRID_W) {
            val n = (t * GRID_H + gy) * GRID_W + gx
            val pos = intArrayOf(t, gy, gx)
            var o = n * per
            for (axis in 0 until 3) {
                val d = dims[axis]
                for (k in 0 until d / 2) {
                    val f = 1.0 / theta.pow(2.0 * k / d)
                    val a = pos[axis] * f
                    val c = cos(a).toFloat(); val s = sin(a).toFloat()
                    if (half) { cosA[o] = c; sinA[o] = s; o++ }
                    else { cosA[o] = c; cosA[o + 1] = c; sinA[o] = s; sinA[o + 1] = s; o += 2 }
                }
            }
        }
        return cosA to sinA
    }

    /**
     * T5's bidirectional relative-position buckets ([i][j] for query i, key j), as UMT5 uses them:
     * 32 buckets, max distance 128. Row-major [len · len].
     */
    fun t5Buckets(len: Int, buckets: Int = T5_BUCKETS, maxDistance: Int = T5_MAX_DISTANCE): IntArray {
        val half = buckets / 2
        val exact = half / 2
        val out = IntArray(len * len)
        for (i in 0 until len) for (j in 0 until len) {
            val rel = j - i
            var b = if (rel > 0) half else 0
            val n = abs(rel)
            b += if (n < exact) n
                 else minOf(half - 1, exact + (ln(n.toDouble() / exact) / ln(maxDistance.toDouble() / exact) * (half - exact)).toInt())
            out[i * len + j] = b
        }
        return out
    }

    /** Clean pixel value range a tiny-autoencoder graph works in: taehv uses [0, 1]. */
    enum class Range { ZERO_ONE, MINUS_ONE_ONE }

    fun toRange(v01: Float, r: Range) = if (r == Range.ZERO_ONE) v01 else v01 * 2f - 1f
    fun fromRange(v: Float, r: Range) = (if (r == Range.ZERO_ONE) v else (v + 1f) * 0.5f).coerceIn(0f, 1f)
}
