package com.vidzy.app

import com.vidzy.app.engine.Availability
import com.vidzy.app.engine.Backend
import com.vidzy.app.engine.ModelSpec
import com.vidzy.app.engine.Models
import com.vidzy.app.lab.Comparison
import com.vidzy.app.lab.ImageUse
import com.vidzy.app.lab.LabHost
import com.vidzy.app.lab.LabIdeas
import com.vidzy.app.lab.LabItem
import com.vidzy.app.lab.LabModels
import com.vidzy.app.lab.LabQueue
import com.vidzy.app.lab.LabState
import com.vidzy.app.lab.LabStats
import com.vidzy.app.lab.LabStatus
import com.vidzy.app.lab.LabStore
import com.vidzy.app.lab.LabSummary
import com.vidzy.app.lab.Rating
import com.vidzy.app.lab.Verdict
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Status
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model lab: queue, statistics, storage and texts. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class LabTest {
    // ---- queue -----------------------------------------------------------------------------

    /** Records what happens in order, and fails the test if two models are ever loaded at once. */
    private class FakeHost(val results: Map<String, LabStatus> = emptyMap(), val cool: Boolean = true, val boom: String? = null,
                           val during: (String) -> Unit = {}) : LabHost {
        val log = mutableListOf<String>()
        private var loaded: String? = null
        override suspend fun freeModels() { loaded = null; log += "free" }
        override suspend fun coolDown(giveUp: () -> Boolean): Boolean { log += "cool"; return cool }
        override suspend fun run(c: Comparison, item: LabItem): LabItem {
            assertNull(loaded); loaded = item.key; log += item.key
            during(item.key)
            if (item.key == boom) throw IllegalStateException("התקלקל")
            return item.copy(status = results[item.key] ?: LabStatus.OK, ms = 1000)
        }
    }

    private fun comparison(vararg keys: String) = Comparison("c1", 1L, "a fox", 7L, true, keys.map { LabItem(it) })
    private fun statuses(c: Comparison) = c.items.map { it.status }

    @Test fun runsOneAfterAnotherAndFreesMemoryBetween() = runBlocking {
        val h = FakeHost()
        val seen = mutableListOf<Comparison>()
        val end = LabQueue(h) { seen += it }.run(comparison("a", "b"))
        assertEquals(listOf("free", "cool", "a", "free", "cool", "b", "free"), h.log)
        assertEquals(listOf(LabStatus.OK, LabStatus.OK), statuses(end))
        assertTrue(end.done)
        assertTrue(seen.all { c -> c.items.count { it.status == LabStatus.RUNNING } <= 1 })
    }

    @Test fun aFailureDoesNotStopTheRest() = runBlocking {
        val end = LabQueue(FakeHost(mapOf("a" to LabStatus.FAILED, "c" to LabStatus.THERMAL), boom = "b")) {}.run(comparison("a", "b", "c", "d"))
        assertEquals(listOf(LabStatus.FAILED, LabStatus.FAILED, LabStatus.THERMAL, LabStatus.OK), statuses(end))
        assertEquals("התקלקל", end.items[1].note)
    }

    @Test fun stopEndsTheComparison() = runBlocking {
        lateinit var q: LabQueue
        val h = FakeHost(mapOf("b" to LabStatus.CANCELLED), during = { if (it == "b") q.stop() })
        q = LabQueue(h) {}
        val end = q.run(comparison("a", "b", "c"))
        assertEquals(listOf(LabStatus.OK, LabStatus.CANCELLED, LabStatus.SKIPPED), statuses(end))
        assertFalse("c" in h.log)
    }

    @Test fun cancelFromAnywhereElseStopsTooButSkipGoesOn() = runBlocking {
        assertEquals(listOf(LabStatus.CANCELLED, LabStatus.SKIPPED),
            statuses(LabQueue(FakeHost(mapOf("a" to LabStatus.CANCELLED))) {}.run(comparison("a", "b"))))
        lateinit var q: LabQueue
        q = LabQueue(FakeHost(mapOf("a" to LabStatus.CANCELLED), during = { if (it == "a") q.skip() })) {}
        assertEquals(listOf(LabStatus.SKIPPED, LabStatus.OK), statuses(q.run(comparison("a", "b"))))
    }

    @Test fun skipCountsOnlyForItsOwnModel() = runBlocking {
        // Skip pressed just as "a" finished by itself: "b" must still run.
        lateinit var q: LabQueue
        q = LabQueue(FakeHost(during = { if (it == "a") q.skip() })) {}
        assertEquals(listOf(LabStatus.OK, LabStatus.OK), statuses(q.run(comparison("a", "b"))))
    }

    @Test fun aPhoneThatIsTooHotStopsEverything() = runBlocking {
        val h = FakeHost(cool = false)
        assertEquals(listOf(LabStatus.THERMAL, LabStatus.SKIPPED), statuses(LabQueue(h) {}.run(comparison("a", "b"))))
        assertFalse("a" in h.log)
    }

    @Test fun retryRunsOnlyWhatDidNotFinish() = runBlocking {
        val c = Comparison("c1", 1L, "p", 1L, true, listOf(LabItem("a", LabStatus.OK, ms = 5), LabItem("b", LabStatus.KILLED, note = "x"), LabItem("c", LabStatus.SKIPPED)))
        val h = FakeHost()
        val end = LabQueue(h) {}.run(c.retry())
        assertFalse("a" in h.log)
        assertEquals(5L, end.items[0].ms)
        assertNull(end.items[1].note)
        assertEquals(listOf(LabStatus.OK, LabStatus.OK, LabStatus.OK), statuses(end))
    }

    // ---- model list ------------------------------------------------------------------------

    @Test fun everyModelTheCreateScreenOffersIsInTheLab() {
        for (m in Models.creatable) assertTrue(m.id, LabModels.forModel(m).isNotEmpty())
        val keys = LabModels.entries().map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        keys.forEach { assertEquals(it, LabModels.entry(it)?.key) }
    }

    @Test fun aNewModelWithPresetsNeedsNoLabCode() {
        val new = Models.WAN21.copy(id = "new_wan", short = "חדש")
        val e = LabModels.forModel(new).single()
        assertEquals("new_wan", e.key)
        assertEquals("draft", e.runner.setting(new, true)?.value)
        assertEquals("normal", e.runner.setting(new, false)?.value)
        assertEquals(new.subtitle, LabModels.about(new))
    }

    @Test fun aModelWithoutAnEngineIsNotRunnable() {
        assertTrue(LabModels.forModel(Models.MOBILEWAN).isEmpty())
        val noEngine = ModelSpec("x", "X", subtitle = "s", backend = Backend.NPU, availability = Availability.DOWNLOAD, status = "", license = "")
        assertTrue(LabModels.forModel(noEngine).isEmpty())
    }

    @Test fun fastWanNeedsAnImage() = assertEquals(ImageUse.REQUIRED, LabModels.forModel(Models.FASTWAN).single().runner.image)

    // ---- what happened on this phone -------------------------------------------------------

    private fun run(model: String, status: Status, ms: Long = 1000, start: Long = 0, params: Map<String, Any?> = emptyMap(), stage: String? = null) =
        RunRec("r$start", start, "generate", model, params, status, ms, stage, null, emptyList(), 0, 0, 0, 0, 0, false)

    @Test fun stateSaysWhatReallyHappened() {
        val e = LabModels.forModel(Models.WAN21).single()
        assertEquals(LabState.NOT_TRIED, LabStats.of(e, listOf(run("other", Status.OK))).state)
        assertEquals(LabState.NOT_TRIED, LabStats.of(e, listOf(run(e.spec.id, Status.CANCELLED))).state)
        assertEquals(LabState.WORKED, LabStats.of(e, listOf(run(e.spec.id, Status.OK))).state)
        assertEquals(LabState.FAILED, LabStats.of(e, listOf(run(e.spec.id, Status.THERMAL))).state)
        val mixed = LabStats.of(e, listOf(run(e.spec.id, Status.FAILED, start = 2, stage = "דגימה"), run(e.spec.id, Status.OK, start = 1)))
        assertEquals(LabState.MIXED, mixed.state)
        assertTrue(mixed.lastError!!.contains("דגימה"))
    }

    @Test fun neodragonImagesAndVideosAreCountedApart() {
        val (video, image) = LabModels.forModel(Models.NEODRAGON)
        val id = Models.NEODRAGON.id
        val runs = listOf(
            run(id, Status.OK, 100_000, 1, mapOf("mode" to "text", "resumed_from" to null)),
            run(id, Status.OK, 120_000, 2, mapOf("mode" to "image", "resumed_from" to null)),  // a video that started from an image
            run(id, Status.FAILED, 7_000, 3, mapOf("mode" to "image")))                          // image mode
        assertEquals(2, LabStats.of(video, runs).ok)
        assertEquals(LabState.FAILED, LabStats.of(image, runs).state)
        // The same after the record went through the report file.
        val read = runs.map { RunRec.parse(it.json())!! }
        assertEquals(2, LabStats.of(video, read).ok)
        assertEquals(0, LabStats.of(image, read).ok)
    }

    @Test fun timeEstimateUsesOnlyTheSameQuality() {
        val e = LabModels.forModel(Models.WAN21).single()
        val runs = listOf(run(e.spec.id, Status.OK, 60_000, 1, mapOf("preset" to "draft")), run(e.spec.id, Status.OK, 600_000, 2, mapOf("preset" to "normal")))
        assertEquals(60_000L, LabStats.of(e, runs, e.runner.setting(e.spec, true)).typicalMs)
        assertEquals(600_000L, LabStats.of(e, runs, e.runner.setting(e.spec, false)).typicalMs)
        assertEquals(60_000L to 1, LabSummary.estimate(listOf(60_000L, null)))
    }

    // ---- storage ---------------------------------------------------------------------------

    private fun tempStore() = java.nio.file.Files.createTempDirectory("lab").toFile().let { it to LabStore(java.io.File(it, "lab")) }

    @Test fun comparisonsSurviveARestart() {
        val (dir, s) = tempStore()
        assertEquals(emptyList<Comparison>(), s.loadComparisons())
        val c = Comparison("c9", 9L, "חתול \"מצחיק\"\n", 42L, false, listOf(
            LabItem("a", LabStatus.OK, "r1", "r1.mp4", 65_000, 3_000, 480, 832, 17, 5100, 2, 38.5f, "הערה"),
            LabItem("b", LabStatus.RUNNING), LabItem("c", LabStatus.WAITING)), "c9.jpg", true, "a")
        s.saveComparisons(listOf(c))
        val back = LabStore(java.io.File(dir, "lab")).loadComparisons().single()
        assertEquals(c.items[0], back.items[0])
        assertEquals(c.copy(items = emptyList()), back.copy(items = emptyList()))
        // Cut off by a restart: said so, and offered again.
        assertEquals(listOf(LabStatus.OK, LabStatus.KILLED, LabStatus.SKIPPED), statuses(back))
        assertTrue(back.items[2].batteryC.isNaN())
        dir.deleteRecursively()
    }

    @Test fun ratingsAndHiddenModelsSurviveARestart() {
        val (dir, s) = tempStore()
        val n = LabStore.ModelNotes(mapOf("a" to Rating(Verdict.BAD, "רועד", 5L), "b" to Rating(null, "רק הערה", 6L)), setOf("a", "x"))
        s.saveModels(n)
        assertEquals(n, LabStore(java.io.File(dir, "lab")).loadModels())
        dir.deleteRecursively()
    }

    @Test fun aDamagedFileIsSetAside() {
        val (dir, s) = tempStore()
        s.saveModels(LabStore.ModelNotes(hidden = setOf("a")))
        s.file("models.json").writeText("{half a fi")
        assertEquals(LabStore.ModelNotes(), s.loadModels())
        assertTrue(s.file("models.json.bad").exists())
        dir.deleteRecursively()
    }

    // ---- texts -----------------------------------------------------------------------------

    @Test fun summaryGroupsByVerdict() {
        fun row(k: String, v: Verdict?, note: String = "", hidden: Boolean = false) = LabSummary.Row(k, "מודל $k", v, note, "רץ עד הסוף בטלפון הזה", 90_000, 2, 3L shl 30, hidden)
        val t = LabSummary.text(listOf(row("a", Verdict.BAD, "מטושטש", true), row("b", Verdict.KEEP), row("c", null)), 3, "Galaxy", "18")
        assertTrue(t, t.indexOf("להשאיר:") < t.indexOf("לא טוב, אפשר להוריד:"))
        assertTrue(t, t.contains("[a]") && t.contains("הערה: מטושטש") && t.contains("מוסתר") && t.contains("3.0 GB") && t.contains("ניצח ב-2"))
        assertTrue(t, t.contains("עוד לא דורג"))
        assertFalse(t, t.contains("לא בטוח:"))
    }

    private fun assertFalse(m: String, b: Boolean) = assertTrue(m, !b)

    @Test fun blindOrderIsMixedStableAndOpensAfterAPick() {
        val c = Comparison("c1223-101500", 1L, "p", 1L, true, ('a'..'f').map { LabItem(it.toString()) }, blind = true)
        assertEquals(LabSummary.order(c), LabSummary.order(c))
        assertTrue(LabSummary.order(c) != c.items)
        assertEquals(c.items.toSet(), LabSummary.order(c).toSet())
        assertEquals(c.items, LabSummary.order(c.copy(winner = "a")))
        assertEquals("תוצאה ב'", LabSummary.blindName(1))
    }

    @Test fun sharedFilesAreNotCountedAsFreed() =
        assertEquals(LabSummary.Freed(1500, 3600), LabSummary.freed(listOf(1000L to 1L, 3600L to 2L, 500L to 1L)))

    @Test fun ideasAreEnglishAndStylesAreVisibleAndRemovable() {
        for (i in (LabIdeas.scenes + LabIdeas.edits).flatMap { it.ideas } + LabIdeas.styles) {
            assertFalse(i.he, com.vidzy.app.ui.Txt.hasHebrew(i.prompt))
            assertTrue(i.prompt, com.vidzy.app.ui.Txt.hasHebrew(i.he))
        }
        val s = LabIdeas.styles[0]
        val with = LabIdeas.toggleStyle("a fox", s)
        assertEquals("a fox, ${s.prompt}", with)
        assertTrue(LabIdeas.hasStyle(with, s))
        assertEquals("a fox", LabIdeas.toggleStyle(with, s))
        val all = LabIdeas.scenes.flatMap { it.ideas }
        repeat(50) { assertTrue(LabIdeas.surprise(LabIdeas.scenes, all[0].prompt).prompt != all[0].prompt) }
    }
}
