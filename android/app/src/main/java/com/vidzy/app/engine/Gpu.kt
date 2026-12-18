package com.vidzy.app.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.Prefs
import com.vidzy.app.log.L
import java.io.File

/**
 * Experimental GPU option: Wan's video model on the Adreno GPU through ggml's OpenCL backend.
 * Off by default (Settings). Whatever goes wrong, generation falls back to the CPU:
 * - no OpenCL driver, or no GPU device: the CPU is used from the start;
 * - the engine fails to start, or a generation fails, on the GPU: the run goes on on the CPU, and
 *   the GPU is skipped until the app restarts;
 * - the app dies while the GPU works (a driver crash can't be caught): on the next start
 *   [Guard.takeCrash] finds the marker and the option is turned off.
 */
object Gpu {
    /** Only the video model goes to the GPU. The text encoder and the decoder stay on the CPU: they
     *  run once per video, and keeping them off the GPU leaves its memory to the video model. */
    fun backendSpec(device: String) = "diffusion=$device,te=cpu,vae=cpu"

    /** The engine option that picks the backend ("backend" in stable-diffusion.cpp). */
    fun backendExtra(device: String?) = "backend=s:" + (device?.let(::backendSpec) ?: "cpu")

    /** Joins engine option strings ("key=t:value;..."), skipping empty ones. */
    fun withExtra(vararg extras: String) = extras.filter { it.isNotBlank() }.joinToString(";")

    /** GPU devices in the engine's device list ("name<TAB>description" per line), e.g. "GPUOpenCL". */
    fun gpuDevices(list: String): List<String> = list.lines()
        .map { it.substringBefore('\t').trim() }
        .filter { it.isNotEmpty() && !it.startsWith("CPU", ignoreCase = true) && (it.contains("GPU", true) || it.contains("OpenCL", true)) }

    /** Last outcome, for the settings screen ("" until a run tried the GPU). */
    var lastNote by mutableStateOf(""); private set
    /** Set after the GPU failed in this process: the CPU is used until the app restarts. */
    @Volatile var failedThisSession: String? = null; private set

    fun note(text: String) { lastNote = text; L.i("gpu", text) }

    fun markFailed(error: String) {
        failedThisSession = error
        note("ה-GPU נכשל, והריצה עברה ל-CPU. ה-GPU לא ינוסה שוב עד שהאפליקציה תיפתח מחדש. הפרטים: $error")
    }

    /**
     * The GPU device to use now, or null for the CPU (with the reason in [lastNote] and the log).
     * Lists the engine's devices, so call it only when the option is on.
     */
    fun pick(): String? {
        if (!Prefs.gpuExperimental) return null
        failedThisSession?.let { L.i("gpu", "skipped: failed earlier in this session"); return null }
        if (!SdNative.loaded) return null
        if (!SdNative.hasGpu()) { note("הגרסה הזאת נבנתה בלי GPU. רץ על ה-CPU."); return null }
        if (!SdNative.gpuAllowedAtLoad) {
            note("ה-GPU הופעל אחרי שהמנוע כבר נטען. צריך לסגור את האפליקציה ולפתוח אותה מחדש. עד אז רץ על ה-CPU.")
            return null
        }
        val list = runCatching { SdNative.devices() }.getOrDefault("")
        val status = runCatching { SdNative.gpuStatus() }.getOrDefault("?")
        L.i("gpu", "devices: ${list.replace('\n', '|').replace('\t', ' ')}; driver: $status")
        val dev = gpuDevices(list).firstOrNull()
        if (dev == null) note("לא נמצא GPU שהמנוע יכול להשתמש בו (OpenCL: $status). רץ על ה-CPU.")
        return dev
    }

    /** Leaves a marker while the GPU works, so a crash there is seen on the next start. */
    class Guard(private val marker: File) {
        fun <T> around(what: String, body: () -> T): T {
            runCatching { marker.parentFile?.mkdirs(); marker.writeText(what) }
            try { return body() } finally { marker.delete() }
        }

        /** What the GPU was doing when the app last stopped, or null; clears the marker. */
        fun takeCrash(): String? {
            if (!marker.exists()) return null
            val what = runCatching { marker.readText() }.getOrDefault("").ifBlank { "?" }
            marker.delete()
            return what
        }
    }

    @Volatile var guard: Guard? = null; private set

    /** At app start (main process), after [Prefs.load]. */
    fun init(filesDir: File) {
        val g = Guard(File(filesDir, "gpu_in_use"))
        guard = g
        val crashed = g.takeCrash() ?: return
        L.w("gpu", "the app stopped while the GPU was in use ($crashed): GPU option turned off")
        if (Prefs.gpuExperimental) Prefs.saveGpuExperimental(false)
        lastNote = "האפליקציה נסגרה בזמן שה-GPU עבד, ולכן ה-GPU כובה. אפשר להפעיל אותו שוב כאן."
    }

    fun <T> guarded(what: String, body: () -> T): T = guard?.around(what, body) ?: body()
}
