package com.vidzy.app.post

import kotlin.math.floor
import kotlin.math.roundToInt

enum class Motion(val he: String) { FORWARD("רגיל"), REVERSE("הפוך"), BOOMERANG("בומרנג"), LOOP("לולאה חלקה") }

/** Smooth motion with a frame-interpolation model (RIFE). Offered only when the model is installed. */
enum class Smooth(val he: String) { OFF("בלי"), DOUBLE("חלק פי 2"), SLOW("הילוך איטי פי 2") }

enum class Format(val he: String) { ORIGINAL("כמו המקור"), TALL_BLUR("לאורך, רקע מטושטש"), TALL_FILL("לאורך, חיתוך") }

enum class TextPos(val he: String) { TOP("למעלה"), MIDDLE("באמצע"), BOTTOM("למטה") }
enum class TextSize(val he: String, val share: Float) { SMALL("קטן", 0.055f), MEDIUM("בינוני", 0.08f), LARGE("גדול", 0.115f) }
enum class TextLook(val he: String) { WHITE("לבן"), BLACK("שחור"), BOX("על פס") }

data class TextSpec(val text: String, val pos: TextPos = TextPos.BOTTOM, val size: TextSize = TextSize.MEDIUM, val look: TextLook = TextLook.WHITE)

/** [uri]: the song the user picked on the phone. [volume] 0..1. */
data class MusicSpec(val uri: String, val name: String, val startSec: Float = 0f, val volume: Float = 0.8f)

/** Everything the editor can ask for. The source file is never changed: an edit makes a new file. */
data class EditSpec(
    /** First and last source frame to keep (inclusive); [end] past the last frame means "to the end". */
    val start: Int = 0, val end: Int = Int.MAX_VALUE,
    val motion: Motion = Motion.FORWARD,
    val speed: Float = 1f,
    val repeat: Int = 1,
    val smooth: Smooth = Smooth.OFF,
    /** 1 = off, 2 or 4 = enlarge with a model. */
    val upscale: Int = 1,
    /** How much of the model's sharper picture to use, against a plain enlargement. */
    val strength: Float = 0.7f,
    val format: Format = Format.ORIGINAL,
    val text: TextSpec? = null,
    /** Volume of the sound the video already has (0 = without it). */
    val sound: Float = 1f,
    val music: MusicSpec? = null,
    val gif: Boolean = false,
) {
    val tall get() = format != Format.ORIGINAL
    /** True when saving would only make a copy of the same video. */
    fun isPlain(frames: Int) = start == 0 && end >= frames - 1 && motion == Motion.FORWARD && speed == 1f && repeat == 1 &&
        smooth == Smooth.OFF && upscale == 1 && !tall && text == null && music == null && !gif && sound == 1f

    /** A few words for the gallery card, e.g. "בומרנג · לאורך". */
    fun describe(frames: Int): String = buildList {
        if (start > 0 || end < frames - 1) add("חיתוך")
        if (motion != Motion.FORWARD) add(motion.he)
        if (speed != 1f) add("מהירות \u2066×${speedText(speed)}\u2069")
        if (repeat > 1) add("חזרה \u2066×$repeat\u2069")
        if (smooth != Smooth.OFF) add(smooth.he)
        if (upscale > 1) add("הגדלה פי $upscale")
        if (tall) add("לאורך")
        if (text != null) add("טקסט")
        if (music != null) add("מוזיקה")
        if (gif) add("GIF")
    }.joinToString(" · ").ifEmpty { "עותק" }

    companion object {
        val SPEEDS = listOf(0.5f, 1f, 1.5f, 2f, 3f)
        val REPEATS = listOf(1, 2, 3, 5)
        fun speedText(s: Float) = if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()
    }
}

/** One picture of the result, named by the source frames it is made of. */
sealed interface Shot
data class Src(val i: Int) : Shot
/** A cross-fade: [w] is the share of [b]. */
data class Mix(val a: Int, val b: Int, val w: Float) : Shot
/** A new picture between two neighbours, [t] of the way from [a] to [b] (made by the interpolation model). */
data class Between(val a: Shot, val b: Shot, val t: Float) : Shot

