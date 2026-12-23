package com.vidzy.app

import com.vidzy.app.engine.LivePreview
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.NoiseCheck
import com.vidzy.app.engine.WanSelfTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Random

/** The live preview's logic and the noise check. The native side was run on a server (see the report). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LivePreviewTest {
    private val w = 128
    private val h = 128

    @Before fun start() { LivePreview.begin(true) }
    @After fun stop() { LivePreview.end() }

    /** A frame of the self-test reference (real Wan output), blown up to 128×128. */
    private fun fox(): ByteArray {
        val f = listOf(File("src/main/assets/${WanSelfTest.ASSET}"), File("app/src/main/assets/${WanSelfTest.ASSET}")).first { it.isFile }
        val b = f.readBytes(); val n = WanSelfTest.SIDE
        return ByteArray(w * h * 3) { i -> val p = i / 3; b[((p / w * n / h) * n + (p % w) * n / w) * 3 + i % 3] }
    }
    private fun white(seed: Long) = ByteArray(w * h * 3).also { Random(seed).nextBytes(it) }
    /** Fine grey texture: unlike neighbours, but no colour (gravel, grass, stars). */
    private fun gravel(): ByteArray { val r = Random(5); val g = ByteArray(w * h).also(r::nextBytes); return ByteArray(w * h * 3) { g[it / 3] } }

    @Test fun realPictureIsNotNoise() {
        val s = NoiseCheck.score(fox(), w, h)
        assertFalse(s.summary(), s.bad)
        assertTrue(s.summary(), s.neighbours > 0.7f)
    }
    @Test fun colouredNoiseIsNoise() = (1L..5L).forEach { val s = NoiseCheck.score(white(it), w, h); assertTrue(s.summary(), s.noisy) }
    /** Frames of the real engine with random weights, decoded by the real tiny decoder (2026-12-23,
     *  5 at 256×256 and 5 at 416×240, each averaged to 32×32): soft coloured blobs, not white noise. */
    @Test fun engineNoiseIsNoise() {
        val b = javaClass.classLoader!!.getResourceAsStream("engine_noise_32.bin")!!.use { it.readBytes() }
        val per = 32 * 32 * 3
        assertEquals(10, b.size / per)
        for (f in 0 until 10) { val s = NoiseCheck.score(b.copyOfRange(f * per, (f + 1) * per), 32, 32); assertTrue("frame $f: ${s.summary()}", s.noisy) }
    }
    @Test fun greyTextureIsNotNoise() { val s = NoiseCheck.score(gravel(), w, h); assertFalse(s.summary(), s.bad) }
    @Test fun oneFlatColourIsBlank() {
        val s = NoiseCheck.score(ByteArray(w * h * 3), w, h)
        assertTrue(s.blank); assertTrue(s.bad); assertFalse(s.noisy)
    }

    private fun clip(vararg f: ByteArray) = f.fold(ByteArray(0)) { a, b -> a + b }

    @Test fun showsTheClipAndItsStep() {
        LivePreview.listener("t").onPreview(clip(fox(), fox(), fox()), w, h, 3, 2, 10)
        val c = LivePreview.clip!!
        assertEquals(3, c.frames.size)
        assertEquals(w, c.frames[0].width); assertEquals(h, c.frames[0].height)
        assertTrue(c.caption, "2" in c.caption && "10" in c.caption)
        val b = fox(); val px = c.frames[1].getPixel(5, 7); val o = (7 * w + 5) * 3
        assertEquals(b[o].toInt() and 0xFF, px shr 16 and 0xFF)
        assertEquals(b[o + 2].toInt() and 0xFF, px and 0xFF)
        assertFalse(LivePreview.noise)
    }

    @Test fun warnsOnTheSecondNoisyPreviewOnly() {
        val l = LivePreview.listener("t")
        l.onPreview(white(1), w, h, 1, 2, 10); assertFalse(LivePreview.noise)
        l.onPreview(white(2), w, h, 1, 4, 10); assertTrue(LivePreview.noise)
        l.onPreview(fox(), w, h, 1, 6, 10); assertFalse("a clear picture takes the warning back", LivePreview.noise)
    }
    @Test fun goingOnSilencesTheWarningForThisRunOnly() {
        val l = LivePreview.listener("t")
        for (s in 1..2) l.onPreview(white(s.toLong()), w, h, 1, s, 10)
        LivePreview.goOn(); assertFalse(LivePreview.noise)
        l.onPreview(white(3), w, h, 1, 3, 10); assertFalse(LivePreview.noise)
        LivePreview.end(); LivePreview.begin(true)
        val next = LivePreview.listener("t2")
        for (s in 1..2) next.onPreview(white(s.toLong()), w, h, 1, s, 10)
        assertTrue(LivePreview.noise)
    }
    @Test fun noWarningOnTheLastStep() {
        val l = LivePreview.listener("t")
        l.onPreview(white(1), w, h, 1, 1, 2); l.onPreview(white(2), w, h, 1, 2, 2)
        assertFalse(LivePreview.noise)
    }
    @Test fun offInBenchmarksAndAfterTheRun() {
        LivePreview.begin(false)
        LivePreview.listener("t").onPreview(fox(), w, h, 1, 1, 10)
        LivePreview.still(android.graphics.Bitmap.createBitmap(64, 32, android.graphics.Bitmap.Config.ARGB_8888), "x")
        assertNull(LivePreview.clip)
        LivePreview.begin(true); LivePreview.listener("t").onPreview(fox(), w, h, 1, 1, 10); assertNotNull(LivePreview.clip)
        LivePreview.end(); assertNull(LivePreview.clip)
    }
    @Test fun badDataNeverThrows() {
        LivePreview.listener("t").onPreview(ByteArray(10), w, h, 3, 1, 10)
        assertNull(LivePreview.clip)
    }
    @Test fun stillIsASmallCopy() {
        val big = android.graphics.Bitmap.createBitmap(1024, 640, android.graphics.Bitmap.Config.ARGB_8888)
        LivePreview.still(big, "ראשונה"); big.recycle()
        val b = LivePreview.clip!!.frames.single()
        assertFalse(b.isRecycled); assertEquals(512, b.width); assertEquals(320, b.height)
        val small = android.graphics.Bitmap.createBitmap(512, 320, android.graphics.Bitmap.Config.ARGB_8888)
        LivePreview.still(small, "ראשונה"); small.recycle()
        assertFalse(LivePreview.clip!!.frames.single().isRecycled)
    }
    @Test fun aFewPreviewsPerRun() {
        assertEquals(1, LivePreview.intervalFor(2)); assertEquals(1, LivePreview.intervalFor(4))
        assertEquals(2, LivePreview.intervalFor(10)); assertEquals(4, LivePreview.intervalFor(20))
        // Two previews fit before the last step in every normal preset, so the warning can come in time.
        for (p in listOf(Models.WAN21, Models.WAN22_5B).flatMap { it.presets }) assertTrue(p.id, 2 * LivePreview.intervalFor(p.steps) < p.steps)
    }
}
