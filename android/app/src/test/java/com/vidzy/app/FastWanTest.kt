package com.vidzy.app

import com.vidzy.app.engine.Backend
import com.vidzy.app.engine.FastWanBind
import com.vidzy.app.engine.FastWanEngine
import com.vidzy.app.engine.FastWanMath
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.UmT5Tokenizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos

/** FastWan 2.2 on the NPU: the host-side math, the input wiring and the model entry (no phone needed). */
class FastWanTest {
    private fun near(a: Float, b: Float, eps: Float = 1e-5f) = assertTrue("$a vs $b", abs(a - b) <= eps)

    @Test fun shapesMatchTheModelCard() {
        assertEquals(2925, FastWanMath.TOKENS)
        assertEquals(225, FastWanMath.FRAME_TOKENS)
        assertEquals(192, FastWanMath.PATCH_DIM)
        assertEquals(48 * 13 * 30 * 30, FastWanMath.LATENT_SIZE)
        // taehv: 13 latent frames -> 4·13 = 52 frames, the first 3 dropped -> 49.
        assertEquals(FastWanMath.FRAMES, 4 * FastWanMath.LAT_T - 3)
        assertArrayEquals(intArrayOf(1000, 757, 522), FastWanMath.DMD_STEPS)
    }

    @Test fun ropeSplitsTheHeadIntoTimeHeightWidth() {
        val (c, s) = FastWanMath.rope()
        assertEquals(FastWanMath.TOKENS * 128, c.size)
        // Token 0 sits at the origin: no rotation at all.
        for (k in 0 until 128) { near(1f, c[k]); near(0f, s[k]) }
        // Next latent frame (token 225): the first time frequency is 1, repeated for the pair.
        val t1 = FastWanMath.FRAME_TOKENS * 128
        near(cos(1.0).toFloat(), c[t1]); near(cos(1.0).toFloat(), c[t1 + 1])
        near(1f, c[t1 + 44])  // height part untouched
        // Next row (token 15): the height part starts after 44 time values.
        val h1 = FastWanMath.GRID_W * 128
        near(1f, c[h1]); near(cos(1.0).toFloat(), c[h1 + 44]); near(1f, c[h1 + 86])
        val (ch, _) = FastWanMath.rope(half = true)
        assertEquals(FastWanMath.TOKENS * 64, ch.size)
        near(cos(1.0).toFloat(), ch[FastWanMath.FRAME_TOKENS * 64])
    }

    @Test fun t5BucketsMatchHuggingFace() {
        val len = 260
        val b = FastWanMath.t5Buckets(len)
        fun at(i: Int, j: Int) = b[i * len + j]
        assertEquals(0, at(0, 0))
        assertEquals(17, at(0, 1))   // key after query: upper half
        assertEquals(1, at(1, 0))
        assertEquals(8, at(8, 0))
        assertEquals(24, at(0, 8))
        assertEquals(9, at(12, 0))   // 8 + int(log(1.5)/log(16)·8)
        assertEquals(15, at(100, 0))
        assertEquals(15, at(250, 0))  // past max distance: last bucket
        assertEquals(31, at(0, 250))
    }

    @Test fun sinusoidStartsWithCos() {
        val e = FastWanMath.sinusoid(0f)
        for (i in 0 until 128) { near(1f, e[i]); near(0f, e[128 + i]) }
        val e2 = FastWanMath.sinusoid(757f)
        near(cos(757.0).toFloat(), e2[0], 1e-3f)
    }

    @Test fun patchesAndLayoutsRoundTrip() {
        val r = Random(1)
        val lat = FloatArray(FastWanMath.LATENT_SIZE) { r.nextFloat() }
        assertArrayEquals(lat, FastWanMath.unpatchify(FastWanMath.patchify(lat)), 0f)
        val hw = 30 * 30
        assertArrayEquals(lat, FastWanMath.ntchwToNcthw(FastWanMath.ncthwToNtchw(lat, 48, 13, hw), 48, 13, hw), 0f)
        // Token 0's first feature is channel 0 at (t 0, y 0, x 0); feature 48 is channel 0 at x 1.
        val p = FastWanMath.patchify(lat)
        assertEquals(lat[FastWanMath.idx(0, 0, 0, 0)], p[0])
        assertEquals(lat[FastWanMath.idx(0, 0, 0, 1)], p[48])
        assertEquals(lat[FastWanMath.idx(5, 0, 1, 0)], p[2 * 48 + 5])
    }

