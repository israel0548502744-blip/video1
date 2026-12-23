package com.vidzy.app.engine

import com.vidzy.app.log.L

/**
 * LTX-Video's text encoder: T5-XXL (4-bit GGUF) on the CPU through stable-diffusion.cpp's T5
 * (cpp/vidzy_t5.cpp, in libvidzy_sd.so). The 2.9 GB of weights are mapped for the one call and
 * let go before the NPU graphs load.
 */
object T5Native {
    @JvmStatic private external fun encode(path: String, text: String, maxLen: Int, pad: Boolean, threads: Int, info: IntArray): FloatArray?
    @JvmStatic private external fun lastError(): String

    /** [hidden]: [rows, 4096]. [real]: how many rows are words of the prompt; the rest are padding. */
    class Encoded(val hidden: FloatArray, val rows: Int, val real: Int, val dim: Int)

    fun encode(path: String, text: String, maxLen: Int, pad: Boolean, threads: Int): Encoded {
        if (!SdNative.loaded) throw IllegalStateException("המנוע של מקודד הטקסט לא נטען בגרסה הזאת של האפליקציה")
        val info = IntArray(3)
        val h = try { encode(path, text, maxLen, pad, threads, info) }
            catch (e: UnsatisfiedLinkError) { throw IllegalStateException("הגרסה הזאת של האפליקציה נבנתה בלי מקודד הטקסט T5") }
            ?: throw IllegalStateException("מקודד הטקסט T5 נכשל: ${lastError().take(200)}")
        L.d("ltx", "t5: ${info[1]} tokens, ${info[0]}x${info[2]}")
        return Encoded(h, info[0], info[1], info[2])
    }
}
