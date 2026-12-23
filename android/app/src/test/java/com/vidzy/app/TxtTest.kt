package com.vidzy.app

import com.vidzy.app.ui.Fmt
import com.vidzy.app.ui.Txt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TxtTest {
    @Test fun hebrewInPrompt() {
        assertTrue(Txt.hasHebrew("שועל רץ בשלג"))
        assertTrue(Txt.hasHebrew("a fox בשלג"))
        assertFalse(Txt.hasHebrew("a red fox running through fresh snow"))
    }

    // Inside a Hebrew line "480×832" would show as "832×480" and "16 fps" as "fps 16".
    @Test fun bidiWrapsNumberRuns() {
        assertEquals("2 שניות, ${Fmt.ltr("320×512")}, בלי הגדלה", Txt.bidi("2 שניות, 320×512, בלי הגדלה"))
        assertEquals("נבדק ב-${Fmt.ltr("480×832")} לאורך", Txt.bidi("נבדק ב-480×832 לאורך"))
        assertEquals("קצב ${Fmt.ltr("16 fps")}", Txt.bidi("קצב 16 fps"))
        assertEquals("סוללה ${Fmt.ltr("80% / 79%")}", Txt.bidi("סוללה 80% / 79%"))
        assertEquals("${Fmt.ltr("141 / 825 MB")} הורדו", Txt.bidi("141 / 825 MB הורדו"))
    }

    @Test fun bidiLeavesPlainTextAlone() {
        val s = "Alibaba Wan · טקסט לווידאו · רץ על המעבד הראשי"
        assertEquals(s, Txt.bidi(s))
        assertEquals("Wan 2.1 T2V 1.3B", Txt.bidi("Wan 2.1 T2V 1.3B"))
    }

    @Test fun eta() {
        assertNull(Txt.etaMs(0, 0f, 5_000, 0.5f))          // too early to tell
        assertNull(Txt.etaMs(0, 0.2f, 60_000, 0.2f))       // no progress yet
        assertEquals(60_000L, Txt.etaMs(0, 0.0f, 60_000, 0.5f))
        assertEquals(30_000L, Txt.etaMs(0, 0.4f, 30_000, 0.7f)) // resumed download: counts only this session's speed
    }

    @Test fun failuresInHebrew() {
        assertTrue(Txt.whyFailed(IOException("write failed: ENOSPC (No space left on device)")).contains("מקום"))
        assertTrue(Txt.whyFailed(RuntimeException("x", SecurityException("denied"))).contains("הרשאה"))
        assertTrue(Txt.whyFailed(IllegalStateException("boom")).contains("דוחות"))
    }

    @Test fun longPromptsAreCutBetweenWords() {
        assertEquals("a red fox", Txt.short(" a red fox ", 20))
        assertEquals("a lighthouse on a…", Txt.short("a lighthouse on a cliff in a storm", 21))
        assertEquals("aaaaaaaaaa…", Txt.short("a".repeat(30), 10))
    }
}