    @Test fun firstFrameTokensAreClean() {
        val t = FastWanMath.timesteps(757, FastWanMath.TOKENS)
        assertEquals(0f, t[0]); assertEquals(0f, t[224]); assertEquals(757f, t[225])
        val f = FastWanMath.timesteps(757, 13)
        assertEquals(0f, f[0]); assertEquals(757f, f[12])
        assertEquals(757f, FastWanMath.timesteps(757, 1)[0])
    }

    @Test fun dmdStepRecoversTheCleanLatent() {
        val r = Random(2)
        val x0 = FloatArray(1000) { r.nextGaussian().toFloat() }
        val noise = FloatArray(1000) { r.nextGaussian().toFloat() }
        val sigma = FastWanMath.sigma(757)
        val xt = FastWanMath.renoise(x0, noise, sigma)
        val v = FloatArray(1000) { noise[it] - x0[it] }
        val back = FastWanMath.x0FromFlow(xt, v, sigma)
        for (i in x0.indices) near(x0[i], back[i], 1e-4f)
    }

    @Test fun firstFrameIsReplacedOnly() {
        val lat = FloatArray(FastWanMath.LATENT_SIZE) { 7f }
        val cond = FloatArray(48 * 900) { it.toFloat() }
        FastWanMath.putFirstFrame(lat, cond)
        assertEquals(cond[900 * 3 + 5], lat[FastWanMath.idx(3, 0, 0, 5)])
        assertEquals(7f, lat[FastWanMath.idx(3, 1, 0, 5)])
    }

    // ---- wiring ---------------------------------------------------------------------------------

    private val x = longArrayOf(1, 2925, 3072)

    @Test fun prologueInputsAreMadeByRole() {
        val plan = FastWanBind.plan("p0", listOf(
            FastWanBind.Input("latent", longArrayOf(1, 48, 13, 30, 30)),
            FastWanBind.Input("timestep", longArrayOf(1, 2925)),
            FastWanBind.Input("context", longArrayOf(1, 512, 4096)),
            FastWanBind.Input("freqs_cos", longArrayOf(1, 2925, 1, 128)),
        ), emptyList())
        assertEquals(FastWanBind.Source.Made(FastWanBind.Role.LATENT), plan["latent"])
        assertEquals(FastWanBind.Source.Made(FastWanBind.Role.TIMESTEP), plan["timestep"])
        assertEquals(FastWanBind.Source.Made(FastWanBind.Role.TEXT), plan["context"])
        assertEquals(FastWanBind.Source.Made(FastWanBind.Role.ROPE_COS), plan["freqs_cos"])
    }

    @Test fun blocksTakeTheNewestHiddenState() {
        val avail = listOf(
            FastWanBind.Avail("p0", "x_out", 2925L * 3072), FastWanBind.Avail("p0", "e0", 6L * 3072),
            FastWanBind.Avail("c0", "x_out", 2925L * 3072),
        )
        val plan = FastWanBind.plan("c1", listOf(FastWanBind.Input("x", x), FastWanBind.Input("e0", longArrayOf(1, 6, 3072))), avail)
        assertEquals(FastWanBind.Source.Pool("c0.x_out"), plan["x"])
        assertEquals(FastWanBind.Source.Pool("p0.e0"), plan["e0"])
    }

    @Test fun specFileOverridesTheGuess() {
        val avail = listOf(FastWanBind.Avail("p0", "a", 10), FastWanBind.Avail("p0", "b", 10))
        val inputs = listOf(FastWanBind.Input("q", longArrayOf(10)))
        try { FastWanBind.plan("c0", inputs, avail); fail("two equal candidates must not be guessed") }
        catch (e: IllegalStateException) { assertTrue(e.message!!.contains("fastwan_spec.json")) }
        assertEquals(FastWanBind.Source.Pool("p0.b"), FastWanBind.plan("c0", inputs, avail, mapOf("c0.q" to "p0.b"))["q"])
    }

    @Test fun finalOutputAndLayout() {
        assertEquals("out" to true, FastWanBind.finalOutput(listOf(FastWanBind.Input("x", x), FastWanBind.Input("out", longArrayOf(1, 2925, 192)))))
        assertEquals("v" to false, FastWanBind.finalOutput(listOf(FastWanBind.Input("v", longArrayOf(1, 48, 13, 30, 30)))))
        assertEquals(1, FastWanBind.channelAxis(longArrayOf(1, 48, 13, 30, 30)))
        assertEquals(2, FastWanBind.channelAxis(longArrayOf(1, 13, 48, 30, 30)))
    }

    // ---- tokenizer ------------------------------------------------------------------------------

