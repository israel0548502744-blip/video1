package com.vidzy.app.engine

import kotlin.math.sqrt

/**
 * A cheap "is this still pure noise?" figure for a live preview frame (pure Kotlin, unit-tested).
 *
 * [Stat.hf] is the high-frequency share of the brightness: the mean squared difference between
 * neighbouring pixels (right and down) divided by twice the variance. Independent noise gives about
 * 1.0 (neighbours are unrelated); a picture with shapes gives much less, because neighbours are alike.
 * [Stat.bands] is the same figure for [BANDS] vertical bands, left to right, so a broken band (such as a
 * seam in the middle) shows in the log.
 */
object NoiseStat {
    const val BANDS = 4
    /** At or above this share a frame counts as noise. Conservative: real low-resolution previews sit well below. */
    const val NOISE_HF = 0.8f
    /** Below this brightness spread (0..255) a frame is flat, not noise. */
    const val MIN_STD = 4f

    class Stat(val hf: Float, val bands: FloatArray, val std: Float) {
        val looksLikeNoise get() = std >= MIN_STD && hf >= NOISE_HF
        fun summary() = "hf %.3f, bands [%s], std %.1f".format(hf, bands.joinToString(" ") { "%.2f".format(it) }, std)
    }

    private fun luma(c: Int): Float =
        0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)

    fun of(argb: IntArray, w: Int, h: Int): Stat {
        require(w > 0 && h > 0 && argb.size >= w * h) { "bad frame ${w}x$h (${argb.size})" }
        val y = FloatArray(w * h) { luma(argb[it]) }
        val all = hfShare(y, w, h, 0, w)
        val bands = FloatArray(BANDS) { b ->
            val x0 = b * w / BANDS; val x1 = (b + 1) * w / BANDS
            if (x1 - x0 >= 2) hfShare(y, w, h, x0, x1).first else 0f
        }
        return Stat(all.first, bands, all.second)
    }

    /** (hf share, std) over columns [x0, x1). */
    private fun hfShare(y: FloatArray, w: Int, h: Int, x0: Int, x1: Int): Pair<Float, Float> {
        var sum = 0.0; var sq = 0.0; var n = 0
        for (r in 0 until h) for (x in x0 until x1) { val v = y[r * w + x].toDouble(); sum += v; sq += v * v; n++ }
        val mean = sum / n
        val variance = (sq / n - mean * mean).coerceAtLeast(0.0)
        var d = 0.0; var m = 0
        for (r in 0 until h) for (x in x0 until x1) {
            val v = y[r * w + x]
            if (x + 1 < x1) { val e = v - y[r * w + x + 1]; d += e * e; m++ }
            if (r + 1 < h) { val e = v - y[(r + 1) * w + x]; d += e * e; m++ }
        }
        val std = sqrt(variance).toFloat()
        if (m == 0 || variance < 1e-6) return 0f to std
        return (d / m / (2 * variance)).toFloat() to std
    }

    /** Warn only once the run is at least halfway: early steps of a good run can still be rough. */
    fun warn(step: Int, total: Int, stat: Stat) = total > 0 && step * 2 >= total && stat.looksLikeNoise
}
