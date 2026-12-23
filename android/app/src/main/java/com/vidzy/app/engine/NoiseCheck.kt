package com.vidzy.app.engine

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Tells a live-preview picture from the colored noise a broken Wan run makes, without knowing what
 * the picture should look like (WanSelfTest has a reference; a user's own prompt has none).
 *
 * The frame is averaged down to 16×16 (32×32 from [WanSelfTest.shrink], then by two). The size
 * matters: the decoder paints noise as soft blobs 8-16 pixels wide, so at 32×32 blobs still look
 * like a picture; at 16×16 a cell of a 256-pixel frame holds a whole blob. Two measures, both needed:
 * - neighbours: how well each cell predicts the cell next to it (correlation, 0 in noise).
 * - colour: how much of the variation is colour rather than brightness. Fine textures (grass,
 *   gravel, stars) also have unlike neighbours, but they are nearly one colour; engine noise is not.
 *
 * Limits set from measurements on a server (2026-12-23): noise from the real engine and decoder
 * (random weights) at 256×256 and 416×240 gave neighbours 0.01-0.13, colour 0.18-0.26; coloured
 * photos and real Wan output gave neighbours 0.58-0.95; grey textures 0.07-0.39 with colour up to
 * 0.04. Not measured: the first steps of a healthy real Wan run.
 */
object NoiseCheck {
    data class Score(val neighbours: Float, val colour: Float, val spread: Float) {
        /** One flat colour: what an engine gives when its numbers broke (NaN). */
        val blank get() = spread < MIN_SPREAD
        val noisy get() = !blank && neighbours < MAX_NEIGHBOURS && colour > MIN_COLOUR
        val bad get() = blank || noisy
        fun summary() = "neighbours %.2f, colour %.2f, spread %.1f%s"
            .format(java.util.Locale.US, neighbours, colour, spread, if (blank) " BLANK" else if (noisy) " NOISE" else "")
    }

    const val MAX_NEIGHBOURS = 0.3f
    const val MIN_COLOUR = 0.1f
    const val MIN_SPREAD = 0.75f
    /** Previews in a row that must look bad before the app says anything. */
    const val IN_A_ROW = 2

    fun score(rgb: ByteArray, w: Int, h: Int): Score {
        val n = WanSelfTest.SIDE / 2
        val fine = WanSelfTest.shrink(rgb, w, h)
        val s = FloatArray(n * n * 3) { i ->
            val x = i / 3 % n * 2; val y = i / 3 / n * 2; val c = i % 3
            fun f(dx: Int, dy: Int) = fine[((y + dy) * 2 * n + x + dx) * 3 + c]
            (f(0, 0) + f(1, 0) + f(0, 1) + f(1, 1)) / 4
        }
        val mean = DoubleArray(3)
        for (i in s.indices) mean[i % 3] += s[i].toDouble()
        for (c in 0 until 3) mean[c] /= (n * n).toDouble()
        fun v(x: Int, y: Int, c: Int) = s[(y * n + x) * 3 + c] - mean[c]

        var total = 0.0; var bright = 0.0
        var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (y in 0 until n) for (x in 0 until n) {
            val r = v(x, y, 0); val g = v(x, y, 1); val b = v(x, y, 2)
            total += r * r + g * g + b * b
            val m = (r + g + b) / 3
            bright += 3 * m * m
            for (c in 0 until 3) {
                val a = v(x, y, c)
                if (x + 1 < n) { val o = v(x + 1, y, c); ab += a * o; aa += a * a; bb += o * o }
                if (y + 1 < n) { val o = v(x, y + 1, c); ab += a * o; aa += a * a; bb += o * o }
            }
        }
        val spread = sqrt(total / (n * n * 3))
        if (total < 1e-6) return Score(0f, 0f, 0f)
        return Score((ab / sqrt(max(aa * bb, 1e-12))).toFloat(), (1 - bright / total).toFloat(), spread.toFloat())
    }

    /** Counts bad previews in a row; a good one starts the count again. */
    class Streak {
        private var bad = 0
        /** Adds a preview's score; true while the last [IN_A_ROW] (or more) all looked bad. */
        fun add(s: Score): Boolean { bad = if (s.bad) bad + 1 else 0; return bad >= IN_A_ROW }
    }
}
