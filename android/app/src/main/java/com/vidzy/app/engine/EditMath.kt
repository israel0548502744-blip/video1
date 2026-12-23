package com.vidzy.app.engine

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Sampling for InstructPix2Pix (Stable Diffusion 1.5 family): Karras noise levels, the DPM-Solver++
 * (2M) sampler and the model's double guidance. Written from the papers (Karras et al. 2022,
 * Lu et al. 2022, Brooks et al. 2023). Pure Kotlin, tested against k-diffusion's numbers
 * (tools/ltx/reference.py).
 */
object EditMath {
    const val SIZE = 512
    const val LATENT = 4 * 64 * 64
    const val VAE_SCALE = 0.18215f
    const val STEPS = 10
    /** How closely to follow the words, and how closely to keep the picture (model card's defaults). */
    const val TEXT_GUIDANCE = 7.5f
    const val IMAGE_GUIDANCE = 1.5f

    /** Noise level of each of the 1000 training steps: SD's scaled-linear schedule. */
    val trainSigmas: DoubleArray by lazy {
        val a = sqrt(0.00085); val b = sqrt(0.012)
        var prod = 1.0
        DoubleArray(1000) { i ->
            val beta = (a + (b - a) * i / 999.0).pow(2)
            prod *= 1 - beta
            sqrt((1 - prod) / prod)
        }
    }

    /** [steps] Karras levels from the highest to the lowest, then 0. */
    fun karras(steps: Int, rho: Double = 7.0): DoubleArray {
        require(steps >= 2)
        val hi = trainSigmas.last().pow(1 / rho); val lo = trainSigmas.first().pow(1 / rho)
        return DoubleArray(steps + 1) { if (it == steps) 0.0 else (hi + it.toDouble() / (steps - 1) * (lo - hi)).pow(rho) }
    }

    /** The (fractional) training step whose noise level is [sigma], what the UNet's timestep input wants. */
    fun timestep(sigma: Double): Float {
        val t = trainSigmas
        val l = ln(sigma)
        var i = t.indexOfFirst { it >= sigma }
        if (i == -1) return 999f
        if (i == 0) return 0f
        i--
        val a = ln(t[i]); val b = ln(t[i + 1])
        return (i + (l - a) / (b - a)).toFloat()
    }

    /** The UNet's three answers into one: keep the picture ([image]) and follow the words ([text]). */
    fun guide(uncond: FloatArray, onlyImage: FloatArray, full: FloatArray, text: Float, image: Float) =
        FloatArray(full.size) { uncond[it] + image * (onlyImage[it] - uncond[it]) + text * (full[it] - onlyImage[it]) }

    /** DPM-Solver++ (2M): remembers the previous step's clean estimate. */
    class Dpmpp2M(private val sigmas: DoubleArray) {
        private var old: FloatArray? = null

        /** Moves [x] from level i to i+1 given the noise prediction [eps]. */
        fun step(i: Int, x: FloatArray, eps: FloatArray): FloatArray {
            val s = sigmas[i]; val next = sigmas[i + 1]
            val clean = FloatArray(x.size) { (x[it] - s * eps[it]).toFloat() }
            val o = old
            old = clean
            if (next == 0.0) return clean
            val h = ln(s) - ln(next)
            val ratio = (next / s).toFloat(); val k = (1 - exp(-h)).toFloat()
            if (o == null) return FloatArray(x.size) { ratio * x[it] + k * clean[it] }
            val r = (ln(sigmas[i - 1]) - ln(s)) / h
            val c1 = (1 + 1 / (2 * r)).toFloat(); val c0 = (1 / (2 * r)).toFloat()
            return FloatArray(x.size) { ratio * x[it] + k * (c1 * clean[it] - c0 * o[it]) }
        }
    }

    /**
     * The whole edit in latents. [unet] gets the scaled 8-channel input (the edit so far, then the
     * picture) and the training step, plus which words to use, and returns the predicted noise.
     * [step] wraps each step (timing, heat, cancel).
     */
    fun sample(picture: FloatArray, seed: Long, keepPicture: Float, steps: Int = STEPS,
               step: (Int, () -> FloatArray) -> FloatArray = { _, body -> body() },
               unet: (input: FloatArray, t: Float, words: Boolean) -> FloatArray): FloatArray {
        val sigmas = karras(steps)
        val solver = Dpmpp2M(sigmas)
        val rng = java.util.Random(seed)
        val n = picture.size
        var x = FloatArray(n) { (rng.nextGaussian() * sigmas[0]).toFloat() }
        val none = FloatArray(n)
        for (i in 0 until steps) {
            val now = x
            x = step(i) {
                val k = (1 / sqrt(sigmas[i] * sigmas[i] + 1)).toFloat()
                val t = timestep(sigmas[i])
                fun eps(pic: FloatArray, words: Boolean): FloatArray {
                    val inp = FloatArray(2 * n)
                    for (j in 0 until n) inp[j] = now[j] * k
                    System.arraycopy(pic, 0, inp, n, n)
                    return unet(inp, t, words)
                }
                val full = eps(picture, true); val only = eps(picture, false); val free = eps(none, false)
                solver.step(i, now, guide(free, only, full, TEXT_GUIDANCE, keepPicture))
            }
            if (hasBadValues(x)) throw IllegalStateException("העריכה נעצרה בצעד ${i + 1}: ה-NPU החזיר ערכים לא תקינים. הפרטים בדוח")
        }
        return x
    }

    fun hasBadValues(a: FloatArray) = a.any { it.isNaN() || it.isInfinite() }
}
