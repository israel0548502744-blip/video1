package com.vidzy.app.engine

import java.util.Locale
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin

/**
 * Sampling schedules for step-distilled Wan models (no CFG, 1 to 4 model passes per video).
 *
 * rCM (NVlabs/rcm, "Large Scale Diffusion Distillation via Score-Regularized Continuous-Time
 * Consistency") trains Wan 2.1 in TrigFlow time. Its reference sampler
 * (rcm/inference/wan2pt1_t2v_rcm_infer.py) picks the times [atan(sigmaMax), 1.5, 1.4, 1.0, 0],
 * maps each one to rectified-flow time with t = sin(a) / (cos(a) + sin(a)), and then steps
 * x = (1 - t_next) * (x - t * v) + t_next * noise. That is exactly stable-diffusion.cpp's
 * "lcm" sampler on a flow model with these values as explicit sigmas, so no C++ sampler is needed.
 */
object FewStep {
    /** The reference script's middle times "for better visual quality" (TrigFlow radians). */
    private val RCM_MID = listOf(1.5, 1.4, 1.0)
    const val RCM_SIGMA_MAX = 80.0

    /** Rectified-flow sigmas for an rCM model, [steps] + 1 values ending in 0. */
    fun rcmSigmas(steps: Int, sigmaMax: Double = RCM_SIGMA_MAX): List<Float> {
        require(steps in 1..4) { "rCM is trained for 1 to 4 steps, got $steps" }
        val trig = listOf(atan(sigmaMax)) + RCM_MID.take(steps - 1) + 0.0
        return trig.map { a -> (sin(a) / (cos(a) + sin(a))).toFloat() }
    }

    /**
     * FastWan 2.2 TI2V 5B (FastVideo, DMD-distilled): 3 steps at its trained timesteps 1000, 757, 522.
     * stable-diffusion.cpp's documented preset (docs/models/wan.md at the pinned commit): lcm, cfg 1,
     * sigmas 1, 0.757, 0.522, 0.
     */
    val FASTWAN_SIGMAS = listOf(1f, 0.757f, 0.522f, 0f)

    /** The engine option that sets explicit sigmas (parsed by the native "F" type). */
    fun sigmasOption(sigmas: List<Float>): String {
        require(sigmas.size >= 2 && sigmas.last() == 0f) { "sigmas must end in 0" }
        require(sigmas.zipWithNext().all { (a, b) -> a > b }) { "sigmas must strictly decrease" }
        return "sample.sigmas=F:" + sigmas.joinToString(",") { String.format(Locale.ROOT, "%.5f", it) }
    }
}
