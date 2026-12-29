package com.vidzy.app

import com.vidzy.app.engine.GraphKeep
import com.vidzy.app.engine.Prewarm
import com.vidzy.app.engine.QnnRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pinning the MMDiT stages for the whole loop (GraphKeep), and which files keep their page cache. */
class MmditPinTest {
    private val S = GraphKeep.STAGES

    @Test fun loopMarginIsLowerButStillAMargin() {
        assertTrue(GraphKeep.LOOP_MARGIN_MB in 800L..1000L)
        assertTrue(GraphKeep.LOOP_MARGIN_MB < GraphKeep.MARGIN_MB)
        assertEquals(GraphKeep.LOOP_MARGIN_MB, GraphKeep.margin(pinned = true))
        assertEquals(GraphKeep.MARGIN_MB, GraphKeep.margin(pinned = false))
    }

    @Test fun canPinChecksTheLowerMargin() {
        assertTrue(GraphKeep.canPin(2400, false, 1500))     // exactly 900 left
        assertFalse(GraphKeep.canPin(2399, false, 1500))
        assertFalse(GraphKeep.canPin(9000, true, 1500))     // Android says low memory: never
        // The same load would NOT fit under the normal margin: pinning is what lets the third stage in.
        assertFalse(GraphKeep.fits(2400, false, 1500))
        assertTrue(GraphKeep.pinHolds(900, false))
        assertFalse(GraphKeep.pinHolds(899, false))
        assertFalse(GraphKeep.pinHolds(5000, true))
    }

    /**
     * The reference app's residency probe on the S25 Ultra (docs/e2e-budget.md in neodragon-demo):
     * 5119 MB free, then 3157, 2461, 1541 after each stage. Stages counted at ~1.5 GB file size.
     */
    @Test fun referencePhonePinsAllThree() {
        val after = listOf(3157L, 2461L, 1541L)
        var avail = 5119L
        for ((i, s) in S.withIndex()) {
            assertTrue("$s should pin at $avail MB", GraphKeep.canPin(avail, false, 1500))
            avail = after[i]
            assertTrue(GraphKeep.pinHolds(avail, false))
        }
        // With the old 1536 MB rule the third stage could not have stayed.
        assertFalse(GraphKeep.fits(2461, false, 1500))
    }

    @Test fun lessRamFallsBack() {
        // 4000 MB free: s0 (-> ~2500), s1 (-> ~1000): s2 would leave < 900.
        var avail = 4000L; var pinned = 0
        for (s in S) { if (!GraphKeep.canPin(avail, false, 1500)) break; avail -= 1500; pinned++ }
        assertEquals(2, pinned)
    }

    @Test fun pinnedStagesAreNeverVictims() {
        val open = listOf("vaedecsn", "mmdit_s0fs", "mmdit_s1fs", "mmdit_s2fs")
        assertEquals(listOf("vaedecsn"), GraphKeep.victims(open, "quicksrm2x", S, pinned = S.toSet()))
        // Without the pin the stages are candidates again (cycle order).
        assertEquals(4, GraphKeep.victims(open, "quicksrm2x", S).size)
    }

    /** The 6x3 loop: pinned, each stage loads once; apk-14's cycle rule with room for one reloaded 18 times. */
    @Test fun pinnedLoopLoadsEachStageOnce() {
        val open = HashSet<String>(); var loads = 0
        S.forEach { open += it; loads++ }                     // pin before unit 1
        repeat(6) { for (g in S) if (g !in open) { open += g; loads++ } }
        assertEquals(3, loads)
    }

    @Test fun onlyStagesKeepTheirPageCache() {
        for (s in S) assertFalse(GraphKeep.dropPageCache(s))
        for (g in GraphKeep.ONCE_PER_RUN) assertTrue(g, GraphKeep.dropPageCache(g))
        assertTrue(GraphKeep.dropPageCache("vaedecsn"))
    }

    @Test fun everythingBeforeTheLoopIsFreedBeforePinning() {
        for (g in listOf("ssd1bunet", "ssd1bvaedec", "clipl", "clipg", "cliplp", "distilt5f", "ctxadaptfp16", "vaeenc"))
            assertTrue(g, g in GraphKeep.ONCE_PER_RUN)
        for (s in S) assertFalse(s in GraphKeep.ONCE_PER_RUN)
    }
}

