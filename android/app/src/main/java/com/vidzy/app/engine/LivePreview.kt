package com.vidzy.app.engine

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.Prefs
import com.vidzy.app.log.L

/** A preview from the native engine: [frames] RGB pictures of [w]×[h], one after the other in [rgb]. */
fun interface SdPreview {
    fun onPreview(rgb: ByteArray, w: Int, h: Int, frames: Int, step: Int, total: Int)
}

/**
 * The live preview: what the video looks like so far, shown on the create screen while it is made.
 * - Wan: every few sampling steps the tiny decoder (already in the model's pack) turns the current
 *   guess into a short, small clip. Each one also goes through [NoiseCheck]; when a run turns out
 *   noise the screen offers to stop it. It never stops by itself.
 * - Neodragon: the first picture of the video ([still]), as soon as SSD-1B has drawn it.
 * Off in benchmarks (it would change what they measure) and in Wan's self-test.
 */
object LivePreview {
    /** Longest side of a preview picture, and pictures per clip: about 2 MB at most. */
    const val MAX_SIDE = 256
    const val MAX_FRAMES = 9
    /** Previews per run to aim for; runs of a few steps get one after every step. */
    const val PER_RUN = 5

    class Clip(val frames: List<Bitmap>, val caption: String)

    /** The newest preview, or null (none yet, or no generation runs). */
    var clip by mutableStateOf<Clip?>(null); private set
    /** True while the previews look like noise and the user has not chosen to go on. */
    var noise by mutableStateOf(false); private set

    @Volatile private var on = false
    @Volatile private var dismissed = false

    /** A job starts: forget the last run's preview. [generating]: only then are previews shown. */
    fun begin(generating: Boolean) { clip = null; noise = false; dismissed = false; on = generating && Prefs.livePreview }
    fun end() { on = false; clip = null; noise = false }

    /** The user saw the warning and wants the run to go on: not asked again in this run. */
    fun goOn() { dismissed = true; noise = false; L.i("preview", "noise warning dismissed, the run goes on") }

    /** Sampling steps between previews. Each costs one run of the tiny decoder. */
    fun intervalFor(steps: Int) = (steps / PER_RUN).coerceAtLeast(1)

    /** Turns previews on (or off) for the next generation on [handle]. A failure only loses the preview. */
    fun attach(handle: Long, preset: WanPreset, runId: String) {
        val use = on && preset !== WanSelfTest.PRESET
        runCatching {
            if (!use) SdNative.setPreview(handle, 0, 0, 0, null)
            else SdNative.setPreview(handle, intervalFor(preset.steps), MAX_SIDE, MAX_FRAMES, listener(runId))
        }.onFailure { L.w("preview", "not available: ${it.message}", runId) }
    }

    /** Takes one run's previews. A new one per run, so the noise count starts from zero. */
    internal fun listener(runId: String): SdPreview {
        val streak = NoiseCheck.Streak()
        return SdPreview { rgb, w, h, n, step, total ->
            // Called on the engine's thread: nothing here may stop the generation.
            try {
                if (on) {
                    val per = w * h * 3
                    val mid = n / 2 * per
                    val score = NoiseCheck.score(rgb.copyOfRange(mid, mid + per), w, h)
                    L.i("preview", "step $step/$total, $n frames ${w}x$h: ${score.summary()}", runId)
                    val bad = streak.add(score)
                    clip = Clip((0 until n).map { bitmap(rgb, it * per, w, h) }, "ככה הסרטון נראה אחרי צעד $step מתוך $total")
                    // On the last step stopping saves nothing.
                    val warn = bad && !dismissed && step < total
                    if (warn && !noise) L.w("preview", "looks like noise at step $step/$total, offering to stop", runId)
                    noise = warn
                }
            } catch (e: Throwable) { L.w("preview", "dropped: ${e.javaClass.simpleName} ${e.message}", runId) }
        }
    }

    /** A single picture made on the way (Neodragon's first frame). Keeps a small copy of it. */
    fun still(bmp: Bitmap, caption: String) {
        if (!on) return
        runCatching {
            val k = minOf(1f, MAX_SIDE * 2f / maxOf(bmp.width, bmp.height))
            // createScaledBitmap may return bmp itself; the engine may recycle that one.
            val small = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
            clip = Clip(listOf(if (small === bmp) bmp.copy(Bitmap.Config.ARGB_8888, false) else small), caption)
        }.onFailure { L.w("preview", "still dropped: ${it.message}") }
    }

    private fun bitmap(rgb: ByteArray, from: Int, w: Int, h: Int): Bitmap {
        val px = IntArray(w * h) { i ->
            val o = from + i * 3
            (0xFF shl 24) or ((rgb[o].toInt() and 0xFF) shl 16) or ((rgb[o + 1].toInt() and 0xFF) shl 8) or (rgb[o + 2].toInt() and 0xFF)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
