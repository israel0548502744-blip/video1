package com.vidzy.app.engine

import android.content.Context
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A known-answer check for the Wan engine. The same tiny run (fixed prompt, seed and settings,
 * tiny decoder) was made on a server with stable-diffusion.cpp at the app's pinned commit
 * (assets/wan21_selftest_ref.bin: 5 frames, each 128×128 averaged down to 32×32 RGB). On a phone
 * whose engine works, the frames match it closely (an ARM build under emulation: mean difference
 * 1.2 of 255); an engine that turns out noise, flat colour or smears does not.
 *
 * Two measures, both needed: the mean absolute difference, and the correlation of the pixels
 * with the reference (a flat or noisy frame can have a small difference from this pale snowy
 * scene, but no correlation with it).
 */
object WanSelfTest {
    const val SIDE = 32
    const val ASSET = "wan21_selftest_ref.bin"

    /** The run the reference was made with (engine: Euler, cfg 6, shift 3, no step cache). */
    val PRESET = WanPreset("selftest", "בדיקת תקינות", "128×128, 5 פריימים, 4 צעדים", 128, 128, 5, 4, 6f, 3f, false)
    const val PROMPT = "a red fox running through fresh snow at golden hour"
    const val SEED = 7L

    const val MAX_MEAN_DIFF = 12f
    const val MIN_CORRELATION = 0.6f

    /**
     * Ways to run the engine, tried in order when the self-test fails on the CPU. The engine's own
     * math is right on the server and under ARM emulation, so a phone-only failure most likely sits
     * in a path the emulator does not stress: the step cache, the low-memory paths (weight prefetch,
     * segmented compute, auto-fit planning from the phone's free RAM), flash attention (half-precision
     * sums) or the split of work between threads. The first mode that passes is kept for every run.
     *
     * [contextExtras] go to the engine when it is created, [generationExtras] to each generation;
     * [noStepCache] drops any step cache ("cache.mode=...") the preset asks for.
     * In test mode the reports screen can also pick a mode by hand (a diagnostic run on the phone).
     */
    data class Mode(val id: String, val label: String, val contextExtras: String, val threads: Int,
                    val generationExtras: String = "", val noStepCache: Boolean = false)
    /** The memory-path options every mode after "noprefetch" keeps (cheap on the CPU: they change planning, not math). */
    private const val NO_PREFETCH = "disable_prefetch=b:1;disable_segmented_compute=b:1"
    private const val NO_FIT = "auto_fit=b:0;$NO_PREFETCH"
    /** Each mode adds one change to the one before it (the last three keep "nofit"), so the first that passes names the cause. */
    val MODES = listOf(
        Mode("default", "רגיל", "", 0),
        Mode("nocache", "בלי מטמון צעדים", "", 0, noStepCache = true),
        Mode("noprefetch", "בלי טעינה מראש ובלי חישוב במקטעים", NO_PREFETCH, 0, noStepCache = true),
        Mode("nofit", "בלי התאמת זיכרון אוטומטית", NO_FIT, 0, noStepCache = true),
        Mode("noflash", "בלי flash attention", "attn_type=s:off;$NO_FIT", 0, noStepCache = true),
        Mode("t4", "4 תהליכונים", NO_FIT, 4, noStepCache = true),
        Mode("t1", "תהליכון אחד, בלי flash attention", "attn_type=s:off;$NO_FIT", 1, noStepCache = true),
    )
    fun mode(id: String) = MODES.firstOrNull { it.id == id } ?: MODES[0]

    /** The generation options a preset runs with in [mode]: its own, minus a step cache if the mode drops it, plus the mode's. */
    fun generationExtras(preset: String, mode: Mode): String {
        val own = preset.split(';').filter { it.isNotBlank() }
            .filterNot { mode.noStepCache && it.trim().startsWith("cache.") }
        return (own + mode.generationExtras.split(';').filter { it.isNotBlank() }).joinToString(";")
    }

    class Reference(val frames: Int, val pixels: ByteArray, val prompt: String = PROMPT, val seed: Long = SEED)

    data class Result(val meanDiff: Float, val correlation: Float, val frames: Int) {
        val ok get() = meanDiff <= MAX_MEAN_DIFF && correlation >= MIN_CORRELATION
        fun summary() = "הפרש ממוצע %.1f מתוך 255 (עד %.0f), התאמה %.2f (לפחות %.1f), %d פריימים"
            .format(meanDiff, MAX_MEAN_DIFF, correlation, MIN_CORRELATION, frames)
    }

    fun reference(ctx: Context): Reference {
        val b = ctx.assets.open(ASSET).use { it.readBytes() }
        return Reference(b.size / (SIDE * SIDE * 3), b)
    }

    /** Averages a w×h RGB frame (3 bytes a pixel) down to SIDE×SIDE. */
    fun shrink(rgb: ByteArray, w: Int, h: Int): FloatArray {
        val bx = w / SIDE; val by = h / SIDE
        require(bx > 0 && by > 0 && rgb.size >= w * h * 3) { "frame ${w}x$h is too small" }
        val out = FloatArray(SIDE * SIDE * 3)
        val n = (bx * by).toFloat()
        for (y in 0 until SIDE) for (x in 0 until SIDE) for (c in 0 until 3) {
            var s = 0
            for (dy in 0 until by) for (dx in 0 until bx) s += rgb[((y * by + dy) * w + x * bx + dx) * 3 + c].toInt() and 0xFF
            out[(y * SIDE + x) * 3 + c] = s / n
        }
        return out
    }

    fun compare(ref: Reference, frames: List<ByteArray>, w: Int, h: Int): Result {
        val count = minOf(ref.frames, frames.size)
        require(count > 0) { "no frames to compare" }
        var diff = 0.0; var n = 0
        var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0
        val per = SIDE * SIDE * 3
        for (f in 0 until count) {
            val got = shrink(frames[f], w, h)
            for (i in 0 until per) {
                val a = (ref.pixels[f * per + i].toInt() and 0xFF).toDouble()
                val b = got[i].toDouble()
                diff += abs(a - b); n++
                sa += a; sb += b; saa += a * a; sbb += b * b; sab += a * b
            }
        }
        val cov = sab / n - (sa / n) * (sb / n)
        val va = saa / n - (sa / n) * (sa / n); val vb = sbb / n - (sb / n) * (sb / n)
        val corr = if (va <= 1e-9 || vb <= 1e-9) 0.0 else cov / sqrt(va * vb)
        // Fewer frames than the reference is itself a failure.
        val res = Result((diff / n).toFloat(), corr.toFloat(), frames.size)
        return if (frames.size < ref.frames) res.copy(correlation = 0f) else res
    }
}
