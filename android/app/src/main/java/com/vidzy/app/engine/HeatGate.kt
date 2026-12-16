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
     * [maxCoolMs] without cooling down.
     */
    fun check(run: Run, checkCancel: () -> Unit, maxCoolMs: Long, resumable: Boolean = true, show: (String) -> Unit) {
        var r = Sensors.reading()
        when (ThermalGuard.decide(r, paused = false)) {
            ThermalGuard.Action.RUN -> return
            ThermalGuard.Action.STOP -> throw ThermalStop("הטלפון חם מדי (${Sensors.thermalName(r.status)}). כדאי לחכות שיתקרר")
            ThermalGuard.Action.PAUSE -> {}
        }
        L.w("thermal", "pausing: ${ThermalGuard.reason(r)}", run.id,
            mapOf("battery_c" to r.batteryC, "headroom" to r.headroom, "status" to r.status, "charging" to r.charging))
        run.stage("המתנה לקירור", ThermalGuard.reason(r)) {
            val until = System.currentTimeMillis() + maxCoolMs
            while (true) {
                show("עוצר לקירור: ${ThermalGuard.reason(r)}" + if (r.charging) ". כדאי לנתק את המטען" else "")
                checkCancel()
                Thread.sleep(3000)
                r = Sensors.reading()
                when (ThermalGuard.decide(r, paused = true)) {
                    ThermalGuard.Action.RUN -> break
                    ThermalGuard.Action.STOP -> throw ThermalStop("הטלפון חם מדי (${Sensors.thermalName(r.status)}). כדאי לחכות שיתקרר")
                    ThermalGuard.Action.PAUSE -> if (System.currentTimeMillis() > until)
                        throw ThermalStop("הטלפון לא התקרר תוך ${maxCoolMs / 60_000} דקות" + if (resumable) ". אפשר להמשיך מאותה נקודה אחר כך" else "")
                }
            }
        }
        L.i("thermal", "cooled down (battery %.1f°C), continuing".format(r.batteryC), run.id)
    }
}
