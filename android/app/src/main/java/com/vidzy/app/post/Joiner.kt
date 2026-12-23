package com.vidzy.app.post

import kotlin.math.sqrt

/** Average and spread of each colour channel, 0..255. */
class ColorStats(val mean: FloatArray, val dev: FloatArray) {
    companion object {
        fun of(frames: List<Frame>): ColorStats {
            val sum = DoubleArray(3); val sq = DoubleArray(3); var n = 0L
            for (f in frames) {
                for (i in f.px.indices step 3) {
                    val p = f.px[i]
                    for (c in 0..2) { val v = (p shr (16 - 8 * c) and 255).toDouble(); sum[c] += v; sq[c] += v * v }
                    n++
                }
            }
            val m = FloatArray(3) { (sum[it] / n).toFloat() }
            return ColorStats(m, FloatArray(3) { sqrt((sq[it] / n - (sum[it] / n) * (sum[it] / n)).coerceAtLeast(0.0)).toFloat() })
        }
    }
}

/**
 * A video and the clip that continues it, as one video. The continuation was made from the first
 * one's last picture, so it opens with a copy of that picture (dropped here), and its colours are a
 * little off; the difference is eased out over the first [EASE] pictures instead of jumping.
 * The result has the continuation's size and rate; a first part of another shape is cut to fit.
 */
class JoinedSource(private val a: FrameSource, private val b: FrameSource) : FrameSource {
    companion object {
        /** Each continuation drifts a little further from the first picture: past three it shows. */
        const val MAX_EXTENSIONS = 3
        const val EASE = 12
        private const val SAMPLE = 8
        /** Opening pictures of the continuation closer than this to the last one are the same picture. */
        private const val SAME = 0.006f
        private const val MAX_DROP = 3

        /** Share of the colour correction on the continuation's picture number [k]: 1 fading to 0. */
        fun ease(k: Int): Float {
            if (k >= EASE) return 0f
            val x = k / EASE.toFloat()
            return 1f - x * x * (3 - 2 * x)
        }
    }

    override val w = b.w
    override val h = b.h
    override val fps = b.fps
    /** Pictures of the first part, at the second part's rate. */
    val firstCount = maxOf(1, Math.round(a.count * b.fps / a.fps.toDouble()).toInt())
    private fun readA(i: Int) = Resize.cover(a.read((i.toLong() * a.fps / b.fps).toInt().coerceIn(0, a.count - 1)), w, h)

    /** How many opening pictures of the continuation repeat the first part's last one (at least 1). */
    val dropped: Int
    private val from: ColorStats
    private val to: ColorStats

    init {
        require(b.count > MAX_DROP) { "ההמשך קצר מדי" }
        val last = readA(firstCount - 1)
        var d = 1
        while (d < MAX_DROP && Px.difference(last, b.read(d)) < SAME) d++
        dropped = d
        to = ColorStats.of((maxOf(0, firstCount - SAMPLE) until firstCount).map { readA(it) })
        from = ColorStats.of((d until minOf(b.count, d + SAMPLE)).map { b.read(it) })
    }

    override val count = firstCount + b.count - dropped

    override fun read(i: Int): Frame {
        if (i < firstCount) return readA(i)
        val k = i - firstCount
        val f = b.read(dropped + k)
        val e = ease(k)
        return if (e <= 0f) f else recolor(f, e)
    }

    private fun recolor(f: Frame, e: Float): Frame {
        val lut = Array(3) { c ->
            // Limited, so a clip that really changes (someone turns on a light) is not forced back.
            val gain = if (from.dev[c] < 1f) 1f else (to.dev[c] / from.dev[c]).coerceIn(0.75f, 1.33f)
            val mean = from.mean[c] + (to.mean[c] - from.mean[c]).coerceIn(-40f, 40f)
            IntArray(256) { v -> clamp255(v + e * ((v - from.mean[c]) * gain + mean - v)) }
        }
        val out = Frame(f.w, f.h)
        rows(f.h) { y ->
            for (i in y * f.w until (y + 1) * f.w) {
                val p = f.px[i]
                out.px[i] = rgb(lut[0][p shr 16 and 255], lut[1][p shr 8 and 255], lut[2][p and 255])
            }
        }
        return out
    }
}
