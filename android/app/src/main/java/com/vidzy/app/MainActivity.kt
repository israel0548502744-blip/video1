package com.vidzy.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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

/**
 * The screens. The bottom bar shows [BAR]; the benchmark and the reports are tools for testing,
 * opened from the tools screen ([TOOLS], which also leads to the model lab) so the everyday screens
 * stay simple. The editor opens from the gallery, the lab as a page over the tabs (LabNav).
 */
enum class Tab(val he: String) {
    CREATE("יצירה"), LONG("ארוך"), VIDEOS("גלריה"), MODELS("מודלים"), TOOLS("כלים"), BENCH("מדידה"), REPORTS("דוחות");

    /** The bottom-bar entry this screen belongs to. */
    val barTab get() = if (this == BENCH || this == REPORTS) TOOLS else this

    companion object { val BAR = listOf(CREATE, LONG, VIDEOS, MODELS, TOOLS) }
}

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
    companion object { const val EXTRA_TAB = "tab" }

    /** A notification can open a given screen (the "ready" one opens the gallery). */
    private fun openFrom(i: Intent?) {
        val t = i?.getStringExtra(EXTRA_TAB)?.let { n -> Tab.entries.firstOrNull { it.name == n } } ?: return
        Nav.go(t)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) L.i("ui", "notification permission " +
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) "granted" else "refused")
    }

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
        // Progress, the cancel button and "the video is ready" are notifications (Android 13+ asks).
        // Asked only while not granted; after two refusals Android itself stops showing the dialog.
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            L.i("ui", "asking for the notification permission")
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        openFrom(intent)
        setContent {
            VidzyTheme(dark = Prefs.dark) {
                BackHandler(enabled = Nav.openRun != null || Nav.tab != Tab.CREATE) {
                    when {
                        Nav.openRun != null -> Nav.openRun = null
                        Nav.tab == Tab.BENCH || Nav.tab == Tab.REPORTS -> Nav.go(Tab.TOOLS)
                        else -> Nav.go(Tab.CREATE)
                    }
                }
                AppRoot()
            }
        }
    }
}
