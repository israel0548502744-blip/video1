package com.vidzy.app.post

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * One picture as packed ARGB ints. Everything in the editing pipeline works on this and not on
 * android.graphics.Bitmap, so the whole pipeline runs (and is tested) on a plain JVM.
 */
class Frame(val w: Int, val h: Int, val px: IntArray = IntArray(w * h)) {
    init { require(w > 0 && h > 0 && px.size == w * h) { "bad frame ${w}x$h (${px.size})" } }
}

/** Splits rows between the CPU cores. */
internal inline fun rows(n: Int, crossinline body: (Int) -> Unit) {
    if (n < 32) for (i in 0 until n) body(i) else IntStream.range(0, n).parallel().forEach { body(it) }
}

internal fun clamp255(v: Float) = if (v <= 0f) 0 else if (v >= 255f) 255 else (v + 0.5f).toInt()
internal fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

/** Resizing with a proper filter: sharp when enlarging, no shimmer when shrinking. */
object Resize {
    enum class Filter(val support: Double) { LINEAR(1.0), CUBIC(2.0) }

    private fun kernel(f: Filter, x0: Double): Double {
        val x = abs(x0)
        return when (f) {
            Filter.LINEAR -> if (x < 1) 1 - x else 0.0
            // Catmull-Rom: noticeably sharper than bilinear at 2x and up.
            Filter.CUBIC -> if (x < 1) (1.5 * x - 2.5) * x * x + 1 else if (x < 2) ((-0.5 * x + 2.5) * x - 4) * x + 2 else 0.0
        }
    }

    private class Weights(val first: IntArray, val n: Int, val w: FloatArray)

    /** For each output position: which input positions it reads and how much of each. */
    private fun weights(from: Double, len: Double, inSize: Int, out: Int, f: Filter): Weights {
        val scale = len / out
        val s = maxOf(1.0, scale)          // shrinking: widen the filter so every input pixel counts
        val sup = f.support * s
        val n = ceil(sup * 2).toInt() + 1
        val first = IntArray(out); val w = FloatArray(out * n)
        for (o in 0 until out) {
            val c = from + (o + 0.5) * scale
            val lo = floor(c - sup).toInt()
            first[o] = lo
            var sum = 0.0
            val t = DoubleArray(n) { k -> kernel(f, (lo + k + 0.5 - c) / s).also { sum += it } }
            for (k in 0 until n) w[o * n + k] = (t[k] / sum).toFloat()
        }
        return Weights(first, n, w)
    }

    fun resize(src: Frame, outW: Int, outH: Int, filter: Filter = Filter.CUBIC): Frame =
        if (src.w == outW && src.h == outH) src
        else crop(src, 0.0, 0.0, src.w.toDouble(), src.h.toDouble(), outW, outH, filter)

    /** The part of [src] at ([x], [y]) sized [cw]×[ch], resized to [outW]×[outH]. */
    fun crop(src: Frame, x: Double, y: Double, cw: Double, ch: Double, outW: Int, outH: Int, filter: Filter = Filter.CUBIC): Frame {
        val wx = weights(x, cw, src.w, outW, filter)
        val wy = weights(y, ch, src.h, outH, filter)
        val y0 = wy.first.min().coerceIn(0, src.h - 1)
        val y1 = (wy.first.max() + wy.n - 1).coerceIn(0, src.h - 1)
        val tmp = FloatArray((y1 - y0 + 1) * outW * 3)
        rows(y1 - y0 + 1) { r ->
            val row = (y0 + r) * src.w
            var o = r * outW * 3
            for (i in 0 until outW) {
                var cr = 0f; var cg = 0f; var cb = 0f
                val f0 = wx.first[i]
                for (k in 0 until wx.n) {
                    val w = wx.w[i * wx.n + k]
                    if (w == 0f) continue
                    val sx = f0 + k
                    val p = src.px[row + if (sx < 0) 0 else if (sx >= src.w) src.w - 1 else sx]
                    cr += w * (p shr 16 and 255); cg += w * (p shr 8 and 255); cb += w * (p and 255)
                }
                tmp[o] = cr; tmp[o + 1] = cg; tmp[o + 2] = cb; o += 3
            }
        }
        val out = Frame(outW, outH)
        rows(outH) { j ->
            val acc = FloatArray(outW * 3)
            for (k in 0 until wy.n) {
                val w = wy.w[j * wy.n + k]
                if (w == 0f) continue
                var t = ((wy.first[j] + k).coerceIn(0, src.h - 1) - y0) * outW * 3
                for (i in acc.indices) acc[i] += w * tmp[t++]
            }
            var a = 0
            for (i in 0 until outW) {
                out.px[j * outW + i] = rgb(clamp255(acc[a]), clamp255(acc[a + 1]), clamp255(acc[a + 2])); a += 3
            }
        }
        return out
    }