    private val vocab: List<Pair<String, Float>> = buildList {
        add("<pad>" to 0f); add("</s>" to 0f); add("<unk>" to 0f)
        for (b in 0 until 256) add("<0x%02X>".format(b) to 0f)
        add("▁a" to -3f); add("▁cat" to -4f); add("▁ca" to -6f); add("t" to -5f); add("▁" to -8f); add("c" to -7f)
    }

    private fun binaryVocab(): ByteArray {
        val o = ByteArrayOutputStream()
        val head = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(vocab.size)
        o.write(head.array())
        for ((p, s) in vocab) {
            val b = p.toByteArray(Charsets.UTF_8)
            o.write(b.size)
            o.write(b)
            o.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(s).array())
        }
        return o.toByteArray()
    }

    @Test fun tokenizerReadsABinaryVocabulary() {
        val (tok, layout) = UmT5Tokenizer.parse(binaryVocab(), vocab.size)
        assertTrue(layout, layout.contains("U8") && layout.contains("AFTER"))
        val cat = vocab.indexOfFirst { it.first == "▁cat" }
        val a = vocab.indexOfFirst { it.first == "▁a" }
        assertArrayEquals(intArrayOf(a, cat, UmT5Tokenizer.EOS_ID), tok.encode("a  cat"))
        // A character with no piece is spelled out as UTF-8 bytes.
        val ids = tok.encodeRaw("é")
        assertEquals(vocab.indexOfFirst { it.first == "▁" }, ids[0])
        assertEquals(vocab.indexOfFirst { it.first == "<0xC3>" }, ids[1])
        assertEquals(vocab.indexOfFirst { it.first == "<0xA9>" }, ids[2])
    }

    @Test fun tokenizerReadsTextLines() {
        val text = vocab.joinToString("\n") { "${it.first}\t${it.second}" } + "\n"
        val (tok, layout) = UmT5Tokenizer.parse(text.toByteArray(), vocab.size)
        assertEquals("text lines", layout)
        assertEquals(UmT5Tokenizer.EOS_ID, tok.encode("cat").last())
        assertEquals(3, tok.encode("a cat a cat", max = 3).size)
    }

    @Test fun unreadableVocabularySaysWhatToDo() {
        try { UmT5Tokenizer.parse(ByteArray(1000) { 7 }, 300); fail() }
        catch (e: IllegalStateException) { assertTrue(e.message!!.contains("fastwan_inspect.py")) }
    }

    // ---- model entry ----------------------------------------------------------------------------

    @Test fun fastWanEntryIsPinnedAndComplete() {
        val m = Models.FASTWAN
        assertEquals(Backend.NPU, m.backend)
        assertTrue(m in Models.creatable)
        assertEquals(35, m.files.size)
        assertEquals(m.files.size, m.files.map { it.name }.toSet().size)
        assertEquals(12_709_466_478L, m.totalBytes)
        for (f in m.files) {
            assertTrue(f.url, f.url.startsWith("https://huggingface.co/latentdivergence/fastwan22-ti2v-5b-i2v-npu-8elite-49f/resolve/2f7ca459320ba4a694377ff446a56902d7ff9d4a/"))
            assertTrue(f.url, f.url.endsWith("/" + f.name))
            Packs.safeName(f.name)
        }
        // Every part the engine opens is in the download.
        val names = m.files.map { it.name }.toSet()
        for (p in FastWanEngine.PARTS) { assertTrue(p, "dit/$p/model.onnx" in names); assertTrue(p, "dit/$p/model.bin" in names) }
        for (c in 0 until 4) assertTrue("text/umt5_te_c$c.onnx.data" in names)
        for (n in listOf("text/embed_q8.bin", "text/embed_scale.bin", "text/umt5_vocab.bin", "tae/tae_enc.onnx", "tae/tae_dec.onnx")) assertTrue(n, n in names)
        // Embedding table sizes agree with the vocabulary and hidden size.
        assertEquals(256_384L * 4096, m.files.first { it.name == "text/embed_q8.bin" }.size)
        assertEquals(256_384L * 4, m.files.first { it.name == "text/embed_scale.bin" }.size)
    }

    @Test fun packNamesStayInsideThePack() {
        Packs.safeName("dit/c0/model.bin")
        for (bad in listOf("../x", "/etc/x", "a/../../b", "a//b", ""))
            try { Packs.safeName(bad); fail(bad) } catch (e: IllegalArgumentException) {}
        assertEquals(".ok_dit_c0_model.bin", Packs.okMark(File("/p"), "dit/c0/model.bin").name)
        assertEquals(".ok_wan.gguf", Packs.okMark(File("/p"), "wan.gguf").name)
    }
}
