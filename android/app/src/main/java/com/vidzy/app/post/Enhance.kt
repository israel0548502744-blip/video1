package com.vidzy.app.post

import kotlin.math.ceil

/**
 * A compiled image model with one fixed input size. Pixels are RGB planes (CHW) in 0..1, both ways.
 * The NPU version is [NpuImageNet]; tests use plain functions.
 */
interface ImageNet {
    val inW: Int
    val inH: Int
    /** Output side / input side (2 or 4). */
    val scale: Int
    fun run(rgb: FloatArray): FloatArray
}

/** A compiled frame-interpolation model: two pictures in, the one between them out. CHW, 0..1. */
interface PairNet {
    val w: Int
    val h: Int
    /** True when the model takes the moment (0..1) as an input; false when it only makes the middle. */
    val timed: Boolean
    fun run(a: FloatArray, b: FloatArray, t: Float): FloatArray
}

interface FrameUpscaler { val factor: Int; fun upscale(f: Frame): Frame }
interface FrameInterpolator { fun fits(w: Int, h: Int): Boolean; fun between(a: Frame, b: Frame, t: Float): Frame }

/**
 * Runs a fixed-size enlarging model over a frame of any size: overlapping tiles, joined with a soft
 * ramp so no seam shows. The outer quarter of each overlap is thrown away, because a model sees no
 * neighbours at a tile's edge and draws it worst.
 */
class TiledUpscaler(private val net: ImageNet, private val overlap: Int = 16) : FrameUpscaler {
    override val factor get() = net.scale

    companion object {
        /** Where tiles of [tile] start along [size], each overlapping the last by at least [overlap]. */
        fun starts(size: Int, tile: Int, overlap: Int): IntArray {
            require(tile > overlap) { "tile $tile <= overlap $overlap" }
            if (size <= tile) return intArrayOf(0)
            val stride = tile - overlap
            val n = ceil((size - tile) / stride.toDouble()).toInt() + 1
            return IntArray(n) { if (it == n - 1) size - tile else it * stride }
        }

        /** Share of the new tile at each output position of an overlap [n] long. */
        internal fun ramp(n: Int) = FloatArray(n) { (((it + 0.5f) / n - 0.25f) * 2).coerceIn(0f, 1f) }
    }

    fun tiles(w: Int, h: Int) = starts(w, net.inW, overlap).size * starts(h, net.inH, overlap).size

    override fun upscale(f: Frame): Frame {
        val s = net.scale; val tw = net.inW; val th = net.inH
        val xs = starts(f.w, tw, overlap); val ys = starts(f.h, th, overlap)
        val padded = Px.pad(f, maxOf(f.w, tw), maxOf(f.h, th))
        val out = Frame(f.w * s, f.h * s)
        for ((r, y) in ys.withIndex()) {
            // One row of tiles is joined left to right first, then faded into the rows above it.
            val strip = Frame(padded.w * s, th * s)
            for ((c, x) in xs.withIndex()) {
                val t = Px.fromChw(net.run(Px.toChw(Px.cut(padded, x, y, tw, th))), tw * s, th * s)
                val over = if (c == 0) FloatArray(0) else ramp((xs[c - 1] + tw - x) * s)
                rows(t.h) { j -> blendRow(t.px, j * t.w, strip.px, j * strip.w + x * s, t.w, over) }
            }
            val fade = if (r == 0) FloatArray(0) else ramp((ys[r - 1] + th - y) * s)
            rows(minOf(strip.h, out.h - y * s)) { j ->
                val k = if (j < fade.size) fade[j] else 1f
                for (i in 0 until out.w) {
                    val o = (y * s + j) * out.w + i
                    out.px[o] = lerp(out.px[o], strip.px[j * strip.w + i], k)
                }
            }
        }
        return out
    }

