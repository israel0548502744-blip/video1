package com.vidzy.app.engine

import com.vidzy.app.log.L
import com.vidzy.app.log.Run
import com.vidzy.app.log.Sensors
import com.vidzy.app.log.ThermalStop

/** Runs [ThermalGuard] between diffusion steps, for every engine. */
object HeatGate {
    /**
     * Heat guard between diffusion steps (ThermalGuard): pause while the battery or the forecast is
     * too hot, honestly shown as "cooling"; stop when Android reports critical heat, or after
     * [maxCoolMs] without cooling down. Wan and FastWan use this, with the default limits.
     */
    fun check(run: Run, checkCancel: () -> Unit, maxCoolMs: Long, resumable: Boolean = true, show: (String) -> Unit) {
        gate(run, checkCancel, ThermalGuard.DEFAULT, maxCoolMs, slowOnTimeout = false, slowPauseMs = 0L, slow = false,
            resumable = resumable, show = show)
    }

    /**
     * The general gate. With [slowOnTimeout], a wait that runs past [maxCoolMs] does not stop the
     * run: it goes on at a reduced pace, and every later gate that still finds the phone hot makes
     * a short cooling pause of [slowPauseMs] and then goes on. Only critical heat
     * ([ThermalGuard.Limits.stopStatus]) stops then.
     *
     * [slow]: whether the run is already at the reduced pace. Returns whether it is after this gate.
     */
    fun gate(run: Run, checkCancel: () -> Unit, limits: ThermalGuard.Limits, maxCoolMs: Long, slowOnTimeout: Boolean,
             slowPauseMs: Long, slow: Boolean, resumable: Boolean = true, show: (String) -> Unit): Boolean {
        var r = Sensors.reading()
        when (ThermalGuard.decide(r, paused = false, limits)) {
            ThermalGuard.Action.RUN -> {
                if (slow) L.i("thermal", "cool enough again, back to full pace", run.id, fields(r))
                return false
            }
            ThermalGuard.Action.STOP -> throw tooHot(r)
            ThermalGuard.Action.PAUSE -> {}
        }
        if (slow) {
            shortPause(run, checkCancel, limits, slowPauseMs, r, show)
            return true
        }
        L.w("thermal", "pausing: ${ThermalGuard.reason(r, limits)}", run.id, fields(r))
        var slowNow = false
        run.stage("המתנה לקירור", ThermalGuard.reason(r, limits)) {
            val t0 = System.currentTimeMillis()
            while (true) {
                show("עוצר לקירור: ${ThermalGuard.reason(r, limits)}" + if (r.charging) ". כדאי לנתק את המטען" else "")
                checkCancel()
                Thread.sleep(3000)
                r = Sensors.reading()
                when (ThermalGuard.whileWaiting(r, limits, System.currentTimeMillis() - t0, maxCoolMs, slowOnTimeout)) {
                    ThermalGuard.Wait.GO_ON -> break
                    ThermalGuard.Wait.KEEP_WAITING -> {}
                    ThermalGuard.Wait.STOP_HOT -> throw tooHot(r)
                    ThermalGuard.Wait.STOP_TIMEOUT ->
                        throw ThermalStop("הטלפון לא התקרר תוך ${maxCoolMs / 60_000} דקות" + if (resumable) ". אפשר להמשיך מאותה נקודה אחר כך" else "")
                    ThermalGuard.Wait.SLOW_DOWN -> { slowNow = true; break }
                }
            }
        }
        if (slowNow) {
            L.w("thermal", "no cool-down within ${maxCoolMs / 1000} s: going on at a reduced pace " +
                "(${slowPauseMs / 1000} s pauses while hot)", run.id, fields(r))
            return true
        }
        L.i("thermal", "cooled down (battery %.1f°C), continuing".format(r.batteryC), run.id, fields(r))
        return false
    }

    /** Reduced pace: a short, cancellable cooling pause, then go on whatever the reading. */
    private fun shortPause(run: Run, checkCancel: () -> Unit, limits: ThermalGuard.Limits, ms: Long,
                           r0: ThermalGuard.Reading, show: (String) -> Unit) {
        L.i("thermal", "reduced pace: ${ms / 1000} s pause (${ThermalGuard.reason(r0, limits)})", run.id, fields(r0))
        run.stage("הפסקת קירור קצרה", ThermalGuard.reason(r0, limits)) {
            val until = System.currentTimeMillis() + ms
            while (true) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) break
                show("ממשיך לאט כדי שהטלפון לא יתחמם: הפסקה של ${(left + 999) / 1000} שניות")
                checkCancel()
                Thread.sleep(minOf(1000L, left))
                val r = Sensors.reading()
                if (ThermalGuard.decide(r, paused = true, limits) == ThermalGuard.Action.STOP) throw tooHot(r)
            }
        }
    }

    private fun tooHot(r: ThermalGuard.Reading) =
        ThermalStop("הטלפון חם מדי (${Sensors.thermalName(r.status)}). כדאי לחכות שיתקרר")

    private fun fields(r: ThermalGuard.Reading) =
        mapOf("battery_c" to r.batteryC, "headroom" to r.headroom, "status" to r.status, "charging" to r.charging)
}
