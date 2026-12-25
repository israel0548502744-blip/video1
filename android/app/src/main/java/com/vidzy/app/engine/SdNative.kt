package com.vidzy.app.engine

import com.vidzy.app.Prefs
import com.vidzy.app.log.L

/** Progress from the native engine: stage is "loading", "sampling", "decode", ... */
fun interface SdProgress {
    fun onProgress(stage: String, detail: String, completed: Long, total: Long, stepSeconds: Float)
}

/**
 * A rough live preview from the native engine: the middle frame of the predicted final video as ARGB
 * ints ([width]·[height], latent resolution: 1/8 of the video's size for Wan 2.1), made by the engine's
 * latent-to-RGB projection without a decoder. Called on the sampling thread: keep it short.
 */
fun interface SdPreview {
    fun onPreview(step: Int, total: Int, width: Int, height: Int, frame: Int, frames: Int, argb: IntArray)
}

/**
 * stable-diffusion.cpp (MIT) through JNI: Wan video generation on the CPU, or, as an experimental
 * option, with the video model on the GPU (see [Gpu]).
 * One context holds the model paths; components load on the first generation.
 */
object SdNative {
    /** Whether the GPU option was on when the engine loaded: the engine looks for devices once. */
    @Volatile var gpuAllowedAtLoad = false; private set

    val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("vidzy_sd"); true }
            .onFailure { L.e("wan", "native library failed to load: ${it.message}", it) }
            .getOrDefault(false)
            .also { ok ->
                if (ok) {
                    gpuAllowedAtLoad = Prefs.gpuExperimental
                    runCatching { setGpuAllowed(gpuAllowedAtLoad) }.onFailure { L.e("gpu", "setGpuAllowed failed", it) }
                }
            }
    }

    /** True when this build has the GPU (OpenCL) backend in it. */
    fun hasGpu(): Boolean = loaded && runCatching { hasGpuBackend() }.getOrDefault(false)

    @JvmStatic external fun setGpuAllowed(allowed: Boolean)
    @JvmStatic external fun hasGpuBackend(): Boolean
    /** How the OpenCL driver was opened, or why not. */
    @JvmStatic external fun gpuStatus(): String
    /** The engine's devices, "name<TAB>description" per line. Lists them (once per process) if needed. */
    @JvmStatic external fun devices(): String

    /**
     * [extras]: more engine options as "key=t:value;..." (t = b bool, i int, f float, s string,
     * F comma-separated floats),
     * passed to stable-diffusion.cpp as they are, e.g. "conditioning_cache_size=i:4".
     */
    @JvmStatic external fun create(diffusion: String, t5: String, vae: String?, tae: String?, threads: Int, runOnce: Boolean,
                                   mmap: Boolean, extras: String): Long
    @JvmStatic external fun free(handle: Long)
    @JvmStatic external fun cancel(handle: Long)
    @JvmStatic external fun lastError(): String
    /**
     * One RGB array (width·height·3) per frame, or null (see [lastError]).
     * [latentPath]: when not null, the final latent (before the decoder) is also saved there as a NumPy
     * .npy file. If that cannot be done the video is still made the usual way, and [lastError] says why.
     * [previewInterval] > 0 with a [preview]: a rough preview every that many sampling steps (at most one a second).
     */
    @JvmStatic external fun generate(handle: Long, prompt: String, negative: String, width: Int, height: Int, frames: Int,
                                     steps: Int, cfg: Float, flowShift: Float, seed: Long, method: String,
                                     extras: String, latentPath: String?, listener: SdProgress?,
                                     previewInterval: Int, preview: SdPreview?): Array<ByteArray>?

    /** Called from native code for every engine log line at info level and above. */
    @JvmStatic fun onNativeLog(level: Int, text: String) {
        val t = text.trimEnd()
        if (t.isEmpty() || t.startsWith("  |")) return  // console progress bars
        // With the GPU option off, ggml's OpenCL backend finds no platform and says so as an error:
        // expected, so not shown as one.
        if (!gpuAllowedAtLoad && t.startsWith("ggml_opencl")) { L.d("sdcpp", t); return }
        when (level) { 4 -> L.e("sdcpp", t); 3 -> L.w("sdcpp", t); else -> L.d("sdcpp", t) }
    }
}