    private fun blendRow(src: IntArray, s0: Int, dst: IntArray, d0: Int, n: Int, over: FloatArray) {
        for (i in 0 until n) dst[d0 + i] = if (i < over.size) lerp(dst[d0 + i], src[s0 + i], over[i]) else src[s0 + i]
    }

    private fun lerp(p: Int, q: Int, t: Float): Int = if (t >= 1f) q else if (t <= 0f) p else rgb(
        ((p shr 16 and 255) * (1 - t) + (q shr 16 and 255) * t + 0.5f).toInt(),
        ((p shr 8 and 255) * (1 - t) + (q shr 8 and 255) * t + 0.5f).toInt(),
        ((p and 255) * (1 - t) + (q and 255) * t + 0.5f).toInt())
}

/**
 * The strength slider: the model's picture mixed with a plain enlargement. Less of the model means
 * less flicker between frames and a less "plastic" look, at the price of some sharpness.
 */
class BlendedUpscaler(private val inner: FrameUpscaler, private val strength: Float) : FrameUpscaler {
    override val factor get() = inner.factor
    override fun upscale(f: Frame): Frame {
        val plain = if (strength >= 1f) null else Resize.resize(f, f.w * factor, f.h * factor)
        if (strength <= 0f) return plain!!
        val sharp = inner.upscale(f)
        return if (plain == null) sharp else Px.mix(plain, sharp, strength)
    }
}

object Upscale {
    /** The phone's H.264 encoder takes up to about 4K; past that the enlargement is not offered. */
    fun allowed(w: Int, h: Int, factor: Int) = maxOf(w, h) * factor <= 3840 && minOf(w, h) * factor <= 2160
}

/**
 * Runs fixed-size interpolation models on frames of other sizes: the smallest model that fits, the
 * frame padded at the right and bottom (a tall video is turned on its side for a wide model).
 */
class PaddedInterpolator(private val nets: List<PairNet>) : FrameInterpolator {
    private fun pick(w: Int, h: Int): Pair<PairNet, Boolean>? = nets
        .flatMap { listOf(it to false, it to true) }
        .filter { (n, turn) -> if (turn) h <= n.w && w <= n.h else w <= n.w && h <= n.h }
        .minByOrNull { (n, turn) -> n.w.toLong() * n.h * 2 + if (turn) 1 else 0 }

    override fun fits(w: Int, h: Int) = pick(w, h) != null

    override fun between(a: Frame, b: Frame, t: Float): Frame {
        val (net, turn) = pick(a.w, a.h) ?: throw IllegalStateException("הסרטון גדול מדי להחלקת התנועה (${a.w}×${a.h})")
        val x = if (turn) Px.transpose(a) else a
        val y = if (turn) Px.transpose(b) else b
        val pa = Px.pad(x, net.w, net.h); val pb = Px.pad(y, net.w, net.h)
        val mid = if (net.timed) one(net, pa, pb, t) else halves(net, pa, pb, t, 0)
        val cut = Px.cut(mid, 0, 0, x.w, x.h)
        return if (turn) Px.transpose(cut) else cut
    }

    private fun one(net: PairNet, a: Frame, b: Frame, t: Float) =
        Px.fromChw(net.run(Px.toChw(a), Px.toChw(b), t), net.w, net.h)

    /** A model that only makes the middle picture reaches quarters by halving again. */
    private fun halves(net: PairNet, a: Frame, b: Frame, t: Float, depth: Int): Frame {
        if (t < 0.125f) return a
        if (t > 0.875f) return b
        val m = one(net, a, b, 0.5f)
        if (depth == 1 || t in 0.375f..0.625f) return m
        return if (t < 0.5f) halves(net, a, m, t * 2, depth + 1) else halves(net, m, b, t * 2 - 1, depth + 1)
    }
}

object SceneCut {
    /** Two pictures this different are a cut, not a motion: mixing them would only make a ghost. */
    const val LIMIT = 0.22f
    fun between(a: Frame, b: Frame) = Px.difference(a, b) > LIMIT
}
