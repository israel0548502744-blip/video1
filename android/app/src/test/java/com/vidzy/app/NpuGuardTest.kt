package com.vidzy.app

import com.vidzy.app.engine.GraphKeep
import com.vidzy.app.engine.ThermalGuard
import com.vidzy.app.engine.ThermalGuard.Action
import com.vidzy.app.engine.ThermalGuard.Wait
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Neodragon's NPU heat limits (phone report, apk-14) and the reduced-pace fallback. */
class NpuHeatTest {
    private val G = ThermalGuard
    private val NPU = ThermalGuard.NPU
    private fun r(c: Float, charging: Boolean = false, head: Float = 0.5f, status: Int = 0) = ThermalGuard.Reading(c, charging, head, status)

    @Test fun phoneReportNoLongerPauses() {
        // The two stopped runs: status 2 (MODERATE), headroom 0.96, battery 40 °C, not charging.
        val report = r(40f, head = 0.96f, status = 2)
        assertEquals(Action.RUN, G.decide(report, false, NPU))
        // The default limits (Wan) still pause there: unchanged.
        assertEquals(Action.PAUSE, G.decide(report, false))
    }

    @Test fun pausesOnlyNearRealThrottling() {
        assertEquals(Action.RUN, G.decide(r(30f, head = 0.99f), false, NPU))
        assertEquals(Action.PAUSE, G.decide(r(30f, head = 1.0f), false, NPU))
        assertEquals(Action.RUN, G.decide(r(30f, status = 2), false, NPU))
        assertEquals(Action.PAUSE, G.decide(r(30f, status = 3), false, NPU))
        assertEquals(Action.STOP, G.decide(r(30f, status = 4), false, NPU))
        assertEquals(Action.RUN, G.decide(r(30f, head = Float.NaN, status = 2), false, NPU))
    }

    @Test fun batterySafetyNetIsHigh() {
        assertEquals(Action.RUN, G.decide(r(44.9f), false, NPU))
        assertEquals(Action.PAUSE, G.decide(r(45f), false, NPU))
        assertEquals(Action.RUN, G.decide(r(42.9f, charging = true), false, NPU))
        assertEquals(Action.PAUSE, G.decide(r(43f, charging = true), false, NPU))
    }

    @Test fun npuHysteresis() {
        assertEquals(Action.PAUSE, G.decide(r(30f, head = 0.96f), true, NPU))
        assertEquals(Action.RUN, G.decide(r(30f, head = 0.94f), true, NPU))
        assertEquals(Action.PAUSE, G.decide(r(30f, status = 3), true, NPU))
        assertEquals(Action.RUN, G.decide(r(30f, status = 2), true, NPU))
        assertEquals(Action.PAUSE, G.decide(r(42f), true, NPU))
        assertEquals(Action.RUN, G.decide(r(41.9f), true, NPU))
    }

    @Test fun timeoutSlowsDownInsteadOfStopping() {
        val hot = r(30f, status = 3)
        assertEquals(Wait.KEEP_WAITING, G.whileWaiting(hot, NPU, 60_000, 180_000, slowOnTimeout = true))
        assertEquals(Wait.SLOW_DOWN, G.whileWaiting(hot, NPU, 180_000, 180_000, slowOnTimeout = true))
        assertEquals(Wait.GO_ON, G.whileWaiting(r(30f, status = 2), NPU, 180_000, 180_000, slowOnTimeout = true))
        // Critical heat still stops, slow mode or not.
        assertEquals(Wait.STOP_HOT, G.whileWaiting(r(30f, status = 4), NPU, 0, 180_000, slowOnTimeout = true))
    }

    @Test fun wanStillStopsAfterTheWait() {
        val hot = r(43f)
        assertEquals(Wait.KEEP_WAITING, G.whileWaiting(hot, ThermalGuard.DEFAULT, 299_999, 300_000, slowOnTimeout = false))
        assertEquals(Wait.STOP_TIMEOUT, G.whileWaiting(hot, ThermalGuard.DEFAULT, 300_000, 300_000, slowOnTimeout = false))
    }

    @Test fun reasonUsesTheLimits() {
        assertEquals("מתקרר", G.reason(r(40f, head = 0.96f), NPU))
        assertEquals("הטלפון קרוב להאטה", G.reason(r(40f, head = 0.96f)))
        assertEquals("חום גבוה", G.reason(r(30f, status = 3), NPU))
    }
}

