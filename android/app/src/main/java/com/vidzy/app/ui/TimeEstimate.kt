package com.vidzy.app.ui

import com.vidzy.app.JobState
import com.vidzy.app.Jobs
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Packs
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Status

/**
 * How long a generation will take, from this phone's own past runs. Pure (no Android), so it is
 * unit-tested. Nothing is guessed when there is no history: the screens then show no estimate.
 *
 * A run's [key] is its model, its setting (Wan preset id or Neodragon quality name; "" for FastWan)
 * and what it makes (video or image).
 */
object TimeEstimate {
    /** How many recent matching runs the median uses (older ones may predate a faster build). */
    const val RECENT = 7

    fun key(model: String, setting: String, image: Boolean = false) = "$model|$setting|${if (image) "image" else "video"}"

    /**
     * The key of a finished run, or null when it says nothing about a new run's time: failed or
     * cancelled, resumed halfway, the NPU check, or an old Neodragon run whose "mode=image" can mean
     * either a start image or image mode (image mode records "output" since this change).
     */
    fun keyOf(r: RunRec): String? {
        if (r.status != Status.OK || r.totalMs <= 0) return null
        val p = r.params
        if (p["resumed_from"] != null) return null
        return when (r.kind) {
            "generate" -> {
                val image = p["output"] == "image"
                if (!image && r.model == "neodragon" && p["mode"] == "image" && p["output"] == null) return null
                key(r.model, (p["preset"] ?: p["quality"] ?: "").toString(), image)
            }
            // Benchmarks run the same pipeline as a text-to-video generation.
            "benchmark" -> when (p["mode"]) {
                "neodragon" -> key(r.model, (p["quality"] ?: "").toString())
                "wan21" -> key(r.model, if (p["quality"] == "DRAFT") "draft" else "normal")
                else -> null
            }
            else -> null
        }
    }

    fun median(xs: List<Long>): Long? {
        if (xs.isEmpty()) return null
        val s = xs.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** Median total time of the latest [RECENT] successful runs with [key]; null without history. */
    fun typicalMs(runs: List<RunRec>, key: String): Long? =
        median(runs.filter { keyOf(it) == key }.sortedByDescending { it.start }.take(RECENT).map { it.totalMs })

    /**
     * Time left in a running job. With history: the typical total, trusted less and less as the
     * job's own pace (elapsed / fraction) becomes known. Without history: the job's own pace only,
     * once there is enough of it (5 % and 10 s). Null = no honest estimate yet.
     */
    fun remainingMs(elapsedMs: Long, fraction: Float, typicalMs: Long?): Long? {
        val f = fraction.takeIf { !it.isNaN() }?.coerceIn(0f, 1f) ?: 0f
        val pace = if (f >= 0.05f && elapsedMs >= 10_000) (elapsedMs / f).toLong() else null
        val total = when {
            typicalMs != null && pace != null -> ((1 - f) * typicalMs + f * pace).toLong()
            typicalMs != null -> typicalMs
            pace != null -> pace
            else -> return null
        }
        return (total - elapsedMs).coerceAtLeast(0)
    }

    /**
     * A job reports each step's own progress (0 to 1 again in every step). These are the steps' rough
     * shares of the whole run, from the run reports, so the pace is taken from the whole and not from
     * the step: 10% into the decoder is near the end, not a tenth of the way.
     */
    private val NEODRAGON = listOf("text" to 0.03f, "frame" to 0.07f, "vae" to 0.02f, "mmdit" to 0.76f, "decode" to 0.11f, "save" to 0.01f)
    private val WAN = listOf("load" to 0.02f, "text" to 0.05f, "sample" to 0.85f, "decode" to 0.07f, "save" to 0.01f)
    private fun shares(model: String) = when {
        model == Packs.NEODRAGON -> NEODRAGON
        Models.byId(model)?.presets?.isNotEmpty() == true -> WAN
        else -> null
    }

    /** Whether this model's own pace says anything (without it only past runs do). */
    fun canPace(model: String) = shares(model) != null

    /** How far the whole run is, or null when it is not known (another model, the engine self-test). */
    fun overall(model: String, step: String, fraction: Float): Float? {
        val sh = shares(model) ?: return null
        val i = sh.indexOfFirst { it.first == step }
        if (i < 0) return null
        val f = fraction.takeIf { !it.isNaN() }?.coerceIn(0f, 1f) ?: 0f
        return sh.take(i).sumOf { it.second.toDouble() }.toFloat() + sh[i].second * f
    }

    fun remainingMs(s: JobState, now: Long, typicalMs: Long?): Long? = remainingMs(now - s.startedAt,
        (if (s.detail.startsWith(Jobs.SELF_TEST)) null else overall(s.model, s.step, s.fraction)) ?: 0f, typicalMs)

    /** "7 דקות", "40 שניות", "1:25 שעות": rounded, since it is only an estimate. */
    fun he(ms: Long): String {
        val s = (ms + 500) / 1000
        return when {
            s < 10 -> "כמה שניות"
            s < 55 -> "${(s + 2) / 5 * 5} שניות"
            s < 90 -> "דקה"
            s < 90 * 60 -> "${(s + 30) / 60} דקות"
            else -> ((s + 30) / 60).let { m -> "%d:%02d שעות".format(java.util.Locale.US, m / 60, m % 60) }
        }
    }
}
