package com.vidzy.app

import com.vidzy.app.engine.FastWanMath
import com.vidzy.app.engine.UmT5Tokenizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Checks found by running convert/fastwan_inspect.py on the real pack (commit 2f7ca459):
 * p0's tsin is [2, 256], tae_dec takes 9 latent frames at a time, and umt5_vocab.bin names
 * 256300 pieces in its header (the embedding table has 256384 rows).
 */
class FastWanRealFilesTest {
    @Test fun sinusoidTwoRows() {
        val r = FastWanMath.sinusoidRows(757f, 512)
        assertEquals(512, r.size)
        assertArrayEquals(FastWanMath.sinusoid(0f), r.copyOfRange(0, 256), 0f)
        assertArrayEquals(FastWanMath.sinusoid(757f), r.copyOfRange(256, 512), 0f)
        assertEquals(256, FastWanMath.sinusoidRows(757f, 256).size)
    }

    @Test fun tsinIsTheTimeSinusoid() {
        assertEquals(com.vidzy.app.engine.FastWanBind.Role.TIME_SINUSOID,
            com.vidzy.app.engine.FastWanBind.role(com.vidzy.app.engine.FastWanBind.Input("tsin", longArrayOf(2, 256))))
    }

    @Test fun decodeWindowsCoverAllFrames() {
        val w = FastWanMath.decodeWindows(13, 9)
        assertEquals(listOf(0 to 0, 4 to 17), w)
        // 1 + 4·8 = 33 frames from the first window, 33 − 17 = 16 from the second: 49.
        val frames = w.sumOf { (_, keep) -> (1 + 4 * (9 - 1)) - keep }
        assertEquals(FastWanMath.FRAMES, frames)
        assertEquals(listOf(0 to 0), FastWanMath.decodeWindows(13, 13))
    }

    /** Header-counted vocabulary smaller than the embedding table. */
    @Test fun vocabWithShorterHeaderCount() {
        val pieces = listOf("<pad>", "</s>", "<s>", "<unk>", "▁a", "▁fox", "▁red")
        val out = java.io.ByteArrayOutputStream()
        val bb = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        out.write(bb.putInt(0, pieces.size).array())
        pieces.forEachIndexed { i, p ->
            val b = p.toByteArray()
            out.write(java.nio.ByteBuffer.allocate(6).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(if (i < 4) 0f else -i.toFloat()).putShort(b.size.toShort()).array())
            out.write(b)
        }
        val (tok, layout) = UmT5Tokenizer.parse(out.toByteArray(), expected = 10)
        assertEquals(pieces.size, tok.size)
        assertTrue(layout, layout.contains("header 4"))
    }

    /** The real file, when FASTWAN_PACK points at a downloaded pack. */
    @Test fun realVocab() {
        val dir = System.getenv("FASTWAN_PACK")
        assumeTrue(dir != null && File(dir, "text/umt5_vocab.bin").isFile)
        val (tok, layout) = UmT5Tokenizer.parse(File(dir, "text/umt5_vocab.bin").readBytes())
        println("umt5_vocab.bin: ${tok.size} pieces, $layout")
        assertEquals(256300, tok.size)
        assertEquals("</s>", tok.piece(UmT5Tokenizer.EOS_ID))
        val ids = tok.encode("a red fox running through fresh snow")
        println("ids: " + ids.take(12).joinToString())
        assertTrue(ids.count { it != UmT5Tokenizer.PAD_ID } > 3)
    }
}
