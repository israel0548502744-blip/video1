package com.vidzy.app

import com.vidzy.app.engine.DType
import com.vidzy.app.engine.GraphSpec
import com.vidzy.app.engine.IoSpec
import com.vidzy.app.engine.LtxEngine
import com.vidzy.app.engine.LtxMath
import com.vidzy.app.engine.LtxShape
import com.vidzy.app.engine.LtxVariant
import com.vidzy.app.engine.NpuGraphs
import com.vidzy.app.engine.T5Native
import com.vidzy.app.log.Run
import com.vidzy.app.log.Runs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Random

/**
 * The whole LTX path with stand-in graphs: a "transformer" that knows the right answer and checks
 * every input it is handed, and a "decoder" that paints each latent frame's number. If the wiring,
 * the steps, the statistics, the timestep scale or the windows were wrong, the frames would be too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LtxPipelineTest {
    private fun io(n: String, vararg d: Long) = IoSpec(n, DType.FLOAT32, d, null, null)

    /** [scale]: the timestep convention this fake file was compiled with. [broken]: answers rubbish. */
    private inner class Fake(val s: LtxShape, val scale: Float, val broken: Boolean = false, val picture: Boolean = false) : NpuGraphs {
        val n = s.tokens.toLong(); val text = 32L
        var passes = 0; var decodes = 0
        /** The video this model always answers, normalized: latent frame t is all t/20. */
        val video = FloatArray(s.tokens * 128) { it / 128 / s.frameTokens / 20f }
        override var cycle: List<String> = emptyList()
        override fun has(name: String) = true
        override fun trim(why: String) = 0
        override fun release(name: String, keepIfRoom: Boolean) {}
        override fun close() {}
        override fun spec(name: String, run: Run?): GraphSpec {
            val h = io("hidden_states", 1, n, 2048); val t = io("timestep", 1, n)
            val (i, o) = when {
                name.endsWith("chunk0") -> listOf(io("latent", 1, n, 128), t, io("caption", 1, text, 4096), io("caption_mask", 1, text)) to
                    listOf(io("hidden_states_out", 1, n, 2048), io("caption_out", 1, text, 2048))
                name.endsWith("chunk3") -> listOf(h, io("caption_proj", 1, text, 2048), t) to listOf(io("velocity", 1, n, 128))
                name.contains("chunk") -> listOf(h, io("caption_proj", 1, text, 2048), io("caption_mask", 1, 1, 1, text), t) to listOf(io("hidden_states_out", 1, n, 2048))
                name.contains("vae_enc") -> listOf(io("image", 1, 3, s.height.toLong(), s.width.toLong())) to listOf(io("latent", 1, 128, s.latH.toLong(), s.latW.toLong()))
                else -> listOf(io("latent", 1, 128, s.vaeLatT.toLong(), s.latH.toLong(), s.latW.toLong()), io("timestep", 1)) to
                    listOf(io("video", 1, 3, s.vaeFrames.toLong(), s.height.toLong(), s.width.toLong()))
            }
            return GraphSpec(name, "", name, i, o)
        }

        override fun run(name: String, inputs: Map<String, FloatArray>, run: Run?): Map<String, FloatArray> {
            val sp = spec(name, run)
            for (i in sp.inputs) assertEquals("$name.${i.name}", i.count, inputs.getValue(i.name).size)
            return when {
                name.endsWith("chunk0") -> {
                    passes++
                    val mask = inputs.getValue("caption_mask"); assertEquals(5f, mask.sum(), 0f)
                    val cap = inputs.getValue("caption"); assertEquals(1f, cap[4 * 4096], 0f); assertEquals(0f, cap[5 * 4096], 0f)
                    // The latent rides along in the first 128 of the 2048 hidden values.
                    val lat = inputs.getValue("latent")
                    mapOf("hidden_states_out" to FloatArray(s.tokens * 2048).also { h -> for (t in 0 until s.tokens) System.arraycopy(lat, t * 128, h, t * 2048, 128) },
                        "caption_out" to FloatArray(text.toInt() * 2048) { 7f })
                }
                name.endsWith("chunk3") -> {
                    assertEquals(7f, inputs.getValue("caption_proj")[0], 0f)
                    val h = inputs.getValue("hidden_states"); val ts = inputs.getValue("timestep")
                    val rng = Random(9)
                    mapOf("velocity" to FloatArray(s.tokens * 128) { i ->
                        val t = i / 128; val sigma = ts[t] / scale
                        val x = h[t * 2048 + i % 128]
                        when {
                            broken -> rng.nextGaussian().toFloat()
                            sigma > 1.01f || sigma < 0.01f -> -x             // told a nonsense or "already clean" noise level
                            else -> (x - video[i]) / sigma                    // exact flow towards the video
                        }
                    })
                }
                name.contains("chunk") -> { assertEquals(-10000f, inputs.getValue("caption_mask")[5], 0f); mapOf("hidden_states_out" to inputs.getValue("hidden_states")) }
                name.contains("vae_enc") -> { assertEquals(0.25f, inputs.getValue("image")[0], 0f); mapOf("latent" to FloatArray(128 * s.frameTokens) { 0.6f * 2f + 1f }) }
                else -> {
                    decodes++
                    assertEquals(LtxMath.DECODE_TIMESTEP, inputs.getValue("timestep")[0], 0f)
                    val lat = inputs.getValue("latent"); val ft = s.frameTokens
                    // Un-normalized values arrive (std 2, mean 1): average each latent frame to undo the decode noise.
                    val level = FloatArray(s.vaeLatT) { t -> var a = 0.0; for (c in 0 until 128) for (i in 0 until ft) a += lat[(c * s.vaeLatT + t) * ft + i]; ((a / (128 * ft)).toFloat() - 1f) / 2f }
                    val hw = s.width * s.height
                    mapOf("video" to FloatArray(3 * s.vaeFrames * hw) { p -> val f = p / hw % s.vaeFrames; level[(f + 7) / 8] })
                }
            }
        }
    }

    private lateinit var dir: File
    private lateinit var run: Run
    @Before fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "ltx-${System.nanoTime()}").apply { mkdirs(); deleteOnExit() }
        File(dir, LtxEngine.STATS_FILE).apply { deleteOnExit() }.writeText("""{"mean":[${List(128) { 1 }.joinToString(",")}],"std":[${List(128) { 2 }.joinToString(",")}]}""")
        run = Runs.begin("generate", "ltx-test", emptyMap())
    }

    private fun engine(f: Fake) = LtxEngine(null, dir, LtxVariant("t", "v", f.s, "t5.gguf"), f, { _, _, max, pad, _ ->
        assertEquals(32, max); assertEquals(false, pad)   // the graph has a mask, so no padding is encoded
        T5Native.Encoded(FloatArray(5 * 4096) { 1f }, 5, 5, 4096)
    })

    private fun render(f: Fake, picture: FloatArray? = null): List<Int> {
        val out = ArrayList<Int>()
        val n = engine(f).render("a fox", 4, picture, run, {}, {}) { px -> assertEquals(f.s.width * f.s.height, px.size); out += px[0] and 0xFF }
        assertEquals(f.s.frames, n); assertEquals(n, out.size)
        return out
    }

    private fun gray(v: Float) = ((v + 1) * 127.5f + 0.5f).toInt()

    @Test fun textToVideo() {
        for (scale in listOf(1000f, 1f)) {
            val f = Fake(LtxShape(96, 64, 25), scale)
            val frames = render(f)
            for ((i, p) in frames.withIndex()) assertEquals("scale $scale frame $i", gray((i + 7) / 8 / 20f).toFloat(), p.toFloat(), 2f)
            assertEquals(if (scale == 1000f) 8 else 9, f.passes)   // one extra first step finds the 0..1 convention
            assertEquals(1, f.decodes)
        }
    }

    @Test fun longVideoInWindows() {
        val f = Fake(LtxShape(96, 64, 121, vaeFrames = 25), 1000f)
        val frames = render(f)
        for ((i, p) in frames.withIndex()) assertEquals("frame $i", gray((i + 7) / 8 / 20f).toFloat(), p.toFloat(), 2.5f)
        assertEquals(7, f.decodes)
    }

    @Test fun startPictureStaysFirst() {
        val f = Fake(LtxShape(96, 64, 25), 1000f)
        val frames = render(f, FloatArray(3 * 96 * 64) { 0.25f })
        assertEquals(gray(0.6f).toFloat(), frames[0].toFloat(), 2f)          // the picture's latent, through the statistics
        assertEquals(gray(1 / 20f).toFloat(), frames[1].toFloat(), 2f)       // the rest is generated
    }

    @Test fun brokenEngineStopsAtTheFirstStep() {
        val f = Fake(LtxShape(96, 64, 25), 1000f, broken = true)
        try { render(f); fail() } catch (e: IllegalStateException) { assertTrue(e.message!!, e.message!!.contains("בצעד הראשון")) }
        assertEquals(2, f.passes); assertEquals(0, f.decodes)
    }
}
