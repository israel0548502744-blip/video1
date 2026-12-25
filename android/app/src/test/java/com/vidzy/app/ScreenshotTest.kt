package com.vidzy.app

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.vidzy.app.log.Crashes
import com.vidzy.app.log.L
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Runs
import com.vidzy.app.log.StageRec
import com.vidzy.app.log.Status
import com.vidzy.app.ui.AppRoot
import com.vidzy.app.ui.C
import com.vidzy.app.ui.VidzyTheme
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every screen with sample data, at Galaxy S25 size, for reviewing the black-and-white design. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ScreenshotTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun shot(name: String, dark: Boolean = true, content: @Composable () -> Unit = { AppRoot() }) {
        C.dark = dark
        captureRoboImage("build/screenshots/$name.png") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                VidzyTheme(dark = dark, animations = false) { Box(Modifier.fillMaxSize()) { content() } }
            }
        }
    }

    private fun stages(scale: Double) = buildList {
        var rss = 310L
        fun s(n: String, ms: Long, grow: Long) { add(StageRec(n, (ms * scale).toLong(), true, rss, rss + grow, 6200 - rss, 6200 - rss - grow, 1)); rss += grow }
        s("טוקנייזרים", 40, 5); s("טעינת distilt5f", 1900, 310); s("מקודדי טקסט", 620, 20)
        s("פריים ראשון (SSD-1B)", 2400, 600); s("קידוד VAE", 300, 40)
        for (u in 0 until 6) s("MMDiT יחידה $u", 2600, if (u == 0) 900 else 0)
        s("פענוח והגדלה", 3100, 150); s("שמירת MP4", 420, 0)
    }

    private fun seed() {
        Runs.clear(); Crashes.clear(); L.clear()
        val t = 1765800000000L
        val f = Runs.file()
        for (i in 0 until 3) f.appendText(RunRec("r1215-21%02d".format(i), t + i * 120_000L, "benchmark", "neodragon",
            mapOf("mode" to "neodragon", "series_index" to i + 1, "series_count" to 3, "cold" to (i == 0), "quality" to "DRAFT", "seed" to 42),
            Status.OK, 0, null, null, stages(if (i == 0) 1.25 else 1.0 + i * 0.03), 2650, 0, i + 1, 81 - i, 80 - i, false)
            .let { it.copy(totalMs = it.stages.sumOf { s -> s.ms }) }.json() + "\n")
        for (i in 0 until 3) f.appendText(RunRec("r1215-20%02d".format(i), t - 900_000L + i * 40_000L, "benchmark", "canary",
            mapOf("mode" to "canary", "series_index" to i + 1, "cold" to (i == 0)), Status.OK, 410L - i * 60, null, null,
            listOf(StageRec("טעינת canary", 380L - i * 60, true, 200, 215, 6000, 5990, 0), StageRec("20 הרצות", 26, true, 215, 215, 5990, 5990, 0, "חציון 1.3 מ\"ש · SNR 58.4 dB")),
            215, 0, 0, 82, 82, false).json() + "\n")
        f.appendText(RunRec("r1215-2210", t + 600_000L, "generate", "neodragon", mapOf("prompt" to "len=41 hash=9f3a01c2", "seed" to 7, "quality" to "NORMAL"),
            Status.FAILED, 31_400, "MMDiT יחידה 2", "OrtException: QNN graph execute failed (error 6031)", stages(1.0).take(8), 3120, 2, 3, 78, 77, false).json() + "\n")
        Crashes.file().appendText("""{"t":${t + 700_000L},"kind":"low_memory","reason":"נסגרה בגלל מחסור בזיכרון","detail":"ApplicationExitInfo: REASON_LOW_MEMORY, importance 125","rss":3410,"pss":3290}""" + "\n")
        Runs.tick.intValue++; Crashes.tick.intValue++
        L.i("app", "start", extra = mapOf("soc" to "SM8750", "ort" to "1.29.0"))
        L.i("bench", "start NEODRAGON x3 (DRAFT), thermal רגיל, battery 81%")
        L.w("memory", "onTrimMemory level 15", extra = mapOf("avail_mb" to 1450))
        L.e("npu", "QNN graph execute failed (error 6031)", run = "r1215-2210")
    }

    @Before fun setUp() {
        seed(); Jobs.active = null; Jobs.message = null; Jobs.pending = null; Jobs.expectMs = null; Jobs.preview = null; Nav.openRun = null
        com.vidzy.app.ui.CreateDraft.pending = null
    }

    /** Past Wan 2.1 draft runs, so the create button can say how long one takes. */
    private fun wanHistory() {
        val t = 1765900000000L
        for ((i, ms) in listOf(412_000L, 455_000L, 398_000L).withIndex())
            Runs.file().appendText(RunRec("r1216-10%02d".format(i), t + i * 600_000L, "generate", "wan21_1_3b",
                mapOf("prompt" to "len=20 hash=0000", "seed" to 42, "preset" to "draft", "mode" to "text"),
                Status.OK, ms, null, null, emptyList(), 2900, 1, 2, 80, 75, false).json() + "\n")
        Runs.tick.intValue++
    }

    private fun checkpoint() = com.vidzy.app.engine.Checkpoint("r1215-2300", "a red fox", 7, "DRAFT", 4, 7,
        FloatArray(2048) { it * 0.5f }, FloatArray(16), FloatArray(4) { 1f },
        listOf(com.vidzy.app.engine.Checkpoint.Lat(16, 1, 2, 2, FloatArray(64) { it.toFloat() })),
        com.vidzy.app.engine.Checkpoint.Lat(16, 7, 2, 2, FloatArray(448)), java.util.Random(7), time = 1765800000000L)

    @Test fun checkpointRoundTrip() {
        val cp = checkpoint()
        val expectNext = java.util.Random(7).nextGaussian()
        com.vidzy.app.engine.Checkpoint.save(ctx, cp)
        val back = com.vidzy.app.engine.Checkpoint.load(ctx)!!
        org.junit.Assert.assertEquals(4, back.nextUnit)
        org.junit.Assert.assertTrue(cp.pooled.contentEquals(back.pooled))
        org.junit.Assert.assertTrue(cp.history[0].d.contentEquals(back.history[0].d))
        org.junit.Assert.assertEquals(expectNext, back.rng.nextGaussian(), 0.0)   // same random sequence goes on
        com.vidzy.app.engine.Checkpoint.clear(ctx)
        org.junit.Assert.assertNull(com.vidzy.app.engine.Checkpoint.load(ctx))
    }

    @Test fun resumeCard() { Nav.tab = Tab.CREATE; Jobs.pending = checkpoint(); shot("01c-resume") }
    @Test fun benchStop() {
        Nav.tab = Tab.BENCH
        Jobs.active = JobState(JobKind.BENCHMARK, "canary", 0.5f, "ריצה 2 מתוך 3", 1, 3)
        shot("04b-bench-running")
    }

    @Test fun create() { Nav.tab = Tab.CREATE; shot("01-create") }
    @Config(sdk = [34], qualifiers = "w360dp-h1900dp-xxhdpi") @Test fun createEstimate() { wanHistory(); Nav.tab = Tab.CREATE; shot("01d-create-estimate") }
    /** "וריאציה" in the gallery: the create screen filled in, nothing started. */
    @Config(sdk = [34], qualifiers = "w360dp-h1900dp-xxhdpi") @Test fun createFromGallery() {
        com.vidzy.app.ui.CreateDraft.pending = com.vidzy.app.ui.Recipe("a lighthouse on a cliff at sunset", 318_204, "wan21_1_3b", "normal", false, false)
        Nav.tab = Tab.CREATE; shot("01e-create-from-gallery")
    }
    @Test fun tools() { Nav.tab = Tab.TOOLS; shot("08-tools") }
    @Test fun createLight() { Nav.tab = Tab.CREATE; shot("01b-create-light", dark = false) }
    @Test fun generating() {
        Nav.tab = Tab.CREATE
        Jobs.active = JobState(JobKind.GENERATE, "mmdit", 0.56f, "יחידה 3 מתוך 6", startedAt = System.currentTimeMillis() - 14_000)
        shot("02-generating")
    }
    /** A Wan run paused for heat, with an estimate from past runs. */
    @Config(sdk = [34], qualifiers = "w360dp-h1900dp-xxhdpi") @Test fun generatingCooling() {
        Nav.tab = Tab.CREATE
        Jobs.expectMs = 420_000
        Jobs.active = JobState(JobKind.GENERATE, "sample", 0.4f, "עוצר לקירור: הסוללה ב-42.4 מעלות",
            startedAt = System.currentTimeMillis() - 150_000, model = "wan21_1_3b")
        shot("02d-generating-cooling")
    }
    /** A Wan run with its rough live preview; the second one still looks like noise after half the steps. */
    @Config(sdk = [34], qualifiers = "w360dp-h1900dp-xxhdpi") @Test fun generatingPreview() {
        Nav.tab = Tab.CREATE
        Jobs.expectMs = 540_000
        Jobs.active = JobState(JobKind.GENERATE, "sample", 0.6f, "צעד 6 מתוך 10 · 48 שניות לצעד",
            startedAt = System.currentTimeMillis() - 330_000, model = "wan21_1_3b")
        val w = 32; val h = 32
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val dx = (x - 19) / 6.0; val dy = (y - 17) / 7.0
            val fox = 170 * kotlin.math.exp(-(dx * dx + dy * dy))
            val r = (70 + 30.0 * y / h + fox).toInt().coerceIn(0, 255); val g = (90 + 40.0 * y / h + fox * 0.5).toInt().coerceIn(0, 255)
            val b = (130 + 50.0 * y / h).toInt().coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        try {
            Jobs.preview = com.vidzy.app.engine.LivePreview(android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888), 6, 10, false)
            shot("02e-generating-preview")
            val rnd = java.util.Random(7)
            val noise = IntArray(w * h) { (0xFF shl 24) or rnd.nextInt(0x1000000) }
            Jobs.preview = com.vidzy.app.engine.LivePreview(android.graphics.Bitmap.createBitmap(noise, w, h, android.graphics.Bitmap.Config.ARGB_8888), 6, 10, true)
            shot("02f-generating-preview-noise")
        } finally { Jobs.preview = null }
    }
    @Test fun generatingImage() {
        Nav.tab = Tab.CREATE
        Jobs.active = JobState(JobKind.GENERATE, "frame", 0.5f, "צעד 2 מתוך 4", startedAt = System.currentTimeMillis() - 4_000,
            model = Jobs.IMAGE_MODEL)
        shot("02c-generating-image")
    }
    @Test fun heatPauseSteps() {
        shot("02b-heat-pause") {
            com.vidzy.app.ui.Section(title = "יוצר סרטון") {
                com.vidzy.app.ui.StepRow("קידוד הטקסט", com.vidzy.app.ui.StepState.DONE)
                com.vidzy.app.ui.StepRow("יצירת התנועה", com.vidzy.app.ui.StepState.ACTIVE, "עוצר לקירור: מתקרר. כדאי לנתק את המטען")
                com.vidzy.app.ui.StepRow("פענוח", com.vidzy.app.ui.StepState.PENDING)
            }
        }
    }
    @Config(sdk = [34], qualifiers = "w360dp-h1900dp-xxhdpi") @Test fun videos() {
        val dir = com.vidzy.app.engine.VideoLibrary.dir(ctx).apply { deleteRecursively(); mkdirs() }
        fun v(id: String, prompt: String?, model: String, bench: Boolean = false, seed: Long? = null, setting: String? = null, ms: Long? = null) {
            val f = java.io.File(dir, "$id.mp4").apply { writeBytes(ByteArray(1_400_000)) }
            if (prompt != null) com.vidzy.app.engine.VideoLibrary.writeMeta(f, prompt, model, bench, seed, setting, "text", ms)
        }
        v("r1218-0910", "חתול כתום ישן על אדן חלון בשמש של בוקר, מצלמה מתקרבת לאט", "wan21_1_3b", seed = 318_204, setting = "draft", ms = 431_000)
        v("r1217-2200", "a red fox running through fresh snow at golden hour", "wan21_1_3b", bench = true)
        v("r1216-1500", null, "neodragon")
        java.io.File(dir, "r1219-0800.png").apply {
            val b = android.graphics.Bitmap.createBitmap(64, 40, android.graphics.Bitmap.Config.ARGB_8888)
            b.eraseColor(android.graphics.Color.GRAY)
            outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            com.vidzy.app.engine.VideoLibrary.writeMeta(this, "a lighthouse on a cliff at sunset", "neodragon")
        }
        Nav.tab = Tab.VIDEOS; shot("07-videos")
    }
    @Test fun videosEmpty() {
        com.vidzy.app.engine.VideoLibrary.dir(ctx).deleteRecursively()
        Nav.tab = Tab.VIDEOS; shot("07b-videos-empty")
    }
    @Test fun models() { Nav.tab = Tab.MODELS; shot("03-models") }
    /** The whole list, with the distilled CPU models (FastWan downloadable, rCM waiting for its upload). */
    @Config(sdk = [34], qualifiers = "w360dp-h3400dp-mdpi") @Test fun modelsAll() { Nav.tab = Tab.MODELS; shot("03d-models-all") }
    @Test fun modelsMessage() {
        Nav.tab = Tab.MODELS; Jobs.message = Jobs.stoppedMessage(JobKind.DOWNLOAD, "בוטל בלחיצה על ביטול"); shot("03c-models-message")
    }
    @Test fun downloading() {
        Nav.tab = Tab.MODELS
        Jobs.active = JobState(JobKind.DOWNLOAD, "mmdit_s1fs.bin", 0.37f, "1712 / 4630 MB", 6, 31)
        shot("03b-downloading")
    }
    @Test fun bench() { Nav.tab = Tab.BENCH; shot("04-bench") }
    @Test fun reports() { Nav.tab = Tab.REPORTS; shot("05-reports") }
    @Test fun reportsSettingsTestMode() {
        // The Wan diagnostic section (save the latent, engine mode) shows only in test mode.
        Prefs.saveDebug(true)
        try { shot("05b-reports-settings-test-mode") { com.vidzy.app.ui.SettingsPane() } } finally { Prefs.saveDebug(false) }
    }
    @Test fun runDetail() { Nav.tab = Tab.REPORTS; Nav.openRun = "r1215-2210"; shot("06-run-detail") }
}
