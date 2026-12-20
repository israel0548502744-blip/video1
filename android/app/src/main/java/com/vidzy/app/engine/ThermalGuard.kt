package com.vidzy.app.engine

/**
 * When to pause for cooling between diffusion steps, and when to go on. Pure, so it is unit-tested.
 *
 * Pause: battery at 42 °C (40 °C while charging), the 10-second headroom forecast at 0.95
 * (1.0 = severe throttling), or Android's thermal status SEVERE or worse.
 * Resume: only once the battery is below 39 °C, the forecast below 0.85 and the status below
 * SEVERE. The gap between the two keeps it from flipping on and off.
 * Stop: thermal status CRITICAL or worse (the phone itself is about to cut performance hard).
 *
 * Those are the [DEFAULT] limits (Wan on the CPU, FastWan). Neodragon on the NPU uses [NPU]: the
 * NPU runs cooler than the CPU, and on the S25 Ultra a whole Neodragon run went through MODERATE
 * (status 2) and headroom 0.96 fine, while the default limits paused it there and then stopped it.
 */
object ThermalGuard {
    const val PAUSE_BATTERY_C = 42f
    const val PAUSE_BATTERY_CHARGING_C = 40f
    const val RESUME_BATTERY_C = 39f
    const val PAUSE_HEADROOM = 0.95f
    const val RESUME_HEADROOM = 0.85f
    /** PowerManager.THERMAL_STATUS_SEVERE / _CRITICAL. */
    const val STATUS_SEVERE = 3
    const val STATUS_CRITICAL = 4
    /** Charging warning in the UI from this battery temperature. */
    const val WARN_CHARGING_C = 38f

    enum class Action { RUN, PAUSE, STOP }

    data class Reading(val batteryC: Float, val charging: Boolean, val headroom: Float, val status: Int)

    /** Where to pause, where to go on, and where to stop. Pause and resume differ (hysteresis). */
    data class Limits(
        val pauseBatteryC: Float, val pauseBatteryChargingC: Float, val resumeBatteryC: Float,
        val pauseHeadroom: Float, val resumeHeadroom: Float,
        val pauseStatus: Int = STATUS_SEVERE, val stopStatus: Int = STATUS_CRITICAL,
    )

    val DEFAULT = Limits(PAUSE_BATTERY_C, PAUSE_BATTERY_CHARGING_C, RESUME_BATTERY_C, PAUSE_HEADROOM, RESUME_HEADROOM)

    /**
     * Neodragon on the NPU: pause only near real throttling, i.e. status SEVERE or the forecast at
     * 1.0. The battery limit stays only as a safety net, well above the 40 °C a normal run reaches.
     */
    val NPU = Limits(pauseBatteryC = 45f, pauseBatteryChargingC = 43f, resumeBatteryC = 42f,
        pauseHeadroom = 1.0f, resumeHeadroom = 0.95f)

    /** [paused]: whether we are already waiting (resume thresholds apply then). NaN headroom = unknown. */
    fun decide(r: Reading, paused: Boolean, l: Limits = DEFAULT): Action {
        if (r.status >= l.stopStatus) return Action.STOP
        val head = r.headroom.takeUnless { it.isNaN() }
        return if (!paused) {
            val hot = r.batteryC >= (if (r.charging) l.pauseBatteryChargingC else l.pauseBatteryC) ||
                (head != null && head >= l.pauseHeadroom) || r.status >= l.pauseStatus
            if (hot) Action.PAUSE else Action.RUN
        } else {
            val cool = r.batteryC < l.resumeBatteryC && (head == null || head < l.resumeHeadroom) && r.status < l.pauseStatus
            if (cool) Action.RUN else Action.PAUSE
        }
    }

    /** What to do after one more look at the sensors while waiting to cool down. */
    enum class Wait { GO_ON, KEEP_WAITING, SLOW_DOWN, STOP_HOT, STOP_TIMEOUT }

    /**
     * [waitedMs] of [maxCoolMs] gone. When the wait runs out: [slowOnTimeout] goes on at a reduced
     * pace (short cooling pauses between steps) instead of stopping the run.
     */
    fun whileWaiting(r: Reading, l: Limits, waitedMs: Long, maxCoolMs: Long, slowOnTimeout: Boolean): Wait =
        when (decide(r, paused = true, l)) {
            Action.RUN -> Wait.GO_ON
            Action.STOP -> Wait.STOP_HOT
            Action.PAUSE -> when {
                waitedMs < maxCoolMs -> Wait.KEEP_WAITING
                slowOnTimeout -> Wait.SLOW_DOWN
                else -> Wait.STOP_TIMEOUT
            }
        }

    /** Hebrew reason for a pause, for the progress line and the log. */
    fun reason(r: Reading, l: Limits = DEFAULT): String = buildList {
        if (r.batteryC >= (if (r.charging) l.pauseBatteryChargingC else l.pauseBatteryC)) add("הסוללה ב-%.1f מעלות".format(r.batteryC))
        if (!r.headroom.isNaN() && r.headroom >= l.pauseHeadroom) add("הטלפון קרוב להאטה")
        if (r.status >= l.pauseStatus) add("חום גבוה")
    }.ifEmpty { listOf("מתקרר") }.joinToString(", ")

    fun chargingWarning(batteryC: Float, charging: Boolean) = charging && batteryC >= WARN_CHARGING_C
}
