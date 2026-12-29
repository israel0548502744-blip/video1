package com.vidzy.app

import com.vidzy.app.engine.Models
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Status
import com.vidzy.app.ui.TimeEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class TimeEstimateTest {
    private fun rec(model: String, params: Map<String, Any?>, ms: Long, start: Long = 0, status: Status = Status.OK, kind: String = "generate") =
        RunRec("r$start", start, kind, model, params, status, ms, null, null, emptyList(), 0, 0, 0, 0, 0, false)

    private val wanDraft = TimeEstimate.key("wan21_1_3b", "draft")

    @Test fun medianOddEvenEmpty() {
        assertNull(TimeEstimate.median(emptyList()))
        assertEquals(5L, TimeEstimate.median(listOf(9, 1, 5)))
        assertEquals(4L, TimeEstimate.median(listOf(2, 6, 1, 9)))
    }

    @Test fun keysFromRuns() {
        assertEquals(wanDraft, TimeEstimate.keyOf(rec("wan21_1_3b", mapOf("preset" to "draft", "mode" to "text"), 1000)))
        assertEquals(TimeEstimate.key("neodragon", "DRAFT"), TimeEstimate.keyOf(rec("neodragon", mapOf("quality" to "DRAFT", "mode" to "text"), 1000)))
        assertEquals(TimeEstimate.key("neodragon", "NORMAL", image = true),
            TimeEstimate.keyOf(rec("neodragon", mapOf("quality" to "NORMAL", "mode" to "image", "output" to "image"), 1000)))
        // Old Neodragon "mode=image" can be a start picture or image mode: not used.
        assertNull(TimeEstimate.keyOf(rec("neodragon", mapOf("quality" to "DRAFT", "mode" to "image"), 1000)))
        assertEquals(TimeEstimate.key("fastwan22_ti2v_5b_npu", ""), TimeEstimate.keyOf(rec("fastwan22_ti2v_5b_npu", mapOf("mode" to "image"), 1000)))
        // Benchmarks count as text-to-video runs; the NPU check does not.
        assertEquals(wanDraft, TimeEstimate.keyOf(rec("wan21_1_3b", mapOf("mode" to "wan21", "quality" to "DRAFT"), 1000, kind = "benchmark")))
        assertNull(TimeEstimate.keyOf(rec("canary", mapOf("mode" to "canary"), 400, kind = "benchmark")))
        // Failed, cancelled and resumed runs say nothing about a whole run's time.
        assertNull(TimeEstimate.keyOf(rec("wan21_1_3b", mapOf("preset" to "draft"), 1000, status = Status.FAILED)))
        assertNull(TimeEstimate.keyOf(rec("wan21_1_3b", mapOf("preset" to "draft"), 1000, status = Status.CANCELLED)))
        assertNull(TimeEstimate.keyOf(rec("neodragon", mapOf("quality" to "DRAFT", "mode" to "text", "resumed_from" to "r1"), 1000)))
    }

    @Test fun typicalIsTheMedianOfRecentMatchingRuns() {
        val runs = buildList {
            // 10 old slow runs, then 7 recent ones: only the recent 7 count.
            for (i in 0 until 10) add(rec("wan21_1_3b", mapOf("preset" to "draft"), 900_000, start = i.toLong()))
            for (i in 0 until 7) add(rec("wan21_1_3b", mapOf("preset" to "draft"), 400_000L + i * 1000, start = 100L + i))
            add(rec("wan21_1_3b", mapOf("preset" to "normal"), 2_000_000, start = 500))
            add(rec("wan21_1_3b", mapOf("preset" to "draft"), 10, start = 600, status = Status.FAILED))
        }
        assertEquals(403_000L, TimeEstimate.typicalMs(runs, wanDraft))
        assertEquals(2_000_000L, TimeEstimate.typicalMs(runs, TimeEstimate.key("wan21_1_3b", "normal")))
        assertNull(TimeEstimate.typicalMs(runs, TimeEstimate.key("neodragon", "DRAFT")))
    }

    @Test fun remaining() {
        // No history and too little progress: no estimate.
        assertNull(TimeEstimate.remainingMs(5_000, 0.5f, null))
        assertNull(TimeEstimate.remainingMs(60_000, 0.01f, null))
        // Own pace only: 1 min for 25 % → 3 min left.
        assertEquals(180_000L, TimeEstimate.remainingMs(60_000, 0.25f, null))
        // History only (nothing done yet): the typical total minus the time gone.
        assertEquals(540_000L, TimeEstimate.remainingMs(60_000, 0f, 600_000))
        // Both: halfway, history 10 min, own pace says 4 min in all → 7 min total, 5 min left.
        assertEquals(300_000L, TimeEstimate.remainingMs(120_000, 0.5f, 600_000))
        // Slower than ever before: never negative.
        assertEquals(0L, TimeEstimate.remainingMs(900_000, 0f, 600_000))
        assertNull(TimeEstimate.remainingMs(0, Float.NaN, null))
    }

    /** The steps' own progress starts from 0 each time; the time left must not jump when a step changes. */
    @Test fun paceIsTakenFromTheWholeRun() {
        val order = listOf("load", "text", "sample", "decode", "save")
        var last = -1f
        for (st in order) for (f in listOf(0f, 0.5f, 1f)) {
            val o = TimeEstimate.overall(Models.WAN21.id, st, f)!!
            assertTrue("$st $f", o >= last - 1e-4f); last = o
        }
        assertEquals(1f, last, 1e-3f)
        assertEquals(1f, TimeEstimate.overall("neodragon", "save", 1f)!!, 1e-3f)
        assertNull(TimeEstimate.overall("post", "make", 0.5f))
        assertNull(TimeEstimate.overall(Models.WAN21.id, "unknown", 0.5f))
        fun state(step: String, f: Float, detail: String = "") = JobState(JobKind.GENERATE, step, f, detail, model = Models.WAN21.id, startedAt = 0)
        // 10% into the decoder after 9 minutes: about a minute left, not 81.
        assertTrue(TimeEstimate.remainingMs(state("decode", 0.1f), 540_000, null)!! < 90_000)
        // The engine's self-test has its own 0 to 100%: it says nothing about the video.
        assertNull(TimeEstimate.remainingMs(state("sample", 0.9f, Jobs.SELF_TEST + " (רגיל)"), 60_000, null))
    }

    @Test fun hebrewDurations() {
        assertEquals("כמה שניות", TimeEstimate.he(4_000))
        assertEquals("40 שניות", TimeEstimate.he(41_000))
        assertEquals("דקה", TimeEstimate.he(70_000))
        assertEquals("7 דקות", TimeEstimate.he(7 * 60_000L + 10_000))
        assertEquals("1:30 שעות", TimeEstimate.he(90 * 60_000L))
        assertEquals("2:00 שעות", TimeEstimate.he(119 * 60_000L + 50_000))
    }

    @Test fun coolingStateAndNotificationText() {
        val s = JobState(JobKind.GENERATE, "sample", 0.3f, "עוצר לקירור: הסוללה ב-42.5 מעלות")
        assertTrue(s.cooling)
        assertEquals(com.vidzy.app.ui.COOLING_TEXT, WorkService.progressText(s))
        val t = JobState(JobKind.GENERATE, "sample", 0.3f, "צעד 3 מתוך 10")
        assertFalse(t.cooling)
        assertEquals("צעד 3 מתוך 10", WorkService.progressText(t))
        assertEquals("sample", WorkService.progressText(JobState(JobKind.GENERATE, "sample")))
    }

    @Test fun toolsAreOffTheBottomBar() {
        assertEquals(listOf(Tab.CREATE, Tab.LONG, Tab.VIDEOS, Tab.MODELS, Tab.TOOLS), Tab.BAR)
        assertEquals(Tab.TOOLS, Tab.BENCH.barTab); assertEquals(Tab.TOOLS, Tab.REPORTS.barTab); assertEquals(Tab.VIDEOS, Tab.VIDEOS.barTab); assertEquals(Tab.LONG, Tab.LONG.barTab)
    }
}

