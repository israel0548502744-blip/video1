package com.vidzy.app

import com.vidzy.app.engine.EditEngine
import com.vidzy.app.engine.EditMath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** InstructPix2Pix's sampler. Reference numbers: tools/ltx/reference.py (k-diffusion's formulas). */
class EditTest {
    @Test fun noiseLevels() {
        assertEquals(0.029167, EditMath.trainSigmas.first(), 1e-6); assertEquals(14.614641, EditMath.trainSigmas.last(), 1e-5)
        val want = doubleArrayOf(14.61464, 9.10293, 5.47839, 3.1686, 1.74942, 0.91407, 0.44692, 0.2014, 0.08191, 0.02917, 0.0)
        assertArrayEquals(want, EditMath.karras(10), 1e-5)
    }

    @Test fun timesteps() {
        val want = floatArrayOf(999f, 916.284f, 815.045f, 687.153f, 523.198f, 327.146f, 145.938f, 40.856f, 6.732f, 0f)
        val s = EditMath.karras(10)
        for (i in want.indices) assertEquals("step $i", want[i], EditMath.timestep(s[i]), 2e-3f)
        assertEquals(999f, EditMath.timestep(99.0), 0f); assertEquals(0f, EditMath.timestep(0.001), 0f)
    }

    @Test fun samplerMatchesTheReference() {
        val s = EditMath.karras(10)
        val solver = EditMath.Dpmpp2M(s)
        val target = floatArrayOf(0.3f, -0.1f, 0.8f)
        var x = FloatArray(3) { (floatArrayOf(1f, -2f, 0.5f)[it] * s[0]).toFloat() }
        for (i in 0 until 10) {
            val eps = FloatArray(3) { ((x[it] - (target[it] + 0.1 * x[it] / (1 + s[i]))) / s[i]).toFloat() }
            x = solver.step(i, x, eps)
        }
        assertArrayEquals(floatArrayOf(0.335809f, -0.118345f, 0.88716f), x, 2e-4f)
    }

    @Test fun guidance() {
        val u = floatArrayOf(1f); val i = floatArrayOf(2f); val f = floatArrayOf(4f)
        assertEquals(1f + 1.5f * 1f + 7.5f * 2f, EditMath.guide(u, i, f, 7.5f, 1.5f)[0], 1e-6f)
        assertEquals(4f, EditMath.guide(u, i, f, 1f, 1f)[0], 1e-6f)   // no guidance: the full answer
        assertTrue(EditMath.hasBadValues(floatArrayOf(1f, Float.NaN))); assertFalse(EditMath.hasBadValues(floatArrayOf(1f)))
    }

    /** A stand-in UNet that knows the edited picture: ten steps must land on it, with the inputs as the model card says. */
    @Test fun wholeEditLandsOnTheTarget() {
        val n = 64; val pic = FloatArray(n) { it / 64f }; val target = FloatArray(n) { 1f - it / 32f }
        val calls = ArrayList<Pair<Boolean, Boolean>>()
        val train = EditMath.trainSigmas
        val out = EditMath.sample(pic, 7, 1.5f) { inp, t, words ->
            assertEquals(2 * n, inp.size)
            val withPicture = inp[n + 5] == pic[5]; calls += withPicture to words
            val lo = t.toInt().coerceAtMost(998)
            val sigma = Math.exp(Math.log(train[lo]) + (t - lo) * (Math.log(train[lo + 1]) - Math.log(train[lo])))
            FloatArray(n) { ((inp[it] * Math.sqrt(sigma * sigma + 1) - target[it]) / sigma).toFloat() }
        }
        assertArrayEquals(target, out, 2e-3f)
        assertEquals(listOf(true to true, true to false, false to false), calls.take(3)); assertEquals(30, calls.size)
        try { EditMath.sample(pic, 7, 1.5f) { inp, _, _ -> FloatArray(inp.size / 2) { Float.NaN } }; org.junit.Assert.fail() } catch (e: IllegalStateException) {}
    }

    @Test fun picturesFitWithoutCutting() {
        assertArrayEquals(intArrayOf(0, 64, 512, 384), EditEngine.fit(4000, 3000))
        assertArrayEquals(intArrayOf(112, 0, 288, 512), EditEngine.fit(1080, 1920))
        assertArrayEquals(intArrayOf(0, 0, 512, 512), EditEngine.fit(100, 100))
        assertEquals(1, EditEngine.fit(10_000, 2)[3])
    }
}