/** What the create screen loads ahead of a run. */
class PrewarmTest {
    @Test fun loadsTheFirstFrameGraphsBiggestFirst() {
        assertEquals(listOf("clipg", "ssd1bunet", "clipl", "ssd1bvaedec"),
            Prewarm.graphs(neodragon = true, packReady = true, busy = false, chipOk = true, startImage = false))
    }

    @Test fun startImageNeedsOnlyClipG() {
        assertEquals(listOf("clipg"), Prewarm.graphs(true, true, false, true, startImage = true))
    }

    @Test fun nothingWhenNotApplicable() {
        assertTrue(Prewarm.graphs(neodragon = false, packReady = true, busy = false, chipOk = true, startImage = false).isEmpty())
        assertTrue(Prewarm.graphs(true, packReady = false, busy = false, chipOk = true, startImage = false).isEmpty())
        assertTrue(Prewarm.graphs(true, true, busy = true, chipOk = true, startImage = false).isEmpty())
        assertTrue(Prewarm.graphs(true, true, false, chipOk = false, startImage = false).isEmpty())
    }

    @Test fun prewarmedGraphsAreFreedBeforeTheLoop() {
        for (g in Prewarm.FIRST_FRAME) assertTrue(g in GraphKeep.ONCE_PER_RUN)
    }

    @Test fun states() {
        assertEquals(Prewarm.State.READY, Prewarm.after(4, 4, stopped = false))
        assertEquals(Prewarm.State.READY, Prewarm.after(4, 4, stopped = true))
        assertEquals(Prewarm.State.STOPPED, Prewarm.after(1, 4, stopped = true))
        assertEquals(Prewarm.State.PARTIAL, Prewarm.after(2, 4, stopped = false))
        assertEquals(Prewarm.State.IDLE, Prewarm.after(0, 4, stopped = false))
    }
}

/** Which QNN runtime Neodragon opens (QnnRuntime). */
class QnnRuntimeTest {
    @Test fun matchingRuntimeWhenEverythingAllows() {
        assertEquals(QnnRuntime.NEODRAGON, QnnRuntime.choose(enabled = true, bundled = true, ortQnnUsed = false, crashedBefore = false).version)
    }

    @Test fun appRuntimeOtherwise() {
        val app = BuildConfig.QNN_VERSION
        assertEquals(app, QnnRuntime.choose(enabled = false, bundled = true, ortQnnUsed = false, crashedBefore = false).version)
        assertEquals(app, QnnRuntime.choose(true, bundled = false, ortQnnUsed = false, crashedBefore = false).version)
        // FastWan (ORT QNN EP) already loaded 2.51 in this process: both can't live in one process.
        assertEquals(app, QnnRuntime.choose(true, true, ortQnnUsed = true, crashedBefore = false).version)
        assertEquals(app, QnnRuntime.choose(true, true, false, crashedBefore = true).version)
        // FastWan installed: one runtime for both, so the lab and "continue" need no restart.
        assertEquals(app, QnnRuntime.choose(true, true, false, false, fastWan = true).version)
        assertEquals("2.49.0.260730", QnnRuntime.NEODRAGON)
    }

    @Test fun manifestAsTheFetchScriptWritesIt() {
        val text = """
            # QAIRT 2.49.0.260730 QNN runtime for Neodragon (native/fetch_qnn_runtime.py)
            482082960da62ff10623a0cabfb865335c1914b747ca02a2ac103004e6d29e9f 6000 libQnnHtp.so
            8fb1327f6b2ad7c91ce403f3a0b4987a8aa9eb6f0b17d3b98e1eeb9973012064 6300 libQnnSystem.so
            eb169d51d3ebe7432b381a0a8ea63b8f17b503b280eed897279122cb3b49b168 6700 libQnnHtpV79Stub.so
            3d75bcaa92c0158b042a5efb967a79768bf0311995b1177f5133b943ab42240f 7200 libQnnHtpV79Skel.so
        """.trimIndent()
        val m = QnnRuntime.parseManifest(text)
        assertEquals(4, m.size)
        assertEquals(6300L, m[1].size)
        assertEquals("libQnnHtpV79Skel.so", m[3].name)
        assertTrue(QnnRuntime.complete(m))
        assertFalse(QnnRuntime.complete(m.dropLast(1)))
    }

    @Test fun manifestRejectsPathsAndBadHashes() {
        val bad = listOf("abc 1 libQnnHtp.so", "${"a".repeat(64)} 1 ../libQnnHtp.so", "${"a".repeat(64)} x libQnnHtp.so")
        for (l in bad) assertTrue(l, runCatching { QnnRuntime.parseManifest(l) }.isFailure)
    }
}
