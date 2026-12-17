package com.vidzy.app

import com.vidzy.app.ui.Fmt
import org.junit.Assert.assertEquals
import org.junit.Test

class FmtTest {
    // apk-3 crashed on the benchmark screen: "...% · %.0f°".format() read "% ·" as a format spec.
    @Test fun batteryChip() {
        assertEquals("סוללה 42% · 37°", Fmt.battery(42, 36.6f, false))
        assertEquals("סוללה 100% · 40° · בטעינה", Fmt.battery(100, 40.2f, true))
    }
}

class ReportTextTest {
    private val run = com.vidzy.app.log.RunRec(
        "r1", 0L, "benchmark", "wan21", mapOf("steps" to 10), com.vidzy.app.log.Status.FAILED, 1500L, "sample", "boom",
        listOf(com.vidzy.app.log.StageRec("sample", 1500L, false, 100, 200, 5000, 4000, 1)), 200, 0, 1, 80, 79, false)
    private val crash = com.vidzy.app.log.CrashRec(0L, "java", "UnknownFormatConversionException", "at BenchScreen.kt:120", 0, 0)
    private val ev = com.vidzy.app.log.Event(0L, com.vidzy.app.log.Level.ERROR, "wan", "step failed", run = "r1")

    @Test fun oneRun() {
        val t = com.vidzy.app.log.ReportText.run(run, listOf(ev))
        org.junit.Assert.assertTrue(t.contains("ריצה r1") && t.contains("שגיאה: boom") && t.contains("steps = 10") && t.contains("step failed"))
    }

    @Test fun everythingInOneBlock() {
        val t = com.vidzy.app.log.ReportText.all("model: SM-S931B", listOf(run), listOf(crash), listOf(ev))
        org.junit.Assert.assertTrue(t.contains("SM-S931B") && t.contains("UnknownFormatConversionException") && t.contains("ריצה r1") && t.contains("step failed"))
    }

    @Test fun longTextIsCut() {
        val t = com.vidzy.app.log.ReportText.clip("x".repeat(com.vidzy.app.log.ReportText.MAX_CHARS + 10))
        org.junit.Assert.assertTrue(t.length < com.vidzy.app.log.ReportText.MAX_CHARS + 100 && t.contains("נחתך"))
    }
}

class StopMessageTest {
    @Test fun downloadStopIsHebrewAndSaysItResumes() {
        val m = com.vidzy.app.Jobs.stoppedMessage(com.vidzy.app.JobKind.DOWNLOAD, "בוטל בלחיצה על ביטול")
        org.junit.Assert.assertTrue(m.contains("המשך הורדה") && !m.contains("Coroutine"))
    }
}
