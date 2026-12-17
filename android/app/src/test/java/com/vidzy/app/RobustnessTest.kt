package com.vidzy.app

import com.vidzy.app.engine.Dl
import com.vidzy.app.engine.HttpError
import com.vidzy.app.log.Tail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Download rules and the bounded log reader: plain JVM, no Android needed. */
class RobustnessTest {
    @Test fun resumesOnlyAPartialFile() {
        assertEquals(0L, Dl.resumeFrom(0, 100))
        assertEquals(40L, Dl.resumeFrom(40, 100))
        // A full-size file that failed its check: from 0, never "bytes=100-" (HTTP 416 forever).
        assertEquals(0L, Dl.resumeFrom(100, 100))
        assertEquals(0L, Dl.resumeFrom(150, 100))
    }

    @Test fun countsAtMostTheFileSize() {
        assertEquals(0L, Dl.counted(0, 100))
        assertEquals(60L, Dl.counted(60, 100))
        assertEquals(100L, Dl.counted(250, 100))
        assertEquals(0L, Dl.counted(-1, 100))
    }

    @Test fun backoffGrowsAndCaps() {
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L),
            (1..7).map { Dl.backoffMs(it) })
        assertEquals(2_000L, Dl.backoffMs(0))
    }

    @Test fun retryRules() {
        for (c in listOf(408, 416, 429, 500, 502, 503)) assertTrue("$c", Dl.retryable(c))
        for (c in listOf(400, 401, 403, 404, 410)) assertFalse("$c", Dl.retryable(c))
    }

    @Test fun detectsFullDiskThroughCauses() {
        assertTrue(Dl.isNoSpace(IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(Dl.isNoSpace(RuntimeException("wrap", IOException("No space left on device"))))
        assertFalse(Dl.isNoSpace(IOException("Connection reset")))
        assertFalse(Dl.isNoSpace(null))
        // A cause loop must not hang.
        val a = RuntimeException("a"); val b = RuntimeException("b", a); a.initCause(b)
        assertFalse(Dl.isNoSpace(a))
    }

    @Test fun httpMessagesAreHebrewAndNameTheFile() {
        for (c in listOf(403, 404, 416, 429, 503, 418)) {
            val m = Dl.httpMessage(c, "taew2_1.safetensors")
            assertTrue(m, m.contains("HTTP $c"))
            assertTrue(m, m.any { it in '\u05d0'..'\u05ea' })
        }
        assertTrue(Dl.httpMessage(404, "x.gguf").contains("x.gguf"))
        assertEquals(404, HttpError(404, "m").code)
    }

    @Test fun fractionIsAlwaysValid() {
        assertEquals(0f, Dl.fraction(10, 0), 0f)           // a 0-byte total used to give NaN/Infinity
        assertEquals(0f, Dl.fraction(0, -5), 0f)
        assertEquals(0.5f, Dl.fraction(50, 100), 1e-6f)
        assertEquals(1f, Dl.fraction(150, 100), 0f)
        assertEquals(0f, Dl.clamp(Float.NaN), 0f)
        assertEquals(1f, Dl.clamp(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, Dl.clamp(-0.2f), 0f)
        assertEquals(0.3f, Dl.clamp(0.3f), 0f)
    }

    @Test fun tailKeepsTheLastItemsInOrder() {
        assertEquals(listOf(8, 9, 10), Tail.last((1..10).asSequence(), 3))
        assertEquals(listOf(1, 2), Tail.last(sequenceOf(1, 2), 5))
        assertEquals(emptyList<Int>(), Tail.last((1..10).asSequence(), 0))
        // A million lines with a small limit: the result is right and nothing is held beyond it.
        assertEquals((999_996..1_000_000).toList(), Tail.last((1..1_000_000).asSequence(), 5))
    }
}
