package com.vidzy.app.engine

import com.vidzy.app.log.L

/** Progress from the native engine: stage is "loading", "sampling", "decode", ... */
fun interface SdProgress {
    fun onProgress(stage: String, detail: String, completed: Long, total: Long, stepSeconds: Float)
}

/**
 * stable-diffusion.cpp (MIT) through JNI: Wan video generation on the CPU.
 * One context holds the model paths; components load on the first generation.
 */
object SdNative {
    val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("vidzy_sd"); true }
            .onFailure { L.e("wan", "native library failed to load: ${it.message}", it) }
            .getOrDefault(false)
    }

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
    /** One RGB array (width·height·3) per frame, or null (see [lastError]). */
    @JvmStatic external fun generate(handle: Long, prompt: String, negative: String, width: Int, height: Int, frames: Int,
                                     steps: Int, cfg: Float, flowShift: Float, seed: Long, method: String,
                                     extras: String, listener: SdProgress?): Array<ByteArray>?

    /** Called from native code for every engine log line at info level and above. */
    @JvmStatic fun onNativeLog(level: Int, text: String) {
        val t = text.trimEnd()
        if (t.isEmpty() || t.startsWith("  |")) return  // console progress bars
        when (level) { 4 -> L.e("sdcpp", t); 3 -> L.w("sdcpp", t); else -> L.d("sdcpp", t) }
    }
}
