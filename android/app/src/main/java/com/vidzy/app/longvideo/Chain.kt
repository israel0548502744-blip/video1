package com.vidzy.app.longvideo

import com.vidzy.app.post.ColorStats
import com.vidzy.app.post.Frame
import com.vidzy.app.post.clamp255
import com.vidzy.app.post.rgb
import com.vidzy.app.post.rows
import kotlin.math.abs

/** Moves every colour channel by its own gain and shift. */
class ColorMap(private val gain: FloatArray, private val shift: FloatArray) {
    fun value(c: Int, v: Float) = v * gain[c] + shift[c]

    fun apply(f: Frame): Frame {
        val lut = Array(3) { c -> IntArray(256) { v -> clamp255(value(c, v.toFloat())) } }
        val out = Frame(f.w, f.h)
        rows(f.h) { y ->
            for (i in y * f.w until (y + 1) * f.w) {
                val p = f.px[i]
                out.px[i] = rgb(lut[0][p shr 16 and 255], lut[1][p shr 8 and 255], lut[2][p and 255])
            }
        }
        return out
    }

    companion object {
        /**
         * Gives a picture that looks like [from] the colours of [to]. Limited, so a picture that is
         * really different (a light went on) is not forced back.
         */
        fun between(from: ColorStats, to: ColorStats): ColorMap {
            val gain = FloatArray(3) { c -> if (from.dev[c] < 1f) 1f else (to.dev[c] / from.dev[c]).coerceIn(0.75f, 1.33f) }
            val shift = FloatArray(3) { c -> from.mean[c] + (to.mean[c] - from.mean[c]).coerceIn(-40f, 40f) - from.mean[c] * gain[c] }
            return ColorMap(gain, shift)
        }

        fun mix(a: ColorMap, b: ColorMap, t: Float) =
            ColorMap(FloatArray(3) { a.gain[it] + (b.gain[it] - a.gain[it]) * t }, FloatArray(3) { a.shift[it] + (b.shift[it] - a.shift[it]) * t })
    }
}

/**
 * Keeps a chain of parts from drifting. Every time the model starts from a picture it made, the
 * colours move a little and the picture gets a little softer, and over 10 parts that adds up.
 *  - The new part's colours are matched to the last picture shown, so the join does not jump.
 *  - Over the part they lean a little back toward the video's first picture ([PULL]).
 *  - The picture handed to the model is sharpened back toward the first one ([sharpenBy]).
 */
object Chain {
    /** Share of the way back to the first picture's colours in each part. */
    const val PULL = 0.25f
    /** At most this much of a step back in one part (0..255), so the correction itself is not seen. */
    private const val MAX_PULL = 10f
    private const val MAX_SHARPEN = 0.6f

    fun target(last: ColorStats, first: ColorStats) = ColorStats(
        FloatArray(3) { last.mean[it] + ((first.mean[it] - last.mean[it]) * PULL).coerceIn(-MAX_PULL, MAX_PULL) },
        FloatArray(3) { last.dev[it] + ((first.dev[it] - last.dev[it]) * PULL).coerceIn(-MAX_PULL, MAX_PULL) })

    private fun luma(p: Int) = (p shr 16 and 255) * 0.299f + (p shr 8 and 255) * 0.587f + (p and 255) * 0.114f

    /** How much fine detail a picture has: the average difference between a pixel and those around it. */
    fun detail(f: Frame): Float {
        if (f.w < 3 || f.h < 3) return 0f
        var sum = 0.0
        for (y in 1 until f.h - 1) for (x in 1 until f.w - 1) {
            val i = y * f.w + x
            sum += abs(4 * luma(f.px[i]) - luma(f.px[i - 1]) - luma(f.px[i + 1]) - luma(f.px[i - f.w]) - luma(f.px[i + f.w]))
        }
        return (sum / ((f.w - 2) * (f.h - 2))).toFloat()
    }

    /** How strongly to sharpen a picture with [now] detail, when the video started with [first]. */
    fun sharpenBy(now: Float, first: Float) = if (now <= 0.01f || first <= now * 1.05f) 0f else ((first / now - 1f) * 0.5f).coerceAtMost(MAX_SHARPEN)

    fun sharpen(f: Frame, by: Float): Frame {
        if (by <= 0f) return f
        val out = Frame(f.w, f.h)
        rows(f.h) { y ->
            for (x in 0 until f.w) {
                val i = y * f.w + x
                val l = if (x > 0) f.px[i - 1] else f.px[i]; val r = if (x < f.w - 1) f.px[i + 1] else f.px[i]
                val u = if (y > 0) f.px[i - f.w] else f.px[i]; val d = if (y < f.h - 1) f.px[i + f.w] else f.px[i]
                fun ch(s: Int): Int {
                    val c = (f.px[i] shr s and 255).toFloat()
                    val around = ((l shr s and 255) + (r shr s and 255) + (u shr s and 255) + (d shr s and 255)) / 4f
                    return clamp255(c + by * (c - around))
                }
                out.px[i] = rgb(ch(16), ch(8), ch(0))
            }
        }
        return out
    }

    /** The picture the next part starts from, made from the [last] one shown. */
    fun start(last: Frame, first: Frame): Frame {
        val now = ColorStats.of(listOf(last))
        val f = ColorMap.between(now, target(now, ColorStats.of(listOf(first)))).apply(last)
        return sharpen(f, sharpenBy(detail(last), detail(first)))
    }
}

/**
 * The colours of one part. [joint]: the new part's own version of the moment where the last part
 * ended; [last]: how that moment looked in the video; [first]: the video's first picture.
 */
class PartColors(joint: Frame, last: Frame, first: Frame) {
    private val from = ColorStats.of(listOf(joint))
    private val end = ColorStats.of(listOf(last))
    /** Continues exactly where the last part ended. */
    private val a = ColorMap.between(from, end)
    /** Where the part should get to. */
    private val b = ColorMap.between(from, Chain.target(end, ColorStats.of(listOf(first))))

    /** For the [k]th of [n] new pictures (1..n): from the first map to the second, gently. */
    fun at(k: Int, n: Int): ColorMap {
        val x = (k / n.toFloat()).coerceIn(0f, 1f)
        return ColorMap.mix(a, b, x * x * (3 - 2 * x))
    }
}