/** Which loaded NPU graphs stay and which close (GraphKeep). */
class GraphKeepTest {
    private val S = listOf("mmdit_s0fs", "mmdit_s1fs", "mmdit_s2fs")

    @Test fun fitsAboveTheMargin() {
        // 4 GB free, a 1.5 GB stage: 2.5 GB left >= 1.5 GB margin.
        assertTrue(GraphKeep.fits(4000, false, 1500))
        assertTrue(GraphKeep.fits(3036, false, 1500))   // exactly the margin
        assertFalse(GraphKeep.fits(3035, false, 1500))
        assertFalse(GraphKeep.fits(9000, true, 1500))   // Android says low memory: never
        assertEquals(1536L, GraphKeep.MARGIN_MB)
    }

    @Test fun keepAfterUse() {
        assertTrue(GraphKeep.keepAfterUse(1536, false))
        assertFalse(GraphKeep.keepAfterUse(1535, false))
        assertFalse(GraphKeep.keepAfterUse(8000, true))
    }

    @Test fun otherGraphsCloseFirstOldestFirst() {
        val open = listOf("cliplp", "mmdit_s0fs", "vaeenc", "mmdit_s1fs")
        assertEquals(listOf("cliplp", "vaeenc", "mmdit_s1fs", "mmdit_s0fs"), GraphKeep.victims(open, "mmdit_s2fs", S))
    }

    @Test fun cycleClosesTheOneNeededLast() {
        // Loading s2: s0 is needed right after, s1 last -> close s1 first.
        assertEquals(listOf("mmdit_s1fs", "mmdit_s0fs"), GraphKeep.victims(listOf("mmdit_s0fs", "mmdit_s1fs"), "mmdit_s2fs", S))
        // Loading s0 (next unit): s1 is next, s2 last -> close s2 first.
        assertEquals(listOf("mmdit_s2fs", "mmdit_s1fs"), GraphKeep.victims(listOf("mmdit_s1fs", "mmdit_s2fs"), "mmdit_s0fs", S))
    }

    @Test fun noCycleIsPlainLru() {
        assertEquals(listOf("a", "b", "c"), GraphKeep.victims(listOf("a", "b", "x", "c"), "x", emptyList()))
    }

    @Test fun needUsesTheMeasuredCostWhenLarger() {
        assertEquals(1480L, GraphKeep.needMb(1480, null))
        assertEquals(1480L, GraphKeep.needMb(1480, 900))
        assertEquals(1700L, GraphKeep.needMb(1480, 1700))
    }

    /** Simulates the 6x3 MMDiT loop with room for two stages: the cycle order loads less than LRU. */
    @Test fun cycleBeatsLruWithRoomForTwo() {
        fun loads(cycleAware: Boolean): Int {
            val open = ArrayList<String>(); var n = 0
            repeat(6) { for (g in S) {
                if (g in open) { open.remove(g); open.add(g); continue }
                if (open.size == 2) open.remove(GraphKeep.victims(open, g, if (cycleAware) S else emptyList()).first())
                open.add(g); n++
            } }
            return n
        }
        assertEquals(18, loads(false))   // LRU: every call reloads
        assertTrue("cycle-aware loads ${loads(true)}", loads(true) <= 11)
    }

    /** Free RAM never goes below the margin because of a kept graph (simulated memory). */
    @Test fun keptGraphsNeverPushBelowTheMargin() {
        for (startFree in listOf(2500L, 3000L, 3500L, 4000L, 5000L, 7000L)) {
            var free = startFree
            val open = LinkedHashMap<String, Long>()
            repeat(6) { for (g in S) {
                if (g in open) continue
                for (v in GraphKeep.victims(open.keys.toList(), g, S)) {
                    if (GraphKeep.fits(free, false, 1500)) break
                    free += open.remove(v)!!
                }
                val wasEmpty = open.isEmpty()
                free -= 1500; open[g] = 1500
                if (!wasEmpty) assertTrue("start $startFree: free $free after loading $g with others kept", free >= GraphKeep.MARGIN_MB)
            } }
        }
    }
}