    /** Fills [outW]×[outH] without stretching: cuts what sticks out, evenly from both sides. */
    fun cover(src: Frame, outW: Int, outH: Int, filter: Filter = Filter.CUBIC): Frame {
        if (src.w == outW && src.h == outH) return src
        val k = minOf(src.w.toDouble() / outW, src.h.toDouble() / outH)
        val cw = outW * k; val ch = outH * k
        return crop(src, (src.w - cw) / 2, (src.h - ch) / 2, cw, ch, outW, outH, filter)
    }
}

/** Pixel arithmetic between frames. */
object Px {
    /** [a] with a [t] share of [b] (0 = only a, 1 = only b). */
    fun mix(a: Frame, b: Frame, t: Float): Frame {
        require(a.w == b.w && a.h == b.h) { "sizes differ" }
        if (t <= 0f) return a
        if (t >= 1f) return b
        val k = (t * 256 + 0.5f).toInt(); val m = 256 - k
        val out = Frame(a.w, a.h)
        rows(a.h) { y ->
            for (i in y * a.w until (y + 1) * a.w) {
                val p = a.px[i]; val q = b.px[i]
                out.px[i] = rgb(((p shr 16 and 255) * m + (q shr 16 and 255) * k + 128) shr 8,
                    ((p shr 8 and 255) * m + (q shr 8 and 255) * k + 128) shr 8, ((p and 255) * m + (q and 255) * k + 128) shr 8)
            }
        }
        return out
    }

    /** Average difference per channel, 0..1, on a sparse grid. */
    fun difference(a: Frame, b: Frame): Float {
        require(a.w == b.w && a.h == b.h) { "sizes differ" }
        val step = maxOf(1, minOf(a.w, a.h) / 64)
        var sum = 0L; var n = 0
        for (y in 0 until a.h step step) for (x in 0 until a.w step step) {
            val p = a.px[y * a.w + x]; val q = b.px[y * a.w + x]
            sum += abs((p shr 16 and 255) - (q shr 16 and 255)) + abs((p shr 8 and 255) - (q shr 8 and 255)) + abs((p and 255) - (q and 255))
            n += 3
        }
        return sum / (n * 255f)
    }

    /** Draws [over] (with its alpha) on top of [base], in place. Same size. */
    fun overlay(base: Frame, over: Frame) {
        require(base.w == over.w && base.h == over.h) { "sizes differ" }
        rows(base.h) { y ->
            for (i in y * base.w until (y + 1) * base.w) {
                val q = over.px[i]
                val a = q ushr 24
                if (a == 0) continue
                if (a == 255) { base.px[i] = q; continue }
                val p = base.px[i]; val m = 255 - a
                base.px[i] = rgb(((p shr 16 and 255) * m + (q shr 16 and 255) * a + 127) / 255,
                    ((p shr 8 and 255) * m + (q shr 8 and 255) * a + 127) / 255, ((p and 255) * m + (q and 255) * a + 127) / 255)
            }
        }
    }

    /** RGB planes in 0..1, as the models take them. */
    fun toChw(f: Frame): FloatArray {
        val n = f.px.size
        val out = FloatArray(3 * n)
        rows(f.h) { y ->
            for (i in y * f.w until (y + 1) * f.w) {
                val p = f.px[i]
                out[i] = (p shr 16 and 255) / 255f; out[n + i] = (p shr 8 and 255) / 255f; out[2 * n + i] = (p and 255) / 255f
            }
        }
        return out
    }

    fun fromChw(v: FloatArray, w: Int, h: Int): Frame {
        val n = w * h
        require(v.size >= 3 * n) { "model output too small: ${v.size} for ${w}x$h" }
        val out = Frame(w, h)
        rows(h) { y ->
            for (i in y * w until (y + 1) * w) out.px[i] = rgb(clamp255(v[i] * 255f), clamp255(v[n + i] * 255f), clamp255(v[2 * n + i] * 255f))
        }
        return out
    }

    fun transpose(f: Frame): Frame {
        val out = Frame(f.h, f.w)
        rows(f.h) { y -> for (x in 0 until f.w) out.px[x * f.h + y] = f.px[y * f.w + x] }
        return out
    }

