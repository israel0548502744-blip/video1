package com.vidzy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalInspectionMode
import com.github.takahirom.roborazzi.captureRoboImage
import com.vidzy.app.post.EditSpec
import com.vidzy.app.post.Format
import com.vidzy.app.post.Frame
import com.vidzy.app.post.Motion
import com.vidzy.app.post.MusicSpec
import com.vidzy.app.post.PostCaps
import com.vidzy.app.post.PostMeta
import com.vidzy.app.post.Smooth
import com.vidzy.app.post.TextOverlay
import com.vidzy.app.post.TextPos
import com.vidzy.app.post.TextSpec
import com.vidzy.app.post.VideoInfo
import com.vidzy.app.post.rgb
import com.vidzy.app.post.toBitmap
import com.vidzy.app.ui.C
import com.vidzy.app.ui.EditorContent
import com.vidzy.app.ui.Song
import com.vidzy.app.ui.TopBar
import com.vidzy.app.ui.VidzyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The editor on a tall page (so all of it is in the picture), and the parts that need Android's classes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h1900dp-xxhdpi")
class EditorScreenshotTest {
    private val info = VideoInfo(512, 320, 49, 24, sound = true)
    private val frames = List(49) { n ->
        Frame(64, 40, IntArray(64 * 40) { i -> val x = i % 64 + n; val v = 60 + (x * 3 + i / 64 * 2) % 150; rgb(v, v, v) }).toBitmap().asImageBitmap()
    }

    @Before fun setUp() { Jobs.active = null; Jobs.message = null }

    private fun shot(name: String, dark: Boolean = true, content: @Composable () -> Unit) {
        C.dark = dark
        captureRoboImage("build/screenshots/$name.png") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                VidzyTheme(dark = dark, animations = false) { Box(Modifier.fillMaxSize().background(C.Bg)) { Column { TopBar("עריכה", {}); content() } } }
            }
        }
    }

    @Test fun editor() = shot("08-editor") {
        EditorContent(info, frames, PostCaps(), 0, "צריך את FastWan, שהופך תמונה לסרטון. אפשר להוריד אותו במסך המודלים.", null, EditSpec(), {}, null, {}, null, {}, {}, {})
    }
    @Test fun editorWithEverything() = shot("08b-editor-full", dark = false) {
        EditorContent(info, frames, PostCaps(listOf(1024 to 640), setOf(2, 4)), 1, null, "a red fox running through snow",
            EditSpec(start = 8, motion = Motion.BOOMERANG, format = Format.TALL_BLUR, smooth = Smooth.SLOW, upscale = 2, text = TextSpec("בוקר טוב!")), {},
            Song(MusicSpec("x", "שיר.mp3", 45f), 190f), {}, null, {}, {}, {})
    }

    @Test fun textIsDrawnWhereItShouldBe() {
        val f = TextOverlay.draw(RuntimeEnvironment.getApplication(), TextSpec("שלום", TextPos.BOTTOM), 540, 960, tall = true)
        val drawn = f.px.indices.filter { f.px[it] ushr 24 > 0 }.map { it / f.w }
        assertTrue("nothing drawn", drawn.isNotEmpty())
        assertTrue("${drawn.min()}..${drawn.max()}", drawn.min() > 960 / 2 && drawn.max() < 960 * 0.8)
    }

    @Test fun whatWasDoneToAVideoIsRemembered() {
        val v = File(File(RuntimeEnvironment.getApplication().cacheDir, "meta").apply { mkdirs() }, "r9.mp4")
        assertEquals(PostMeta(), PostMeta.read(v))
        PostMeta.write(v, "a fox", "neodragon", PostMeta("בומרנג", "r1.mp4", 2))
        assertEquals(PostMeta("בומרנג", "r1.mp4", 2), PostMeta.read(v))
        val m = com.vidzy.app.engine.VideoLibrary.readMeta(v)!!           // the library still reads its own part
        assertEquals("a fox", m.prompt); assertEquals("neodragon", m.model); assertEquals(false, m.bench)
    }
}
