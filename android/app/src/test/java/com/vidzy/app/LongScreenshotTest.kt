package com.vidzy.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import com.github.takahirom.roborazzi.captureRoboImage
import com.vidzy.app.longvideo.LongVideo
import com.vidzy.app.longvideo.Step
import com.vidzy.app.longvideo.Story
import com.vidzy.app.post.Frame
import com.vidzy.app.post.clamp255
import com.vidzy.app.post.rgb
import com.vidzy.app.post.toBitmap
import com.vidzy.app.ui.AppRoot
import com.vidzy.app.ui.C
import com.vidzy.app.ui.RedoText
import com.vidzy.app.ui.Section
import com.vidzy.app.ui.VidzyTheme
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every page of the long video, tall enough to show all of it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h1300dp-xhdpi")
class LongScreenshotTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val he = listOf("השועל עומד בשלג ומסתכל סביב", "הוא רואה בלון אדום בין העצים", "השועל הולך לאט אל הבלון", "הוא קופץ ונוגע בחוט", "הבלון עולה והשועל מסתכל עליו")
    private val en = listOf("the fox stands still and looks around", "the fox turns its head toward a red balloon between the trees", "the fox walks slowly toward the balloon",
        "the fox jumps up and touches the string", "the balloon rises and the fox looks up at it")

    private fun shot(name: String, dark: Boolean = true, content: @Composable () -> Unit = { AppRoot() }) {
        C.dark = dark
        captureRoboImage("build/screenshots/$name.png") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                VidzyTheme(dark = dark, animations = false) { Box(Modifier.fillMaxSize().background(C.Bg)) { content() } }
            }
        }
    }

    @Before fun setUp() {
        Jobs.active = null; Jobs.message = null; Jobs.pending = null; Nav.tab = Tab.LONG; LongVideo.open = null
        LongVideo.store(ctx); LongVideo.stories.forEach { LongVideo.delete(ctx, it.id) }
    }
    @After fun tidy() { Nav.tab = Tab.CREATE; Jobs.active = null; LongVideo.stories.forEach { LongVideo.put(ctx, it.copy(step = Step.STOPPED)); LongVideo.delete(ctx, it.id) } }

    private fun picture(n: Int) = Frame(128, 80, IntArray(128 * 80) { i ->
        val x = i % 128; val y = i / 128
        val hill = 45 + 12 * kotlin.math.sin((x + n * 25) / 20.0)
        val fox = (x - 30 - n * 15) * (x - 30 - n * 15) + (y - 50) * (y - 50) < 90
        val v = if (fox) 40f else if (y > hill) 215f else 120f + y
        rgb(clamp255(v), clamp255(v), clamp255(v))
    })

    private fun story(ready: Int, step: Step, seconds: Int = 10, note: String? = null): Story {
        val s0 = Story.new("t$seconds$ready${step.name}", 5L + ready, "שועל קטן מוצא בלון אדום ביער מושלג", seconds, false, false, 7)
        val s = s0.copy(step = step, note = note, scene = "a small red fox with a blue scarf, snowy forest, soft morning light",
            parts = s0.parts.mapIndexed { i, p -> p.copy(he = he[i % 5], en = en[i % 5], made = i < ready, ms = 118_000, frames = if (i == 0) 49 else 48) })
        LongVideo.put(ctx, s)
        val st = LongVideo.store(ctx)
        for (i in 0 until ready) {
            st.last(s.id, i).outputStream().use { picture(i).toBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            st.video(s.id, i).writeBytes(ByteArray(9))
        }
        if (ready > 0) st.joined(s.id).writeBytes(ByteArray(9))
        return s
    }
    private fun page(s: Story) { LongVideo.open = s.id }

    @Test fun start() = shot("10-long-start")
    @Test fun startWithOld() { story(5, Step.DONE); story(2, Step.STOPPED); story(0, Step.REVIEW, 20); shot("10b-long-start-list", dark = false) }
    @Test fun ask() { page(story(0, Step.ASK)); shot("11-long-ask") }
    @Test fun review() { page(story(0, Step.REVIEW)); shot("12-long-review") }
    @Test fun alone() {
        val s = Story.new("alone", 1, "רעיון", 10, false, false, 1).copy(step = Step.REVIEW); LongVideo.put(ctx, s); page(s); shot("12b-long-alone")
    }
    @Test fun making() {
        page(story(2, Step.MAKING))
        Jobs.active = JobState(JobKind.LONG, "mmdit", 0.52f, "יוצר את התנועה", 2, 5)
        shot("13-long-making")
    }
    @Test fun stopped() { page(story(3, Step.STOPPED, note = "הטלפון חם מדי. כדאי לחכות שיתקרר")); shot("14-long-stopped") }
    @Test fun done() { page(story(5, Step.DONE)); shot("15-long-done") }
    @Test fun redo() = shot("15b-long-redo") {
        androidx.compose.foundation.layout.Column { Section { RedoText(he[2], 2, false, {}, en[2]) {} }; Section { RedoText(he[2], 2, true, {}, en[2]) {} } }
    }
}
