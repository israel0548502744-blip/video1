package com.vidzy.app

import com.vidzy.app.engine.WanSelfTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/** The known-answer check that stops an engine making noise (see WanSelfTest). */
class WanSelfTestTest {
    private val side = WanSelfTest.SIDE
    private val w = WanSelfTest.PRESET.width
    private val h = WanSelfTest.PRESET.height

    private fun ref(): WanSelfTest.Reference {
        val f = listOf(File("src/main/assets/${WanSelfTest.ASSET}"), File("app/src/main/assets/${WanSelfTest.ASSET}")).first { it.isFile }
        val b = f.readBytes()
        return WanSelfTest.Reference(b.size / (side * side * 3), b)
    }

    /** The reference frames blown up to 128×128 (what a working engine gives, near enough). */
    private fun expanded(r: WanSelfTest.Reference, jitter: Int = 0, seed: Long = 1): List<ByteArray> {
        val rnd = Random(seed)
        val per = side * side * 3
        return (0 until r.frames).map { f ->
            ByteArray(w * h * 3).also { out ->
                for (y in 0 until h) for (x in 0 until w) for (c in 0 until 3) {
                    val v = (r.pixels[f * per + ((y * side / h) * side + x * side / w) * 3 + c].toInt() and 0xFF) +
                        if (jitter > 0) rnd.nextInt(2 * jitter + 1) - jitter else 0
                    out[(y * w + x) * 3 + c] = v.coerceIn(0, 255).toByte()
                }
            }
        }
    }

    @Test fun referenceIsAPictureNotNoise() {
        val r = ref()
        assertEquals(5, r.frames)
        // Neighbouring pixels of a real picture are close; in noise they are as far apart as any two.
        var near = 0.0; var far = 0.0; var n = 0
        val per = side * side * 3
        for (f in 0 until r.frames) for (y in 0 until side) for (x in 0 until side - 1) for (c in 0 until 3) {
            val a = r.pixels[f * per + (y * side + x) * 3 + c].toInt() and 0xFF
            val b = r.pixels[f * per + (y * side + x + 1) * 3 + c].toInt() and 0xFF
            val o = r.pixels[f * per + (((y + side / 2) % side) * side + (x + side / 2) % side) * 3 + c].toInt() and 0xFF
            near += kotlin.math.abs(a - b); far += kotlin.math.abs(a - o); n++
        }
        assertTrue("neighbours ${near / n} vs far ${far / n}", near / n < 0.5 * far / n)
    }

    @Test fun workingEnginePasses() {
        val r = ref()
        val res = WanSelfTest.compare(r, expanded(r), w, h)
        assertTrue(res.summary(), res.ok)
        // Small differences (another CPU, rounding) still pass.
        assertTrue(WanSelfTest.compare(r, expanded(r, jitter = 6), w, h).ok)
    }

    @Test fun noiseFails() {
        val r = ref()
        val rnd = Random(3)
        val noise = (0 until r.frames).map { ByteArray(w * h * 3).also(rnd::nextBytes) }
        val res = WanSelfTest.compare(r, noise, w, h)
        assertFalse(res.summary(), res.ok)
    }

    @Test fun flatColourFails() {
        val r = ref()
        // The reference's own average colour: a small difference, but no picture at all.
        val flat = (0 until r.frames).map { ByteArray(w * h * 3) { i -> intArrayOf(152, 162, 166)[i % 3].toByte() } }
        val res = WanSelfTest.compare(r, flat, w, h)
        assertTrue(res.summary(), res.meanDiff < 20f)
        assertFalse(res.summary(), res.ok)
    }

    @Test fun blockySmearsFail() {
        val r = ref()
        val rnd = Random(9)
        // Big blocks of saturated colour, like the broken phone video.
        val smear = (0 until r.frames).map {
            val blocks = IntArray(16 * 3) { listOf(0, 255)[rnd.nextInt(2)] }
            ByteArray(w * h * 3) { i -> val p = i / 3; val b = ((p / w) / 32) * 4 + (p % w) / 32; blocks[b * 3 + i % 3].toByte() }
        }
        assertFalse(WanSelfTest.compare(r, smear, w, h).ok)
    }

    @Test fun missingFramesFail() {
        val r = ref()
        assertFalse(WanSelfTest.compare(r, expanded(r).take(2), w, h).ok)
    }

    @Test fun modesStartWithTheNormalEngineAndGetSafer() {
        val m = WanSelfTest.MODES
        assertEquals("default", m.first().id)
        assertEquals("", m.first().contextExtras)
        assertEquals(0, m.first().threads)
        assertEquals(m.size, m.map { it.id }.toSet().size)
        assertEquals(1, m.last().threads)
        assertTrue(m.last().contextExtras.contains("attn_type=s:off"))
        // Every option is a valid "key=t:value" item for the native layer.
        m.flatMap { it.contextExtras.split(';') }.filter { it.isNotEmpty() }
            .forEach { assertTrue(it, Regex("^[a-z_.]+=[bifsF]:.+$").matches(it)) }
        assertEquals(m[0], WanSelfTest.mode("no-such-mode"))
        assertEquals("t4", WanSelfTest.mode("t4").id)
    }

    @Test fun diagnosticModesCoverTheLowMemoryPaths() {
        val m = WanSelfTest.MODES.map { it.id }
        // In the order they are tried: cheap planning switches first, then the slower math changes.
        assertEquals(listOf("default", "nocache", "noprefetch", "nofit", "noflash", "t4", "t1"), m)
        val noprefetch = WanSelfTest.mode("noprefetch").contextExtras
        assertTrue(noprefetch.contains("disable_prefetch=b:1") && noprefetch.contains("disable_segmented_compute=b:1"))
        // Each later mode keeps the earlier switches, so the first mode that passes names what fixed it.
        for (id in listOf("nofit", "noflash", "t4", "t1")) {
            val e = WanSelfTest.mode(id).contextExtras
            assertTrue(id, e.contains("auto_fit=b:0") && e.contains("disable_prefetch=b:1"))
        }
        assertTrue(WanSelfTest.MODES.drop(1).all { it.noStepCache })
        assertFalse(WanSelfTest.MODES[0].noStepCache)
        // No key is given twice to the engine in one mode.
        for (mode in WanSelfTest.MODES) {
            val keys = mode.contextExtras.split(';').filter { it.isNotEmpty() }.map { it.substringBefore('=') }
            assertEquals(mode.id, keys.size, keys.toSet().size)
        }
    }

    @Test fun stepCacheIsDroppedOnlyWhenTheModeSaysSo() {
        val preset = "cache.mode=s:spectrum;sample.sigmas=F:0.9,0.5,0"
        assertEquals(preset, WanSelfTest.generationExtras(preset, WanSelfTest.mode("default")))
        assertEquals("sample.sigmas=F:0.9,0.5,0", WanSelfTest.generationExtras(preset, WanSelfTest.mode("nocache")))
        assertEquals("", WanSelfTest.generationExtras("cache.mode=s:spectrum", WanSelfTest.mode("t1")))
        assertEquals("", WanSelfTest.generationExtras("", WanSelfTest.mode("default")))
        val extra = WanSelfTest.Mode("x", "x", "", 0, generationExtras = "cache.mode=s:easycache", noStepCache = true)
        // The mode's own options come after the preset's, and are not dropped by its own switch.
        assertEquals("sample.sigmas=F:0.9,0.5,0;cache.mode=s:easycache", WanSelfTest.generationExtras(preset, extra))
    }
}