/** The result's details file (org.json needs Android, hence Robolectric). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResultMetaTest {
    @Test fun metaRoundTrip() {
        val m = VideoLibrary.Meta("a fox", "wan21_1_3b", false, 1234567L, "draft", "text", 412_000L)
        assertEquals(m, VideoLibrary.parseMeta(VideoLibrary.metaJson(m)))
    }

    @Test fun oldMetaStillReads() {
        val m = VideoLibrary.parseMeta("""{"prompt":"a fox","model":"neodragon","bench":true}""")!!
        assertEquals("a fox", m.prompt); assertEquals("neodragon", m.model); assertTrue(m.bench)
        assertNull(m.seed); assertNull(m.setting); assertNull(m.mode); assertNull(m.totalMs)
        assertNull(VideoLibrary.parseMeta("not json"))
    }

    @Test fun listFallsBackToTheRunRecord() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = VideoLibrary.dir(ctx).apply { deleteRecursively(); mkdirs() }
        java.io.File(dir, "r1.mp4").writeBytes(ByteArray(10))  // no details file (older video)
        val f2 = java.io.File(dir, "r2.mp4").apply { writeBytes(ByteArray(10)) }
        VideoLibrary.writeMeta(f2, "a cat", "wan21_1_3b", seed = 9, setting = "normal", mode = "text", totalMs = 5000)
        val r1 = RunRec("r1", 10, "generate", "neodragon", mapOf("prompt" to "len=5 hash=1", "seed" to 77, "quality" to "DRAFT", "mode" to "text"),
            Status.OK, 31_000, null, null, emptyList(), 0, 0, 0, 0, 0, false)
        val items = VideoLibrary.list(ctx, listOf(r1)).associateBy { it.file.name }
        val old = items.getValue("r1.mp4")
        assertEquals(77L, old.seed); assertEquals("DRAFT", old.setting); assertEquals("text", old.mode); assertEquals(31_000L, old.totalMs)
        assertNull(old.prompt)  // the log only kept a hash
        val new = items.getValue("r2.mp4")
        assertEquals(9L, new.seed); assertEquals("normal", new.setting); assertEquals(5000L, new.totalMs)

        // "שוב" keeps the seed, "וריאציה" takes a new one; nothing to repeat without a prompt.
        val again = com.vidzy.app.ui.recipeOf(new, null)!!
        assertEquals(com.vidzy.app.ui.Recipe("a cat", 9, "wan21_1_3b", "normal", false, false), again)
        assertEquals(555L, com.vidzy.app.ui.recipeOf(new, 555)!!.seed)
        assertNull(com.vidzy.app.ui.recipeOf(old, null))
        dir.deleteRecursively()
    }
}