    /** [f] in the top-left corner of a [w]×[h] canvas; the last row and column are repeated outward. */
    fun pad(f: Frame, w: Int, h: Int): Frame {
        if (f.w == w && f.h == h) return f
        require(f.w <= w && f.h <= h) { "${f.w}x${f.h} does not fit in ${w}x$h" }
        val out = Frame(w, h)
        rows(h) { y ->
            val s = minOf(y, f.h - 1) * f.w
            System.arraycopy(f.px, s, out.px, y * w, f.w)
            java.util.Arrays.fill(out.px, y * w + f.w, (y + 1) * w, f.px[s + f.w - 1])
        }
        return out
    }

    fun cut(f: Frame, x: Int, y: Int, w: Int, h: Int): Frame {
        if (x == 0 && y == 0 && w == f.w && h == f.h) return f
        val out = Frame(w, h)
        for (j in 0 until h) System.arraycopy(f.px, (y + j) * f.w + x, out.px, j * w, w)
        return out
    }
}

/** The two shapes a video can be saved in. */
object Layout {
    /** What TikTok, Reels and Shorts all take. */
    const val TALL_W = 1080
    const val TALL_H = 1920
    private const val BG_W = 90
    private const val BG_H = 160
    /** The blurred background is darkened a little, so the video itself stands out. */
    private const val BG_LIGHT = 0.6f

    data class Rect(val x: Int, val y: Int, val w: Int, val h: Int)

    /** Where a [w]×[h] video sits, whole and centred, inside [outW]×[outH] (even numbers). */
    fun fit(w: Int, h: Int, outW: Int = TALL_W, outH: Int = TALL_H): Rect {
        val k = minOf(outW.toDouble() / w, outH.toDouble() / h)
        val fw = even(Math.round(w * k).toInt(), outW); val fh = even(Math.round(h * k).toInt(), outH)
        return Rect((outW - fw) / 2, (outH - fh) / 2, fw, fh)
    }

    /** Video encoders take even sizes only. */
    fun even(v: Int, max: Int = Int.MAX_VALUE) = (v - v % 2).coerceIn(2, max)

    /** The whole video in the middle of a tall frame, over a blurred, enlarged copy of itself. */
    fun tallBlur(f: Frame, outW: Int = TALL_W, outH: Int = TALL_H): Frame {
        val r = fit(f.w, f.h, outW, outH)
        val fg = Resize.resize(f, r.w, r.h)
        if (r.w == outW && r.h == outH) return if (fg === f) Frame(f.w, f.h, f.px.copyOf()) else fg
        val out = Resize.resize(blur(Resize.cover(f, BG_W, BG_H, Resize.Filter.LINEAR), 5, BG_LIGHT), outW, outH, Resize.Filter.LINEAR)
        for (y in 0 until r.h) System.arraycopy(fg.px, y * r.w, out.px, (r.y + y) * outW + r.x, r.w)
        return out
    }

    /** Fills the tall frame; the sides of a wide video are cut. */
    fun tallFill(f: Frame, outW: Int = TALL_W, outH: Int = TALL_H): Frame = Resize.cover(f, outW, outH)

    /** Three box blurs (close to a Gaussian), then multiplied by [light]. */
    fun blur(f: Frame, radius: Int, light: Float = 1f): Frame {
        var a = FloatArray(f.px.size * 3); var b = FloatArray(a.size)
        for (i in f.px.indices) { val p = f.px[i]; a[3 * i] = (p shr 16 and 255).toFloat(); a[3 * i + 1] = (p shr 8 and 255).toFloat(); a[3 * i + 2] = (p and 255).toFloat() }
        fun pass(n: Int, lines: Int, step: Int, lineStep: Int) {
            for (l in 0 until lines) for (c in 0..2) {
                val base = l * lineStep * 3 + c
                fun at(i: Int) = a[base + i.coerceIn(0, n - 1) * step * 3]
                var sum = 0f
                for (i in -radius..radius) sum += at(i)
                for (i in 0 until n) { b[base + i * step * 3] = sum / (2 * radius + 1); sum += at(i + radius + 1) - at(i - radius) }
            }
            val t = a; a = b; b = t
        }
        repeat(3) { pass(f.w, f.h, 1, f.w); pass(f.h, f.w, f.w, 1) }
        return Frame(f.w, f.h, IntArray(f.px.size) { rgb(clamp255(a[3 * it] * light), clamp255(a[3 * it + 1] * light), clamp255(a[3 * it + 2] * light)) })
    }
}
