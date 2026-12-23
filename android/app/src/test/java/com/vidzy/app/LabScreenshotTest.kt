package com.vidzy.app

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.lab.Comparison
import com.vidzy.app.lab.Lab
import com.vidzy.app.lab.LabForm
import com.vidzy.app.lab.LabIdeas
import com.vidzy.app.lab.LabItem
import com.vidzy.app.lab.LabNav
import com.vidzy.app.lab.LabStatus
import com.vidzy.app.lab.LabStore
import com.vidzy.app.lab.Rating
import com.vidzy.app.lab.Verdict
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Runs
import com.vidzy.app.log.Status
import com.vidzy.app.ui.AppRoot
import com.vidzy.app.ui.C
import com.vidzy.app.ui.VidzyTheme
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The model lab's pages with sample data. Tall, so one picture shows a whole page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2400dp-xhdpi")
class LabScreenshotTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun shot(name: String, dark: Boolean = true) {
        C.dark = dark
        captureRoboImage("build/screenshots/$name.png") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                VidzyTheme(dark = dark, animations = false) { Box(Modifier.fillMaxSize()) { AppRoot() } }
            }
        }
    }

    @Before fun sample() {
        Runs.clear(); Jobs.active = null; Jobs.message = null; Jobs.pending = null
        fun run(id: String, model: String, st: Status, ms: Long, t: Long, p: Map<String, Any?>) = Runs.file().appendText(
            RunRec(id, t, "generate", model, p, st, ms, null, null, emptyList(), 5000, 1, 2, 80, 78, false).json() + "\n")
        run("lab1", Models.WAN21.id, Status.OK, 1_428_000, 1, mapOf("preset" to "draft"))
        run("lab2", Models.NEODRAGON.id, Status.OK, 129_000, 2, mapOf("quality" to "DRAFT", "mode" to "text", "resumed_from" to null))
        run("lab3", Models.NEODRAGON.id, Status.THERMAL, 60_000, 3, mapOf("quality" to "DRAFT", "mode" to "text", "resumed_from" to null))
        VideoLibrary.dir(ctx).mkdirs()
        listOf("lab1.mp4", "lab2.mp4").forEach { java.io.File(VideoLibrary.dir(ctx), it).writeBytes(ByteArray(1000)) }
        val items = listOf(
            LabItem(Models.WAN21.id, LabStatus.OK, "lab1", "lab1.mp4", 1_428_000, 190_000, 256, 256, 17, 5100, 3, 41.2f),
            LabItem(Models.NEODRAGON.id, LabStatus.OK, "lab2", "lab2.mp4", 129_000, 0, 512, 320, 49, 3400, 2, 38f),
            LabItem(Models.NEODRAGON.id + ":image", LabStatus.FAILED, "lab3", null, 4_000, note = "היצירה נכשלה בשלב \"טעינה\". הפרטים במסך דוחות"))
        Lab.load(ctx)
        Lab.comparisons = listOf(
            Comparison("c1", 1797800000000, LabIdeas.scenes[0].ideas[0].prompt, 42, true, items, winner = Models.NEODRAGON.id),
            Comparison("c2", 1797700000000, LabIdeas.scenes[1].ideas[3].prompt, 7, true, items.take(2), blind = true))
        Lab.notes = LabStore.ModelNotes(mapOf(Models.NEODRAGON.id to Rating(Verdict.KEEP, "מהיר וחלק", 1), Models.WAN21.id to Rating(Verdict.BAD, "", 1)), setOf(Models.WAN22_5B.id))
        LabForm.prompt = LabIdeas.scenes[0].ideas[0].prompt
        Nav.tab = Tab.CREATE
    }

    @After fun clean() {
        LabNav.page = null; Lab.running = null; Lab.comparisons = emptyList(); Lab.notes = LabStore.ModelNotes(); LabForm.prompt = ""
        Jobs.active = null; Runs.clear(); C.dark = true
    }

    @Test fun home() { LabNav.page = LabNav.Page.Home; shot("08-lab") }
    @Test fun homeLight() { LabNav.page = LabNav.Page.Home; shot("08b-lab-light", dark = false) }
    @Test fun result() { LabNav.page = LabNav.Page.Result("c1"); shot("08c-lab-result") }
    @Test fun blind() { LabNav.page = LabNav.Page.Result("c2"); shot("08d-lab-blind") }
    @Test fun models() { LabNav.page = LabNav.Page.Models; shot("08e-lab-models") }
    @Test fun running() {
        val c = Lab.comparisons[0]
        Lab.running = c.copy(winner = null, items = listOf(c.items[0], LabItem(Models.NEODRAGON.id, LabStatus.RUNNING), LabItem(Models.NEODRAGON.id + ":image")))
        Jobs.active = JobState(JobKind.GENERATE, "mmdit", 0.56f, "יחידה 3 מתוך 6", startedAt = System.currentTimeMillis() - 74_000)
        LabNav.page = LabNav.Page.Result("c1"); shot("08f-lab-running")
    }
}
