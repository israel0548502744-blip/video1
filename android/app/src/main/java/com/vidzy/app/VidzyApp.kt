package com.vidzy.app

import android.app.Application
import android.content.ComponentCallbacks2
import com.vidzy.app.engine.Gpu
import com.vidzy.app.log.Crashes
import com.vidzy.app.log.Device
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.log.Runs
import com.vidzy.app.log.Sensors

class VidzyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (getProcessName().endsWith(":probe")) {
            // The NPU check's own process: no log files, run records or crash files from here
            // (two processes writing them would clash). Results go back to the main process.
            Mem.init(this); Sensors.init(this)
            return
        }
        L.init(this)
        Mem.init(this)
        Sensors.init(this)
        Prefs.load(this)
        Gpu.init(filesDir)
        Crashes.init(this)
        Runs.init(this)
        L.i("app", "start", extra = Device.info(this))
        Mem.startWatch()
        Jobs.loadPending(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        L.w("memory", "onTrimMemory level $level", extra = mapOf("avail_mb" to Mem.availMb(), "rss_mb" to Mem.rssMb()))
        // RUNNING_LOW / RUNNING_CRITICAL (still delivered before Android 14) and BACKGROUND or worse
        // are real memory pressure; UI_HIDDEN only means the screen was left.
        @Suppress("DEPRECATION")
        val pressure = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (pressure) Jobs.trim(level, evictIdle = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
    }
}
