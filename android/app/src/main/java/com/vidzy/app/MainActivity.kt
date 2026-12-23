package com.vidzy.app

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.ui.AppRoot
import com.vidzy.app.ui.VidzyTheme

/** The tabs, and screens opened from them. */
enum class Tab(val he: String) { CREATE("יצירה"), LONG("סרט ארוך"), VIDEOS("גלריה"), MODELS("מודלים"), BENCH("מדידה"), REPORTS("דוחות") }

object Nav {
    var tab by mutableStateOf(Tab.CREATE)
    /** A run whose timeline is open (reports screen), or null. */
    var openRun by mutableStateOf<String?>(null)
    fun go(t: Tab) {
        if (t != tab) L.i("ui", "tab ${t.name}", extra = mapOf("rss_mb" to Mem.rssMb(), "heap_mb" to Mem.heapMb(), "native_mb" to Mem.nativeMb()))
        tab = t; openRun = null
        com.vidzy.app.lab.LabNav.close()  // LAB: the lab is a page over the tabs
    }
}

class MainActivity : ComponentActivity() {
    /** Leaving the app stops a benchmark (a generation keeps going in the background). */
    override fun onStart() {
        super.onStart()
        WorkService.appVisible = true
        WorkService.clearDone(this)
    }

    override fun onStop() {
        super.onStop()
        WorkService.appVisible = false
        if (Jobs.active?.kind == JobKind.BENCHMARK && !isChangingConfigurations) {
            L.i("bench", "app left: stopping the benchmark"); Jobs.cancel("יצאת מהאפליקציה באמצע מדידה")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent {
            VidzyTheme(dark = Prefs.dark) {
                BackHandler(enabled = Nav.openRun != null || Nav.tab != Tab.CREATE) {
                    if (Nav.openRun != null) Nav.openRun = null else Nav.go(Tab.CREATE)
                }
                AppRoot()
            }
        }
    }
}
