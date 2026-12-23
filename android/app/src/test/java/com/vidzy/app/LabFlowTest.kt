package com.vidzy.app

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.vidzy.app.engine.ModelSpec
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Packs
import com.vidzy.app.lab.Lab
import com.vidzy.app.lab.LabForm
import com.vidzy.app.lab.LabModels
import com.vidzy.app.lab.LabStatus
import com.vidzy.app.lab.LabStore
import com.vidzy.app.log.Runs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lab against the app's real job runner. No model can run on a test machine, which is just the
 * case to check: every model fails, and the lab must still go through all of them and let go.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class LabFlowTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    /** An installed pack as far as the app can see: right names and sizes (empty, sparse files). */
    private fun install(spec: ModelSpec) {
        for (f in spec.files) Packs.file(ctx, spec.id, f.name).let { o ->
            o.parentFile?.mkdirs(); java.io.RandomAccessFile(o, "rw").use { it.setLength(f.size) }
        }
        Packs.file(ctx, spec.id, "manifest.json").writeText(spec.manifestJson())
    }

    private fun waitForTheLab() {
        val end = System.currentTimeMillis() + 60_000
        while (Lab.running != null && System.currentTimeMillis() < end) {
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
            Thread.sleep(20)
        }
        assertNull("the lab is still running", Lab.running)
    }

    @Test fun everyModelGetsItsTurnEvenWhenAllFail() {
        Runs.init(ctx); Jobs.active = null
        Lab.load(ctx); Lab.comparisons = emptyList(); Lab.notes = LabStore.ModelNotes()
        val models = listOf(Models.WAN21, Models.WAN22_5B)
        models.forEach { install(it); assertTrue(it.id, Packs.state(ctx, it.id) is Packs.State.Ready) }
        LabForm.prompt = " a fox "; LabForm.image = null; LabForm.blind = false
        val before = Runs.all().size
        val c = Lab.start(ctx, models.flatMap { LabModels.forModel(it) } + LabModels.forModel(Models.FASTWAN))!!
        // While the lab runs, nothing else may start and no model may be deleted.
        assertTrue(Lab.refuse() != null)
        Jobs.deleteModel(ctx, Models.WAN21.id)
        assertTrue(Packs.state(ctx, Models.WAN21.id) is Packs.State.Ready)
        waitForTheLab()

        val end = Lab.byId(c.id)!!
        assertEquals("a fox", end.prompt)
        assertEquals(listOf(LabStatus.FAILED, LabStatus.FAILED, LabStatus.FAILED), end.items.map { it.status })
        // The first two really went through the job runner and have a report; the third was not installed.
        assertEquals(before + 2, Runs.all().size)
        assertEquals(2, end.items.count { it.runId != null })
        end.items.forEach { assertTrue(it.key, !it.note.isNullOrBlank()) }
        assertNull(Lab.refuse())
        assertNull(Jobs.message)
        models.forEach { Packs.delete(ctx, it.id) }
        Lab.comparisons = emptyList()
    }

    @Test fun hiddenModelsLeaveTheCreateScreenButNeverAllOfThem() {
        Lab.load(ctx); Lab.notes = LabStore.ModelNotes()
        Lab.setHidden(ctx, Models.WAN21.id, true)
        assertTrue(Lab.visible(ctx, Models.creatable).none { it.id == Models.WAN21.id })
        Models.creatable.forEach { Lab.setHidden(ctx, it.id, true) }
        assertEquals(Models.creatable, Lab.visible(ctx, Models.creatable))
        Lab.notes = LabStore.ModelNotes()
    }
}
