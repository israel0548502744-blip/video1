package com.vidzy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import com.github.takahirom.roborazzi.captureRoboImage
import com.vidzy.app.engine.LivePreview
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.WanSelfTest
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
import java.io.File
import java.util.Random

/** The create screen with a live preview, for reviewing the look (like ScreenshotTest). Tall, so the whole progress card is in the picture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h1250dp-xxhdpi")
class LivePreviewShots {
    private fun shot(name: String, dark: Boolean = true) {
        C.dark = dark
        captureRoboImage("build/screenshots/$name.png") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                VidzyTheme(dark = dark, animations = false) { Box(Modifier.fillMaxSize()) { AppRoot() } }
            }
        }
    }

    /** Real Wan output (the self-test's reference), stretched smoothly to w×h. */
    private fun fox(w: Int, h: Int): ByteArray {
        val f = listOf(File("src/main/assets/${WanSelfTest.ASSET}"), File("app/src/main/assets/${WanSelfTest.ASSET}")).first { it.isFile }
        val b = f.readBytes(); val n = WanSelfTest.SIDE
        fun at(x: Int, y: Int, c: Int) = (b[(y.coerceIn(0, n - 1) * n + x.coerceIn(0, n - 1)) * 3 + c].toInt() and 0xFF).toFloat()
        return ByteArray(w * h * 3) { i ->
            val p = i / 3; val c = i % 3
            val fx = (p % w + 0.5f) * n / w - 0.5f; val fy = (p / w + 0.5f) * n / h - 0.5f
            val x = kotlin.math.floor(fx).toInt(); val y = kotlin.math.floor(fy).toInt(); val dx = fx - x; val dy = fy - y
            ((at(x, y, c) * (1 - dx) + at(x + 1, y, c) * dx) * (1 - dy) + (at(x, y + 1, c) * (1 - dx) + at(x + 1, y + 1, c) * dx) * dy).toInt().toByte()
        }
    }

    @Before fun start() {
        Jobs.message = null; Jobs.pending = null; Nav.openRun = null; Nav.tab = Tab.CREATE
        LivePreview.begin(true)
        Jobs.active = JobState(JobKind.GENERATE, "sample", 0.4f, "צעד 4 מתוך 10 · 52 שניות לצעד", startedAt = System.currentTimeMillis() - 214_000, model = Models.WAN21.id)
    }
    @After fun stop() { LivePreview.end(); Jobs.active = null }

    @Test fun wan() { LivePreview.listener("t").onPreview(fox(256, 256), 256, 256, 1, 4, 10); shot("02d-live-preview") }
    @Test fun wanLight() { LivePreview.listener("t").onPreview(fox(256, 256), 256, 256, 1, 4, 10); shot("02e-live-preview-light", dark = false) }
    @Test fun tall() { LivePreview.listener("t").onPreview(fox(120, 208), 120, 208, 1, 8, 20); shot("02f-live-preview-tall") }
    @Test fun noise() {
        val l = LivePreview.listener("t")
        for (s in listOf(2, 4)) l.onPreview(ByteArray(256 * 256 * 3).also { Random(s.toLong()).nextBytes(it) }, 256, 256, 1, s, 10)
        shot("02g-live-preview-noise")
    }
}
