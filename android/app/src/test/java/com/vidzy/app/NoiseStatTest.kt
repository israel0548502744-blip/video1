package com.vidzy.app

import com.vidzy.app.engine.NoiseStat
import com.vidzy.app.engine.WanEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.exp
import kotlin.math.sin

/** The live preview's noise figure (NoiseStat) on synthetic noise and smooth pictures. */
class NoiseStatTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun noise(w: Int, h: Int, seed: Long, color: Boolean = true): IntArray {
        val r = Random(seed)
        return IntArray(w * h) { if (color) rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256)) else r.nextInt(256).let { v -> rgb(v, v, v) } }
    }

    /** A blob on a gradient (like a blurry subject on a sky), plus a little noise. */
    private fun smooth(w: Int, h: Int, jitter: Int = 0, seed: Long = 1): IntArray {
        val r = Random(seed)
        return IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val dx = (x - w * 0.6) / (w * 0.2); val dy = (y - h * 0.5) / (h * 0.25)
            val blob = 160 * exp(-(dx * dx + dy * dy))
            val v = (40 + 60.0 * y / h + blob).toInt() + if (jitter > 0) r.nextInt(2 * jitter + 1) - jitter else 0
            rgb(v + 20, v, v - 10)
        }
    }

    @Test fun pureNoiseIsNoise() {
        for (seed in 1L..5L) for ((w, h) in listOf(32 to 32, 52 to 30, 30 to 52)) {
            val s = NoiseStat.of(noise(w, h, seed), w, h)
            assertTrue("hf ${s.hf} for ${w}x$h", s.hf in 0.85f..1.15f)
            assertTrue(s.looksLikeNoise)
            s.bands.forEach { assertTrue("band $it", it > 0.75f) }
        }
        assertTrue(NoiseStat.of(noise(32, 32, 9, color = false), 32, 32).looksLikeNoise)
    }

    @Test fun smoothPicturesAreNotNoise() {
        for ((w, h) in listOf(32 to 32, 52 to 30)) {
            val clean = NoiseStat.of(smooth(w, h), w, h)
            assertTrue("hf ${clean.hf}", clean.hf < 0.1f)
            assertFalse(clean.looksLikeNoise)
            // A picture with some grain is still far from the noise line.
            val grainy = NoiseStat.of(smooth(w, h, jitter = 8), w, h)
            assertTrue("hf ${grainy.hf}", grainy.hf < 0.5f)
            assertFalse(grainy.looksLikeNoise)
        }
        // Stripes and texture (sines) are detail, not noise.
        val tex = IntArray(32 * 32) { i -> val x = i % 32; val y = i / 32; (128 + 60 * sin(x / 2.5) + 40 * sin(y / 4.0)).toInt().let { rgb(it, it, it) } }
        assertFalse(NoiseStat.of(tex, 32, 32).looksLikeNoise)
    }

    @Test fun flatFrameIsNotNoise() {
        val s = NoiseStat.of(IntArray(32 * 32) { rgb(90, 90, 90) }, 32, 32)
        assertEquals(0f, s.hf, 0f)
        assertFalse(s.looksLikeNoise)
        // Faint noise on a flat frame: below MIN_STD, so not flagged.
        val r = Random(3)
        assertFalse(NoiseStat.of(IntArray(32 * 32) { (90 + r.nextInt(5) - 2).let { v -> rgb(v, v, v) } }, 32, 32).looksLikeNoise)
    }

    @Test fun bandsShowANoisyHalf() {
        val w = 32; val h = 32
        val a = smooth(w, h); val n = noise(w, h, 4)
        val half = IntArray(w * h) { i -> if (i % w >= w / 2) n[i] else a[i] }
        val s = NoiseStat.of(half, w, h)
        assertTrue(s.bands[0] < 0.2f && s.bands[1] < 0.2f)
        assertTrue(s.bands[2] > 0.75f && s.bands[3] > 0.75f)
    }

    @Test fun warnsOnlyFromHalfway() {
        val s = NoiseStat.of(noise(32, 32, 2), 32, 32)
        assertFalse(NoiseStat.warn(4, 10, s))
        assertTrue(NoiseStat.warn(5, 10, s))
        assertTrue(NoiseStat.warn(10, 10, s))
        assertFalse(NoiseStat.warn(10, 10, NoiseStat.of(smooth(32, 32), 32, 32)))
        assertFalse(NoiseStat.warn(1, 0, s))
    }

    /**
     * Real previews from the JNI bridge (host x86 build, Wan 2.1 1.3B Q8_0, 256×256, 17 frames, 10 steps,
     * seed 42, "a red car on green grass under a blue sky"): steps 3 and 10, 32×32, big-endian ARGB ints.
     */
    @Test fun realWanPreviewsAreNotNoise() {
        for (name in listOf("wan21_step3", "wan21_step10")) {
            val bytes = javaClass.classLoader!!.getResourceAsStream("preview/$name.argb")!!.use { it.readBytes() }
            val px = java.nio.ByteBuffer.wrap(bytes).asIntBuffer().let { b -> IntArray(b.remaining()).also { b.get(it) } }
            assertEquals(32 * 32, px.size)
            val s = NoiseStat.of(px, 32, 32)
            assertTrue("$name: ${s.summary()}", s.hf < 0.3f)
            assertFalse(s.looksLikeNoise)
        }
    }

    @Test fun previewInterval() {
        assertEquals(1, WanEngine.previewInterval(4))
        assertEquals(1, WanEngine.previewInterval(10))
        assertEquals(2, WanEngine.previewInterval(20))
        assertEquals(1, WanEngine.previewInterval(0))
    }
}