data class Plan(val shots: List<Shot>, val fps: Int) { val seconds get() = shots.size / fps.toDouble() }

/** Turns an [EditSpec] into the exact list of pictures to show. */
object Timeline {
    /** Frames that fade into each other where a smooth loop closes. */
    fun loopFade(len: Int) = if (len < 8) 0 else minOf(8, len / 4)

    fun range(frames: Int, spec: EditSpec): IntRange {
        require(frames > 0) { "no frames" }
        val s = spec.start.coerceIn(0, frames - 1)
        return s..spec.end.coerceIn(s, frames - 1)
    }

    /** One pass of the motion at the source's own pace. */
    internal fun cycle(r: IntRange, motion: Motion): List<Shot> {
        val len = r.last - r.first + 1
        return when (motion) {
            Motion.FORWARD -> r.map { Src(it) }
            Motion.REVERSE -> r.reversed().map { Src(it) }
            // The turning points are shown once, so the swing has no stutter at either end.
            Motion.BOOMERANG -> r.map { Src(it) } + (r.last - 1 downTo r.first + 1).map { Src(it) }
            Motion.LOOP -> {
                val n = loopFade(len)
                if (n == 0) r.map { Src(it) }
                // The clip's last n frames fade into its first n, and the end is dropped: the last
                // picture shown is followed naturally by the first one.
                else List(len - n) { k -> if (k < n) Mix(r.last + 1 - n + k, r.first + k, (k + 1f) / (n + 1)) else Src(r.first + k) }
            }
        }
    }

    /** Whether the first picture of a pass is the natural next one after its last (no jump). */
    private fun closes(len: Int, m: Motion) = when (m) { Motion.BOOMERANG -> len > 1; Motion.LOOP -> loopFade(len) > 0; else -> false }

    /** The same in-between picture always gets the same name, also when it is played backwards. */
    private fun between(a: Shot, b: Shot, t: Float) =
        if (a is Src && b is Src && a.i > b.i) Between(b, a, ((1 - t) * 100).roundToInt() / 100f) else Between(a, b, t)

    /** A GIF at 24 pictures a second is huge and players slow it down anyway. */
    fun gifFps(fps: Int) = if (fps <= 16) fps else fps / 2

    fun plan(frames: Int, fps: Int, spec: EditSpec, canInterpolate: Boolean = true): Plan {
        val r = range(frames, spec)
        val one = cycle(r, spec.motion)
        val all = ArrayList<Shot>(one.size * spec.repeat)
        repeat(spec.repeat.coerceAtLeast(1)) { all += one }
        val closes = closes(r.last - r.first + 1, spec.motion)
        val smooth = if (canInterpolate) spec.smooth else Smooth.OFF
        val speed = spec.speed.toDouble() * if (smooth == Smooth.SLOW) 0.5 else 1.0
        val outFps = when { spec.gif -> gifFps(fps); smooth == Smooth.DOUBLE -> fps * 2; else -> fps }
        val step = speed * fps / outFps
        val count = (all.size / step).roundToInt().coerceAtLeast(1)
        val shots = ArrayList<Shot>(count)
        for (k in 0 until count) {
            val pos = k * step + 1e-6
            val i = floor(pos).toInt().coerceAtMost(all.size - 1)
            val t = (pos - i).toFloat()
            val seam = (i + 1) % one.size == 0     // the next picture belongs to the next pass
            val next = when { seam && !closes -> null; i + 1 < all.size -> all[i + 1]; closes -> all[0]; else -> null }
            shots += if (smooth == Smooth.OFF || t < 0.02f || next == null || next == all[i]) all[i]
                else if (t > 0.98f) next else between(all[i], next, (t * 100).roundToInt() / 100f)
        }
        return Plan(shots, outFps)
    }
}
