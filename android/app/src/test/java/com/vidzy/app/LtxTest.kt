package com.vidzy.app

import com.vidzy.app.engine.DType
import com.vidzy.app.engine.IoSpec
import com.vidzy.app.engine.LtxBind
import com.vidzy.app.engine.LtxBind.Role
import com.vidzy.app.engine.LtxBind.Source
import com.vidzy.app.engine.LtxEngine
import com.vidzy.app.engine.LtxMath
import com.vidzy.app.engine.LtxShape
import com.vidzy.app.engine.NewModels
import com.vidzy.app.engine.Pixels
import com.vidzy.app.engine.QnnVersion
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

/** LTX-Video's math, wiring and version check. Reference numbers: tools/ltx/reference.py.
 *  Robolectric: the statistics file is read with Android's org.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LtxTest {
    private val short = LtxShape(768, 512, 25)
    private val long = LtxShape(512, 320, 121, vaeFrames = 25)
    private fun io(n: String, vararg d: Long) = IoSpec(n, DType.FLOAT32, d, null, null)

    @Test fun shapes() {
        assertEquals(listOf(4, 16, 24, 1536), listOf(short.latT, short.latH, short.latW, short.tokens))
        assertEquals(listOf(16, 10, 16, 2560, 4), listOf(long.latT, long.latH, long.latW, long.tokens, long.vaeLatT))
        for (bad in listOf<() -> LtxShape>({ LtxShape(770, 512, 25) }, { LtxShape(768, 512, 24) }, { LtxShape(768, 512, 25, 33) }))
            try { bad(); fail() } catch (e: IllegalArgumentException) {}
    }

    @Test fun ropeMatchesTheReference() {
        val (c, s) = LtxMath.rope(short, 24f)
        assertEquals(1536 * 2048, c.size)
        val at = intArrayOf(0, 1, 2, 3, 4, 6, 8, 101, 1000, 1025, 2046, 2047)
        val cos = floatArrayOf(1f, 1f, 0.058871f, 0.058871f, 0.24298f, 0.33689f, 0.017388f, -0.456109f, 0.898234f, 0.83147f, 0.707107f, 0.707107f)
        val sin = floatArrayOf(0f, 0f, -0.998266f, -0.998266f, -0.970031f, -0.941544f, -0.999849f, -0.889924f, 0.439517f, -0.55557f, -0.707107f, -0.707107f)
        val n = 895
        // At high frequencies the angle is up to ~15,700 rad and the coordinates are float32.
        for (i in at.indices) { assertEquals("cos ${at[i]}", cos[i], c[n * 2048 + at[i]], 2e-3f); assertEquals("sin ${at[i]}", sin[i], s[n * 2048 + at[i]], 2e-3f) }
        assertEquals(-99240.33, c.sumOf { it.toDouble() }, 30.0)
        assertEquals(-161250.59, s.sumOf { it.toDouble() }, 30.0)
        val (ch, sh) = LtxMath.rope(short, 24f, half = true)
        for (k in 0 until 1024) { assertEquals(c[n * 2048 + 2 * k], ch[n * 1024 + k], 0f); assertEquals(s[n * 2048 + 2 * k + 1], sh[n * 1024 + k], 0f) }
    }

    @Test fun coordsStartWithOneFrame() {
        val c = LtxMath.coords(short, 24f); val n = short.tokens; val f = short.frameTokens
        assertEquals(0f, c[0], 0f); assertEquals(1f / 24, c[f], 1e-7f); assertEquals(17f / 24, c[3 * f], 1e-7f)
        assertEquals(480f, c[n + f - 1], 0f); assertEquals(736f, c[2 * n + f - 1], 0f)
    }

    @Test fun timestepsKeepThePictureClean() {
        val f = short.frameTokens
        assertArrayEquals(floatArrayOf(725f), LtxMath.timesteps(0.725f, 1000f, short, 0, 1), 1e-3f)
        val per = LtxMath.timesteps(0.5f, 1f, short, f, short.tokens)
        assertEquals(0f, per[f - 1], 0f); assertEquals(0.5f, per[f], 0f)
        assertArrayEquals(floatArrayOf(0f, 500f, 500f, 500f), LtxMath.timesteps(0.5f, 1000f, short, f, 4), 0f)
        try { LtxMath.timesteps(0.5f, 1f, short, f, 1); fail() } catch (e: IllegalArgumentException) {}
    }

    /** With a perfect model (v = noise − video) the 8 Euler steps end exactly on the video. */
    @Test fun samplingRecoversTheVideo() {
        val rng = Random(3)
        val video = LtxMath.noise(rng, 4096); val noise = LtxMath.noise(rng, 4096)
        var x = noise.copyOf()
        val v = FloatArray(4096) { noise[it] - video[it] }
        for (k in 0 until LtxMath.SIGMAS.size - 1) x = LtxMath.euler(x, v, LtxMath.SIGMAS[k], LtxMath.SIGMAS[k + 1])
        assertArrayEquals(video, x, 1e-4f)
        assertEquals(9, LtxMath.SIGMAS.size)
        for (k in 1 until 9) assertTrue(LtxMath.SIGMAS[k] < LtxMath.SIGMAS[k - 1])
    }

    @Test fun firstStepCheckTellsNoiseFromAnAnswer() {
        val rng = Random(5)
        val noise = LtxMath.noise(rng, 50_000); val video = LtxMath.noise(rng, 50_000)
        val good = LtxMath.correlation(FloatArray(50_000) { noise[it] - video[it] }, noise)
        assertTrue("$good", good > 0.6)                                                      // 1/sqrt(2)
        assertTrue(LtxMath.correlation(LtxMath.noise(rng, 50_000), noise) < 0.05)             // a broken graph
        assertTrue(LtxMath.correlation(FloatArray(50_000) { -noise[it] }, noise) < -0.9)      // told that the noise is clean
        assertEquals(0.0, LtxMath.correlation(FloatArray(50_000), noise), 0.0)
        assertTrue(LtxMath.correlation(FloatArray(50_000) { Float.NaN }, noise).isNaN())
    }

    @Test fun pictureTokensAreReplacedAndEndClean() {
        val lat = FloatArray(4 * 128) { 9f }; val pic = FloatArray(128) { it.toFloat() }
        LtxMath.putPicture(lat, pic, 1f, Random(1))
        assertTrue((0 until 128).any { lat[it] != pic[it] }); assertTrue((0 until 128).all { kotlin.math.abs(lat[it] - pic[it]) < 1f })
        LtxMath.putPicture(lat, pic, 0f, null)
        assertArrayEquals(pic, lat.copyOf(128), 0f); assertEquals(9f, lat[128], 0f)
    }

    @Test fun layoutAndStatisticsRoundTrip() {
        val t = FloatArray(6 * 128) { it.toFloat() }
        val cf = LtxMath.transpose(t, 6, 128)
        assertEquals(t[128 * 2 + 5], cf[5 * 6 + 2], 0f)
        assertArrayEquals(t, LtxMath.transpose(cf, 128, 6), 0f)
        val s = LtxMath.Stats(FloatArray(128) { it * 0.01f }, FloatArray(128) { 1f + it })
        assertArrayEquals(t, LtxMath.denormalize(LtxMath.normalize(t, s), s), 1e-2f)
        try { LtxMath.Stats(FloatArray(127), FloatArray(128) { 1f }); fail() } catch (e: IllegalArgumentException) {}
        val j = LtxEngine.stats("""{"mean":[${(0 until 128).joinToString(",")}],"std":[${(1..128).joinToString(",")}]}""")
        assertEquals(127f, j.mean[127], 0f); assertEquals(128f, j.std[127], 0f)
    }

    /** Every frame comes out once and in order, whatever the window and overlap. */
    @Test fun decodeWindowsCoverEveryFrameOnce() {
        for ((total, win, ov) in listOf(Triple(4, 4, 2), Triple(16, 4, 1), Triple(16, 4, 2), Triple(16, 4, 3), Triple(9, 4, 2), Triple(5, 4, 2), Triple(16, 7, 2))) {
            val ws = LtxMath.decodeWindows(total, win, ov)
            val frames = LtxMath.TIME_SCALE * (win - 1) + 1
            val seen = ArrayList<Int>(); val held = HashSet<Int>()
            for ((i, w) in ws.withIndex()) {
                assertTrue(w.start + win <= total)
                val hold = ws.getOrNull(i + 1)?.let { LtxMath.videoFrame(it.start, it.fadeFrom) } ?: Int.MAX_VALUE
                for (f in w.fadeFrom until frames) {
                    val at = LtxMath.videoFrame(w.start, f)
                    if (f < w.keepFrom) assertTrue("frame $at has an older copy", held.remove(at))
                    if (at >= hold) held += at else seen += at
                }
            }
            assertEquals("$total/$win/$ov", (0..LtxMath.TIME_SCALE * (total - 1)).toList(), seen)
            assertTrue(held.isEmpty())
        }
    }

    @Test fun fadeMixesColors() {
        val new = intArrayOf(0xFF000000.toInt()); LtxMath.fade(intArrayOf(0xFFFF8000.toInt()), new, 0.5f)
        assertEquals(0xFF804000.toInt(), new[0])
    }

    // ---- wiring ----------------------------------------------------------------------------------

    @Test fun wiresNamedChunks() {
        val first = listOf(io("hidden_states", 1, 1536, 128), io("timestep", 1, 1536), io("encoder_hidden_states", 1, 128, 4096),
            io("encoder_attention_mask", 1, 128), io("rope_cos", 1, 1536, 2048), io("rope_sin", 1, 1536, 2048))
        val len = LtxBind.textLen(first)
        assertEquals(128, len)
        val p = LtxBind.plan("ltxv_chunk0", first, emptyList(), short, len)
        assertEquals(listOf(Role.LATENT_TOKENS, Role.TIMESTEP, Role.TEXT, Role.MASK_ONES, Role.ROPE_COS, Role.ROPE_SIN).map { Source.Made(it) }, p.values.toList())
        val avail = listOf(LtxBind.Avail("ltxv_chunk0", "hidden_states_out", 1536 * 2048), LtxBind.Avail("ltxv_chunk0", "temb_out", 1536 * 6 * 2048),
            LtxBind.Avail("ltxv_chunk0", "encoder_hidden_states_out", 128 * 2048))
        val second = listOf(io("hidden_states", 1, 1536, 2048), io("temb", 1, 1536, 12288), io("encoder_hidden_states", 1, 128, 2048),
            io("encoder_attention_mask", 1, 1, 128), io("rope_cos", 1, 1536, 1024))
        val q = LtxBind.plan("ltxv_chunk1", second, avail, short, len)
        assertEquals(Source.Pool("ltxv_chunk0.hidden_states_out"), q["hidden_states"])
        assertEquals(Source.Pool("ltxv_chunk0.temb_out"), q["temb"])
        assertEquals(Source.Pool("ltxv_chunk0.encoder_hidden_states_out"), q["encoder_hidden_states"])
        assertEquals(Source.Made(Role.MASK_BIAS), q["encoder_attention_mask"])
        assertEquals(Source.Made(Role.ROPE_COS_HALF), q["rope_cos"])
    }

    @Test fun wiresUnnamedTensorsBySizeAndTheNewestPart() {
        val avail = listOf(LtxBind.Avail("ltxv_chunk0", "a", 1536 * 2048), LtxBind.Avail("ltxv_chunk1", "b", 1536 * 2048))
        val p = LtxBind.plan("ltxv_chunk2", listOf(io("x_7", 1, 1536, 2048)), avail, short, 128)
        assertEquals(Source.Pool("ltxv_chunk1.b"), p["x_7"])
        val e = LtxBind.plan("ltxv_chunk2", listOf(io("x_7", 1, 1536, 2048)), avail, short, 128, mapOf("ltxv_chunk2.x_7" to "ltxv_chunk0.a"))
        assertEquals(Source.Pool("ltxv_chunk0.a"), e["x_7"])
    }

    @Test fun unclearTensorsAreErrorsNotGuesses() {
        val two = listOf(LtxBind.Avail("ltxv_chunk0", "a", 777), LtxBind.Avail("ltxv_chunk0", "b", 777))
        for (avail in listOf(emptyList(), two)) try {
            LtxBind.plan("ltxv_chunk1", listOf(io("x_9", 1, 777)), avail, short, 128); fail()
        } catch (e: IllegalStateException) { assertTrue(e.message!!.contains("x_9")) }
        try { LtxBind.finalOutput(listOf(io("o", 1, 5)), short); fail() } catch (e: IllegalStateException) {}
    }

    @Test fun latentLayouts() {
        assertEquals(Role.LATENT_CHANNELS_FIRST, LtxBind.role(io("sample", 1, 128, 4, 16, 24), short, 128))
        assertEquals(Role.LATENT_TOKENS, LtxBind.role(io("sample", 1, 4, 16, 24, 128), short, 128))
        assertEquals("v", LtxBind.finalOutput(listOf(io("h", 1, 1536, 2048), io("v", 1, 1536, 128)), short).name)
        assertEquals(Role.COORDS, LtxBind.role(io("indices_grid", 1, 3, 1536), short, 128))
    }

    // ---- pictures and versions -------------------------------------------------------------------

    @Test fun decoderOutputInEveryLayout() {
        val w = 3; val h = 2; val fr = 4; val hw = w * h
        fun value(f: Int, c: Int, i: Int) = (f * 40 + c * 10 + i) / 127.5f - 1f
        val ncthw = FloatArray(3 * fr * hw); val ntchw = FloatArray(3 * fr * hw); val nthwc = FloatArray(3 * fr * hw)
        for (f in 0 until fr) for (c in 0 until 3) for (i in 0 until hw) {
            ncthw[(c * fr + f) * hw + i] = value(f, c, i); ntchw[(f * 3 + c) * hw + i] = value(f, c, i); nthwc[(f * hw + i) * 3 + c] = value(f, c, i)
        }
        val want = IntArray(hw) { (0xFF shl 24) or ((80 + it) shl 16) or ((90 + it) shl 8) or (100 + it) }
        for ((v, s) in listOf(ncthw to longArrayOf(1, 3, 4, 2, 3), ntchw to longArrayOf(1, 4, 3, 2, 3), nthwc to longArrayOf(1, 4, 2, 3, 3)))
            assertArrayEquals(s.joinToString(), want, Pixels.frame(v, s, 2, fr, w, h))
        assertArrayEquals(intArrayOf(0xFF102030.toInt()), Pixels.frame(Pixels.toPlanar(intArrayOf(0xFF102030.toInt())), longArrayOf(1, 3, 1, 1), 0, 1, 1, 1))
    }

    @Test fun runtimeMustBeAtLeastAsNewAsTheFiles() {
        assertNull(QnnVersion.problem("v2.50.0.260828094502", "v2.51.0.261001"))
        assertNull(QnnVersion.problem("2.45.1", "2.51.0"))
        assertNull(QnnVersion.problem("2.51.3", "2.51.0"))
        assertNotNull(QnnVersion.problem("v2.52.0.261104", "v2.51.0"))
        assertNull(QnnVersion.problem("unknown", "v2.51.0"))  // no version to go by: let QNN itself decide
        val i = QnnVersion.parseInfo("runtime=v2.51.0\nbuild=v2.50.0.1\nsoc=\ngraph=ltxv_chunk0\n")
        assertEquals("v2.50.0.1", i.build); assertEquals(listOf("ltxv_chunk0"), i.graphs); assertEquals("", i.soc)
    }

    @Test fun variantFileNames() {
        assertEquals(listOf("v79/ltxv_chunk0.bin", "v79/ltxv_chunk1.bin", "v79/ltxv_chunk2.bin", "v79/ltxv_chunk3.bin",
            "v79/ltxv_vae_768x512x25.bin", "v79/ltxv_vae_enc_768x512.bin"), NewModels.LTX_SHORT.npuFiles)
        assertEquals("v79/512x320x121/ltxv_vae_512x320x25.bin", NewModels.LTX_LONG.npuFiles[4])
        assertEquals("v79/512x320x121/ltxv_vae_enc_512x320.bin", NewModels.LTX_LONG.npuFiles[5])
    }
}
