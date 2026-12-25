package com.vidzy.app.log

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.vidzy.app.BuildConfig

/** Memory figures, cheap enough to take at the start and end of every stage. */
object Mem {
    private var am: ActivityManager? = null
    fun init(ctx: Context) { am = ctx.getSystemService(ActivityManager::class.java) }

    /** Resident memory of this process (MB), from /proc/self/statm. Includes memory-mapped model pages in use. */
    fun rssMb(): Long = runCatching {
        java.io.File("/proc/self/statm").readText().trim().split(" ")[1].toLong() * 4096 / (1 shl 20)
    }.getOrDefault(-1)

    /** RAM the system still has free for apps (MB). */
    fun availMb(): Long = am?.let { a -> ActivityManager.MemoryInfo().also { a.getMemoryInfo(it) }.availMem shr 20 } ?: -1

    fun totalMb(): Long = am?.let { a -> ActivityManager.MemoryInfo().also { a.getMemoryInfo(it) }.totalMem shr 20 } ?: -1

    fun lowMemory(): Boolean = am?.let { a -> ActivityManager.MemoryInfo().also { a.getMemoryInfo(it) }.lowMemory } ?: false

    fun heapMb(): Long = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) shr 20 }
    fun nativeMb(): Long = android.os.Debug.getNativeHeapAllocatedSize() shr 20

    /** Logs a line whenever the app's memory moved by more than [STEP_MB] since the last line, to see a climb before Android kills the app. */
    const val STEP_MB = 60L
    @Volatile private var watching = false
    fun startWatch() {
        if (watching) return
        watching = true
        Thread({
            var last = rssMb()
            while (true) {
                Thread.sleep(2000)
                val now = rssMb()
                if (kotlin.math.abs(now - last) > STEP_MB) {
                    L.i("memory", "rss ${last} -> ${now} MB", extra = mapOf("heap_mb" to heapMb(), "native_mb" to nativeMb(),
                        "avail_mb" to availMb(), "low" to lowMemory()))
                    last = now
                }
            }
        }, "vidzy-memwatch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
}

/** Heat and battery, read between stages. */
object Sensors {
    private var pm: PowerManager? = null
    private var app: Context? = null
    fun init(ctx: Context) { app = ctx.applicationContext; pm = ctx.getSystemService(PowerManager::class.java) }

    /** Android's thermal status: 0 none, 1 light, 2 moderate, 3 severe, 4 critical, 5 emergency, 6 shutdown. */
    fun thermal(): Int = pm?.currentThermalStatus ?: -1

    /** Forecast of thermal headroom in 10 s (1.0 = throttling starts); NaN when the phone doesn't say. */
    fun headroom(): Float = synchronized(this) {
        // Android returns NaN when asked more than about once a second: keep the last answer.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - headroomAt >= 1100) {
            lastHeadroom = runCatching { pm?.getThermalHeadroom(10) ?: Float.NaN }.getOrDefault(Float.NaN)
            headroomAt = now
        }
        lastHeadroom
    }
    private var headroomAt = -10_000L
    private var lastHeadroom = Float.NaN

    /** Everything the heat guard looks at, in one reading. */
    fun reading(): com.vidzy.app.engine.ThermalGuard.Reading = battery().let { b ->
        com.vidzy.app.engine.ThermalGuard.Reading(b.tempC, b.charging, headroom(), thermal())
    }

    fun thermalName(s: Int = thermal()): String = when (s) {
        0 -> "תקין"; 1 -> "חמים"; 2 -> "חם"; 3 -> "חם מאוד"; 4 -> "קריטי"; 5 -> "חירום"; 6 -> "כיבוי"; else -> "לא ידוע"
    }

    data class Battery(val percent: Int, val charging: Boolean, val tempC: Float)

    fun battery(): Battery {
        val i = app?.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -10) ?: -10) / 10f
        return Battery(if (level >= 0) level * 100 / scale else -1,
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL, temp)
    }
}

/** What this phone is, written at every launch and into every exported report. */
object Device {
    /** Chip id used in model file names, or null when no NPU pack is compiled for this chip. */
    fun chip(): String? = if (Build.SOC_MODEL.uppercase().startsWith("SM8750")) "sm8750" else null

    fun ortVersion(): String = runCatching { ai.onnxruntime.OrtEnvironment.getEnvironment().version }.getOrDefault("?")

    fun info(ctx: Context): Map<String, Any?> {
        val stat = android.os.StatFs(ctx.filesDir.absolutePath)
        return linkedMapOf(
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "device" to Build.DEVICE,
            "android" to "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            "soc" to "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}",
            "npu_pack_chip" to (chip() ?: "none"),
            "ram_total_mb" to Mem.totalMb(),
            "ram_avail_mb" to Mem.availMb(),
            "storage_free_mb" to (stat.availableBytes shr 20),
            "app" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            "onnxruntime" to ortVersion(),
            "qnn" to BuildConfig.QNN_VERSION,
            // The runtime the Neodragon runner really opened in this process (QnnRuntime), with its own build id.
            "qnn_neodragon" to (com.vidzy.app.engine.QnnRuntime.active?.let { v -> "$v ${com.vidzy.app.engine.QnnRuntime.buildId}".trim() } ?: "not started"),
            "abi" to Build.SUPPORTED_ABIS.joinToString(),
        )
    }

    fun text(ctx: Context) = info(ctx).entries.joinToString("\n") { "${it.key}: ${it.value}" }
}
