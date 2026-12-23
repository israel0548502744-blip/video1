package com.vidzy.app

import com.vidzy.app.engine.DType
import com.vidzy.app.engine.GraphSpec
import com.vidzy.app.engine.IoSpec
import com.vidzy.app.engine.VideoEncoder
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.post.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The JDK's own GIF decoder. Android's class path has no javax.imageio or java.awt to compile
 * against, but the JVM the tests run on has them, so they are reached by reflection.
 */
private object JdkGif {
    private fun c(n: String) = Class.forName(n)
    private val image = c("java.awt.image.BufferedImage")
    private val int = Int::class.javaPrimitiveType!!

    private fun images(f: File): List<Any> {
        val io = c("javax.imageio.ImageIO"); val reader = c("javax.imageio.ImageReader")
        val r = (io.getMethod("getImageReadersByFormatName", String::class.java).invoke(null, "gif") as Iterator<*>).next()
        val input = io.getMethod("createImageInputStream", Any::class.java).invoke(null, f)
        try {
            reader.getMethod("setInput", Any::class.java).invoke(r, input)
            val n = reader.getMethod("getNumImages", Boolean::class.javaPrimitiveType!!).invoke(r, true) as Int
            return List(n) { reader.getMethod("read", int).invoke(r, it)!! }
        } finally { (input as java.io.Closeable).close() }
    }

    fun widths(f: File) = images(f).map { image.getMethod("getWidth").invoke(it) as Int }

    /** What a viewer shows after each picture (each is drawn over the ones before it), as ARGB pixels. */
    fun shown(f: File, w: Int, h: Int): List<IntArray> {
        val canvas = image.getConstructor(int, int, int).newInstance(w, h, 2 /* TYPE_INT_ARGB */)
        val g = image.getMethod("createGraphics").invoke(canvas)
        val draw = c("java.awt.Graphics").getMethod("drawImage", c("java.awt.Image"), int, int, c("java.awt.image.ImageObserver"))
        val rgb = image.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int)
        return images(f).map { draw.invoke(g, it, 0, 0, null); rgb.invoke(canvas, 0, 0, w, h, null, 0, w) as IntArray }
    }
}

/** The editing pipeline (package post) on a plain JVM: no Android, no models, no codecs. */
class PostExportTest {
    private fun gray(w: Int, h: Int, v: Int) = Frame(w, h, IntArray(w * h) { rgb(v, v, v) })
    private fun red(f: Frame, x: Int, y: Int) = f.px[y * f.w + x] shr 16 and 255
    private fun noise(w: Int, h: Int, seed: Int) = java.util.Random(seed.toLong()).let { r -> Frame(w, h, IntArray(w * h) { rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256)) }) }
    /** A soft picture with detail everywhere, so a seam or a shift shows in the numbers. */
    private fun waves(w: Int, h: Int, dx: Double = 0.0) = Frame(w, h, IntArray(w * h) { i ->
        val x = i % w + dx; val y = i / w
        rgb((128 + 90 * sin(x / 9.0) * sin(y / 7.0)).toInt(), (128 + 90 * sin((x + y) / 11.0)).toInt(), (128 + 90 * sin((x - y) / 13.0)).toInt())
    })
    private fun maxDiff(a: Frame, b: Frame): Int {
        assertEquals(a.w to a.h, b.w to b.h)
        var m = 0
        for (i in a.px.indices) for (s in intArrayOf(16, 8, 0)) m = maxOf(m, abs((a.px[i] shr s and 255) - (b.px[i] shr s and 255)))
        return m
    }

    /** Frame i is a flat gray of value [step]*i, so a test can read which frame it got. */
    private inner class Clip(override val count: Int, override val fps: Int = 24, override val w: Int = 32, override val h: Int = 20, val base: Int = 0, val step: Int = 5) : FrameSource {
        val reads = ArrayList<Int>()
        override fun read(i: Int): Frame { reads += i; return gray(w, h, base + i * step) }
    }
    private class Collect : FrameSink { val frames = ArrayList<Frame>(); override fun add(f: Frame) { frames += f } }

    // ---- timeline --------------------------------------------------------------------------

    private fun plan(n: Int, spec: EditSpec, fps: Int = 24, interp: Boolean = true) = Timeline.plan(n, fps, spec, interp)
    private fun srcs(p: Plan) = p.shots.map { (it as Src).i }

    @Test fun plainPlanIsTheSourceItself() {
        assertEquals((0 until 49).toList(), srcs(plan(49, EditSpec())))
        assertTrue(EditSpec().isPlain(49)); assertTrue(EditSpec(end = 48).isPlain(49)); assertFalse(EditSpec(end = 47).isPlain(49))
    }
    @Test fun trimKeepsBothEnds() = assertEquals(listOf(3, 4, 5, 6), srcs(plan(49, EditSpec(start = 3, end = 6))))
    @Test fun trimOutsideTheClipIsClamped() {
        assertEquals(listOf(9), srcs(plan(10, EditSpec(start = 50, end = 60))))
        assertEquals(listOf(7), srcs(plan(10, EditSpec(start = 7, end = 2))))
    }
    @Test fun reverse() = assertEquals(listOf(4, 3, 2, 1, 0), srcs(plan(5, EditSpec(motion = Motion.REVERSE))))
    @Test fun boomerangShowsTurningPointsOnce() {
        assertEquals(listOf(0, 1, 2, 3, 2, 1), srcs(plan(4, EditSpec(motion = Motion.BOOMERANG))))
        assertEquals(listOf(0, 1, 2, 1, 0, 1, 2, 1), srcs(plan(3, EditSpec(motion = Motion.BOOMERANG, repeat = 2))))
        assertEquals(listOf(0), srcs(plan(1, EditSpec(motion = Motion.BOOMERANG))))
    }
    @Test fun speeds() {
        assertEquals(listOf(0, 2, 4, 6, 8), srcs(plan(10, EditSpec(speed = 2f))))
        assertEquals(listOf(0, 0, 1, 1, 2, 2), srcs(plan(3, EditSpec(speed = 0.5f))))
        assertEquals(16, plan(49, EditSpec(speed = 3f)).shots.size)
        assertEquals(24, plan(49, EditSpec(speed = 3f)).fps)
    }
    @Test fun loopFadesTheEndIntoTheStart() {
        val p = plan(49, EditSpec(motion = Motion.LOOP))
        assertEquals(41, p.shots.size)
        assertEquals(Mix(41, 0, 1f / 9), p.shots[0])           // starts almost on frame 41...
        assertEquals(Src(40), p.shots.last())                   // ...which is what follows the last one
        assertEquals(Mix(48, 7, 8f / 9), p.shots[7]); assertEquals(Src(8), p.shots[8])
        assertEquals(5, plan(5, EditSpec(motion = Motion.LOOP)).shots.size)   // too short to fade: left as is
    }
    @Test fun smoothDoublesTheRateNotTheLength() {
        val p = plan(4, EditSpec(smooth = Smooth.DOUBLE))
        assertEquals(48, p.fps); assertEquals(8, p.shots.size)
        assertEquals(listOf(Src(0), Between(Src(0), Src(1), 0.5f), Src(1), Between(Src(1), Src(2), 0.5f)), p.shots.take(4))
        assertEquals(Src(3), p.shots[7])                        // nothing follows the last frame
    }
    @Test fun slowMotionDoublesTheLengthNotTheRate() {
        val p = plan(49, EditSpec(smooth = Smooth.SLOW))
        assertEquals(24, p.fps); assertEquals(98, p.shots.size); assertEquals(98 / 24.0, p.seconds, 1e-9)
    }
    @Test fun slowAndSmoothUsesQuarters() {
        val p = plan(3, EditSpec(speed = 0.5f, smooth = Smooth.DOUBLE))
        assertEquals(listOf(Src(0), Between(Src(0), Src(1), 0.25f), Between(Src(0), Src(1), 0.5f), Between(Src(0), Src(1), 0.75f), Src(1)), p.shots.take(5))
    }
    @Test fun noInBetweensAcrossAJump() {
        // Forward twice: 0 1 2 | 0 1 2. Frame 2 and frame 0 are not neighbours.
        val p = plan(3, EditSpec(repeat = 2, smooth = Smooth.DOUBLE))
        assertTrue(p.shots.none { it is Between && it.a == Src(0) && it.b == Src(2) })
        assertEquals(Src(2), p.shots[5]); assertEquals(Src(0), p.shots[6])
        // A boomerang closes on itself, so there the last picture does lead back to the first.
        assertEquals(Between(Src(0), Src(1), 0.5f), plan(3, EditSpec(motion = Motion.BOOMERANG, smooth = Smooth.DOUBLE)).shots.last())
    }
    @Test fun withoutAModelSmoothIsIgnored() {
        val p = plan(4, EditSpec(smooth = Smooth.DOUBLE), interp = false)
        assertEquals(24, p.fps); assertEquals(listOf(0, 1, 2, 3), srcs(p))
    }
    @Test fun gifHasHalfTheFrames() {
        val p = plan(48, EditSpec(gif = true))
        assertEquals(12, p.fps); assertEquals(24, p.shots.size); assertEquals(2.0, p.seconds, 1e-9)
        assertEquals(16, plan(17, EditSpec(gif = true), fps = 16).fps)
    }
    @Test fun gifDelaysAddUp() {
        assertEquals(200, (0 until 24).sumOf { Gif.delay(it, 12) })
        assertEquals(100, (0 until 16).sumOf { Gif.delay(it, 16) })
    }

    // ---- pixels ----------------------------------------------------------------------------

    @Test fun resizeKeepsFlatColorsAndSmoothPictures() {
        assertEquals(0, maxDiff(gray(1080, 675, 77), Resize.resize(gray(512, 320, 77), 1080, 675)))
        val f = waves(96, 64)
        assertTrue(maxDiff(f, Resize.resize(Resize.resize(f, 192, 128), 96, 64)) <= 6)
    }
    @Test fun shrinkingAveragesInsteadOfSkipping() {
        val stripes = Frame(64, 64, IntArray(64 * 64) { if (it % 2 == 0) rgb(0, 0, 0) else rgb(255, 255, 255) })
        val s = Resize.resize(stripes, 16, 16)
        assertTrue("${red(s, 8, 8)}", red(s, 8, 8) in 120..135)
    }
    @Test fun coverCutsTheSidesEvenly() {
        val f = Frame(30, 10, IntArray(300) { if (it % 30 in 10..19) rgb(200, 200, 200) else rgb(0, 0, 0) })
        val c = Resize.cover(f, 10, 10)
        assertEquals(200, red(c, 5, 5)); assertEquals(10 to 10, c.w to c.h)
        assertTrue(red(c, 0, 5) > 150 && red(c, 9, 5) > 150)
    }
    @Test fun tallLayouts() {
        assertEquals(Layout.Rect(0, 623, 1080, 674), Layout.fit(512, 320).let { it.copy(y = 623) })
        assertEquals(Layout.Rect(0, 420, 1080, 1080), Layout.fit(480, 480))
        assertEquals(Layout.Rect(0, 0, 1080, 1920), Layout.fit(90, 160))
        val out = Layout.tallBlur(gray(512, 320, 200))
        assertEquals(1080 to 1920, out.w to out.h)
        assertEquals(200, red(out, 540, 960)); assertEquals(120, red(out, 540, 40)); assertEquals(120, red(out, 5, 1900))
        assertEquals(200, red(Layout.tallFill(gray(512, 320, 200)), 0, 0))
    }
    @Test fun outputSizesAreEvenAndRight() {
        assertEquals(OutSize(512, 320), Pipeline.outSize(512, 320, EditSpec()))
        assertEquals(OutSize(2048, 1280), Pipeline.outSize(512, 320, EditSpec(upscale = 4)))
        assertEquals(OutSize(1080, 1920), Pipeline.outSize(512, 320, EditSpec(upscale = 4, format = Format.TALL_BLUR)))
        assertEquals(OutSize(480, 300), Pipeline.outSize(1024, 640, EditSpec(gif = true)))
        assertEquals(OutSize(270, 480), Pipeline.outSize(512, 320, EditSpec(gif = true, format = Format.TALL_FILL)))
        assertEquals(OutSize(100, 60), Pipeline.outSize(101, 61, EditSpec()))
    }
    @Test fun upscaleOnlyWhereTheEncoderCanFollow() {
        assertTrue(Upscale.allowed(512, 320, 4)); assertTrue(Upscale.allowed(768, 512, 4)); assertTrue(Upscale.allowed(480, 832, 4))
        assertFalse(Upscale.allowed(1024, 640, 4)); assertTrue(Upscale.allowed(1024, 640, 2)); assertFalse(Upscale.allowed(1080, 1920, 4))
    }
    @Test fun overlayUsesAlpha() {
        val base = gray(2, 1, 100)
        Px.overlay(base, Frame(2, 1, intArrayOf(0x00FFFFFF, (128 shl 24) or 0xFFFFFF)))
        assertEquals(100, red(base, 0, 0)); assertEquals(178, red(base, 1, 0))
    }
    @Test fun planesRoundTrip() {
        val f = noise(17, 9, 3)
        assertArrayEquals(f.px, Px.fromChw(Px.toChw(f), 17, 9).px)
        assertArrayEquals(f.px, Px.transpose(Px.transpose(f)).px)
        assertArrayEquals(f.px, Px.cut(Px.pad(f, 40, 33), 0, 0, 17, 9).px)
    }

    // ---- enlarging with tiles --------------------------------------------------------------

    /** Repeats each pixel [scale] times: exact, so any tiling mistake is visible. */
    private class Repeat(override val inW: Int, override val inH: Int, override val scale: Int, val edge: Float = 0f) : ImageNet {
        var runs = 0
        override fun run(rgb: FloatArray): FloatArray {
            runs++
            val n = inW * inH; val ow = inW * scale; val oh = inH * scale
            return FloatArray(3 * ow * oh) { i ->
                val c = i / (ow * oh); val p = i % (ow * oh); val x = p % ow / scale; val y = p / ow / scale
                // A real model is worst at the tile's rim: [edge] adds an error there.
                rgb[c * n + y * inW + x] + if (x < 2 || y < 2 || x >= inW - 2 || y >= inH - 2) edge else 0f
            }
        }
    }
    private fun big(f: Frame, s: Int) = Frame(f.w * s, f.h * s, IntArray(f.px.size * s * s) { f.px[it / (f.w * s) / s * f.w + it % (f.w * s) / s] })

    @Test fun tileStartsCoverEverything() {
        assertArrayEquals(intArrayOf(0), TiledUpscaler.starts(100, 128, 16))
        for (size in listOf(128, 129, 240, 320, 416, 480, 512, 640, 768, 832, 1024)) {
            val s = TiledUpscaler.starts(size, 128, 16)
            assertEquals(0, s.first()); assertEquals(size - 128, s.last())
            for (i in 1 until s.size) assertTrue("$size: ${s.toList()}", s[i - 1] + 128 - s[i] >= 16 && s[i] > s[i - 1])
        }
        assertEquals(15, TiledUpscaler(Repeat(128, 128, 4)).tiles(512, 320))
    }
    @Test fun tilingIsInvisible() {
        for ((w, h) in listOf(512 to 320, 100 to 60, 480 to 480, 416 to 240)) {
            val f = noise(w, h, w)
            assertTrue(maxDiff(big(f, 2), TiledUpscaler(Repeat(128, 128, 2)).upscale(f)) <= 1)
        }
        // The app's present 2x model takes a whole 512×320 frame: FastWan's square needs two of them.
        val net = Repeat(512, 320, 2); val f = noise(480, 480, 1)
        assertTrue(maxDiff(big(f, 2), TiledUpscaler(net).upscale(f)) <= 1); assertEquals(2, net.runs)
    }
    @Test fun badTileRimsAreThrownAway() {
        val f = gray(300, 300, 100)
        val out = TiledUpscaler(Repeat(128, 128, 2, edge = 0.3f)).upscale(f)
        var worst = 0
        for (y in 8 until out.h - 8) for (x in 8 until out.w - 8) worst = maxOf(worst, abs(red(out, x, y) - 100))
        assertEquals(0, worst)
    }
    @Test fun strengthMixesWithAPlainEnlargement() {
        val white = object : FrameUpscaler { override val factor = 2; override fun upscale(f: Frame) = gray(f.w * 2, f.h * 2, 200) }
        assertEquals(170, red(BlendedUpscaler(white, 0.7f).upscale(gray(8, 8, 100)), 3, 3))
        assertEquals(200, red(BlendedUpscaler(white, 1f).upscale(gray(8, 8, 100)), 3, 3))
        assertEquals(100, red(BlendedUpscaler(white, 0f).upscale(gray(8, 8, 100)), 3, 3))
    }

    // ---- in-between frames -----------------------------------------------------------------

    private class Average(override val w: Int, override val h: Int, override val timed: Boolean = false) : PairNet {
        val asked = ArrayList<Float>()
        override fun run(a: FloatArray, b: FloatArray, t: Float): FloatArray { asked += t; val k = if (timed) t else 0.5f; return FloatArray(a.size) { a[it] * (1 - k) + b[it] * k } }
    }
    @Test fun middleOnlyModelMakesQuarters() {
        val net = Average(64, 64); val i = PaddedInterpolator(listOf(net))
        assertEquals(50, red(i.between(gray(64, 64, 0), gray(64, 64, 100), 0.5f), 1, 1)); assertEquals(1, net.asked.size)
        assertEquals(25, red(i.between(gray(64, 64, 0), gray(64, 64, 100), 0.25f), 1, 1))
        assertEquals(75, red(i.between(gray(64, 64, 0), gray(64, 64, 100), 0.75f), 1, 1)); assertEquals(5, net.asked.size)
    }
    @Test fun timedModelGetsTheMoment() {
        val net = Average(64, 64, timed = true)
        assertEquals(25, red(PaddedInterpolator(listOf(net)).between(gray(64, 64, 0), gray(64, 64, 100), 0.25f), 1, 1))
        assertEquals(listOf(0.25f), net.asked)
    }
    @Test fun smallestModelThatFitsAndTallVideosTurn() {
        val small = Average(512, 512); val large = Average(1024, 640); val i = PaddedInterpolator(listOf(large, small))
        val a = noise(320, 200, 1)
        assertArrayEquals(a.px, i.between(a, a, 0.5f).px); assertEquals(1 to 0, small.asked.size to large.asked.size)
        val tall = noise(480, 832, 2)
        assertArrayEquals(tall.px, i.between(tall, tall, 0.5f).px); assertEquals(1, large.asked.size)
        assertTrue(i.fits(1024, 640)); assertTrue(i.fits(640, 1024)); assertFalse(i.fits(1080, 1920))
    }

    // ---- the whole pipeline ----------------------------------------------------------------

    private fun tmp() = File.createTempFile("vidzy", ".frames")

    @Test fun interpolatesBeforeEnlarging() {
        val order = ArrayList<String>()
        val interp = object : FrameInterpolator {
            override fun fits(w: Int, h: Int) = true
            override fun between(a: Frame, b: Frame, t: Float): Frame { order += "between ${a.w}"; return Px.mix(a, b, t) }
        }
        val up = object : FrameUpscaler { override val factor = 2; override fun upscale(f: Frame): Frame { order += "up ${f.w}"; return Resize.resize(f, f.w * 2, f.h * 2) } }
        val sink = Collect()
        val p = Pipeline(Clip(3), EditSpec(smooth = Smooth.DOUBLE, upscale = 2), interp, up)
        p.run(sink)
        assertEquals(48, p.plan.fps); assertEquals(6, sink.frames.size)
        assertEquals(listOf("up 32", "between 32", "up 32"), order.take(3))
        assertEquals(64 to 40, sink.frames[0].w to sink.frames[0].h)
        assertEquals(listOf(0, 3, 5, 8, 10, 10), sink.frames.map { red(it, 5, 5) })
    }
    @Test fun repeatedPicturesAreMadeOnce() {
        var ups = 0
        val up = object : FrameUpscaler { override val factor = 2; override fun upscale(f: Frame): Frame { ups++; return Resize.resize(f, f.w * 2, f.h * 2) } }
        val file = tmp(); val sink = Collect()
        Pipeline(Clip(10), EditSpec(motion = Motion.BOOMERANG, repeat = 3, upscale = 2), null, up, null) { w, h -> DiskFrames(file, w, h) }.run(sink)
        assertEquals(54, sink.frames.size); assertEquals(10, ups)
        assertEquals(sink.frames.take(18).map { red(it, 0, 0) }, sink.frames.takeLast(18).map { red(it, 0, 0) })
        assertFalse(file.exists())                              // temporary frames are gone
    }
    @Test fun aSceneCutIsNotBlended() {
        val src = object : FrameSource { override val w = 32; override val h = 32; override val fps = 24; override val count = 2; override fun read(i: Int) = gray(32, 32, i * 250) }
        val interp = object : FrameInterpolator { override fun fits(w: Int, h: Int) = true; override fun between(a: Frame, b: Frame, t: Float): Frame = throw AssertionError("blended a cut") }
        val sink = Collect(); val p = Pipeline(src, EditSpec(smooth = Smooth.DOUBLE), interp)
        p.run(sink)
        assertEquals(1, p.cuts); assertTrue(sink.frames.all { red(it, 0, 0) in setOf(0, 250) })
    }
    @Test fun theTextDoesNotStainTheSource() {
        val over = Frame(32, 20, IntArray(640) { rgb(255, 255, 255) })
        val f = gray(32, 20, 10)
        val src = object : FrameSource { override val w = 32; override val h = 20; override val fps = 24; override val count = 4; override fun read(i: Int) = f }
        val sink = Collect(); Pipeline(src, EditSpec(), overlay = over).run(sink)
        assertEquals(255, red(sink.frames[0], 0, 0)); assertEquals(10, red(f, 0, 0))
    }
    @Test fun cancelStopsInTheMiddleAndCleansUp() {
        val file = tmp(); var n = 0
        val r = runCatching { Pipeline(Clip(10), EditSpec(motion = Motion.BOOMERANG)) { w, h -> DiskFrames(file, w, h) }
            .run(Collect(), check = { if (++n > 5) throw kotlin.coroutines.cancellation.CancellationException("x") }) }
        assertTrue(r.isFailure); assertFalse(file.exists())
    }
    @Test fun diskFramesKeepEveryPixel() {
        val d = DiskFrames(tmp(), 33, 17); val fs = List(5) { noise(33, 17, it) }
        fs.forEachIndexed { i, f -> d.put(i, f) }
        for (i in listOf(4, 0, 2, 2, 1, 3)) assertArrayEquals(fs[i].px, d.get(i).px)
        d.put(2, fs[4]); assertArrayEquals(fs[4].px, d.get(2).px); assertEquals(5, d.size)
        d.close()
    }

    // ---- GIF -------------------------------------------------------------------------------

    @Test fun gifReadsBackInAnotherDecoder() {
        val out = File.createTempFile("vidzy", ".gif")
        val sink = GifSink(out, tmp(), 12)
        val frames = List(6) { waves(160, 90, it * 3.0) }
        frames.forEach { sink.add(it) }; sink.finish()
        val shown = JdkGif.shown(out, 160, 90)
        assertEquals(6, shown.size)
        for (i in 0 until 6) {
            var sum = 0L
            for (k in 0 until 160 * 90) sum += abs((shown[i][k] shr 16 and 255) - (frames[i].px[k] shr 16 and 255))
            assertTrue("frame $i: ${sum / 14400.0}", sum / 14400.0 < 9)
        }
        out.delete()
    }
    @Test fun gifOfNoiseSurvivesFullCodeTables() {     // forces the LZW table to fill and restart
        val out = File.createTempFile("vidzy", ".gif"); val s = GifSink(out, tmp(), 12)
        s.add(noise(200, 200, 1)); s.add(noise(200, 200, 2)); s.finish()
        assertEquals(2, JdkGif.shown(out, 200, 200).size); assertEquals(200, JdkGif.widths(out)[1]); out.delete()
    }
    @Test fun gifOfOneColor() {
        val out = File.createTempFile("vidzy", ".gif"); val s = GifSink(out, tmp(), 12)
        repeat(3) { s.add(gray(40, 40, 128)) }; s.finish()
        assertTrue(abs((JdkGif.shown(out, 40, 40)[0][9 * 40 + 9] and 255) - 128) <= 5); out.delete()
    }

    // ---- joining a continuation ------------------------------------------------------------

    @Test fun joinDropsTheDuplicateAndEasesTheColor() {
        // The continuation starts from the first part's last picture (value 100) but 20 brighter.
        val a = object : FrameSource { override val w = 32; override val h = 32; override val fps = 24; override val count = 49; override fun read(i: Int) = gray(32, 32, 100) }
        val b = object : FrameSource { override val w = 32; override val h = 32; override val fps = 24; override val count = 49; override fun read(i: Int) = gray(32, 32, if (i == 0) 100 else 120) }
        val j = JoinedSource(a, b)
        assertEquals(1, j.dropped); assertEquals(49 + 48, j.count)
        val v = (0 until j.count).map { red(j.read(it), 3, 3) }
        assertEquals(100, v[48]); assertEquals(100, v[49])           // no jump at the joint
        assertEquals(120, v[49 + JoinedSource.EASE]); assertEquals(120, v.last())
        assertTrue(v.zipWithNext().all { (x, y) -> y - x in 0..4 })  // and no visible step on the way
    }
    @Test fun joinDropsRepeatedOpeningsButNotAStillVideo() {
        val a = Clip(20); val still = object : FrameSource { override val w = 32; override val h = 20; override val fps = 24; override val count = 20; override fun read(i: Int) = gray(32, 20, 95) }
        assertEquals(3, JoinedSource(a, still).dropped)              // never more than three
    }
    @Test fun joinFitsRateAndShape() {
        val a = Clip(17, fps = 16, w = 64, h = 32); val b = Clip(49, fps = 24, w = 40, h = 40, base = 80, step = 1)
        val j = JoinedSource(a, b)
        assertEquals(26, j.firstCount); assertEquals(24, j.fps); assertEquals(40 to 40, j.w to j.h)
        assertEquals(40, j.read(0).w); assertEquals(80, red(j.read(25), 1, 1))
        assertTrue((0 until j.count).all { j.read(it).w == 40 })
    }
    @Test fun aRealLightChangeIsNotUndone() {
        val a = object : FrameSource { override val w = 32; override val h = 32; override val fps = 24; override val count = 10; override fun read(i: Int) = gray(32, 32, 20) }
        val b = object : FrameSource { override val w = 32; override val h = 32; override val fps = 24; override val count = 20; override fun read(i: Int) = gray(32, 32, 200) }
        assertEquals(160, red(JoinedSource(a, b).read(10), 0, 0))    // at most 40 levels of correction
    }

    // ---- sound -----------------------------------------------------------------------------

    private fun tone(hz: Double, sec: Double, rate: Int = 48000, ch: Int = 2, amp: Float = 0.5f) =
        Pcm(rate, ch, FloatArray((sec * rate).toInt() * ch) { (amp * sin(2 * PI * hz * (it / ch) / rate)).toFloat() })
    /** The pitch, from how often the wave crosses zero upward. */
    private fun pitch(p: Pcm): Double {
        var n = 0; val a = p.n / 5; val b = p.n * 4 / 5
        for (i in a + 1 until b) if (p.data[(i - 1) * p.ch] < 0 && p.data[i * p.ch] >= 0) n++
        return n * p.rate / (b - a).toDouble()
    }
    private fun rms(p: Pcm) = sqrt(p.data.sumOf { (it * it).toDouble() } / p.data.size)

    @Test fun soundIsMadeStereo48k() {
        val p = Sound.normalize(tone(440.0, 1.0, rate = 44100, ch = 1))
        assertEquals(48000, p.rate); assertEquals(2, p.ch); assertEquals(48000, p.n)
        assertEquals(440.0, pitch(p), 3.0); assertEquals(p.data[1000], p.data[1001], 0f)
    }
    @Test fun stretchKeepsPitchAndLevel() {
        for (k in listOf(0.5, 1.5, 2.0, 1 / 3.0)) {
            val src = tone(440.0, 2.0); val out = Sound.stretch(src, (src.n * k).toInt())
            assertEquals((src.n * k).toInt(), out.n)
            assertEquals("x$k", 440.0, pitch(out), 6.0)
            assertEquals("x$k", rms(src), rms(out), rms(src) * 0.08)
        }
    }
    @Test fun soundFollowsTheCuts() {
        // Each frame's sound is a constant equal to its number: easy to read back.
        val fps = 24; val per = 48000 / fps
        val p = Pcm(48000, 2, FloatArray(10 * per * 2) { (it / 2 / per) / 10f })
        fun at(q: Pcm, frame: Int) = Math.round(q.data[(frame * per + per / 2) * 2] * 10)
        assertEquals(listOf(3, 4, 5), Sound.cycle(p, 3..5, fps, Motion.FORWARD).let { q -> (0 until 3).map { at(q, it) } })
        assertEquals(listOf(5, 4, 3), Sound.cycle(p, 3..5, fps, Motion.REVERSE).let { q -> (0 until 3).map { at(q, it) } })
        assertEquals(listOf(0, 1, 2, 3, 2, 1), Sound.cycle(p, 0..3, fps, Motion.BOOMERANG).let { q -> (0 until 6).map { at(q, it) } })
    }
    @Test fun soundIsExactlyAsLongAsThePicture() {
        val clip = tone(300.0, 49 / 24.0)
        for (m in Motion.entries) for (s in EditSpec.SPEEDS) for (r in listOf(1, 3)) {
            val spec = EditSpec(motion = m, speed = s, repeat = r); val sec = Timeline.plan(49, 24, spec).seconds
            assertEquals("$m $s $r", (sec * 48000).toInt(), Sound.follow(clip, 0..48, 24, spec, sec).n)
        }
    }
    @Test fun aShortSoundTrackIsPaddedWithSilence() {
        val out = Sound.follow(tone(300.0, 0.5), 0..48, 24, EditSpec(), 49 / 24.0)
        assertEquals(98000, out.n); assertEquals(0f, out.data.last(), 0f)
    }
    @Test fun musicFillsTheVideoAndFadesOut() {
        val m = Sound.music(tone(440.0, 0.7), 3.0)
        assertEquals(144000, m.n); assertTrue(abs(m.data.last()) < 0.001f); assertEquals(0.5, rms(Sound.slice(m, 24000, 48000)) * sqrt(2.0), 0.03)
    }
    @Test fun mixNeverCracks() {
        val m = Sound.mix(listOf(tone(440.0, 0.5, amp = 0.9f) to 1f, tone(440.0, 0.5, amp = 0.9f) to 1f))
        assertTrue(m.data.maxOf { abs(it) } < 1f)
        val quiet = tone(440.0, 0.5, amp = 0.3f); assertArrayEquals(quiet.data, Sound.mix(listOf(quiet to 1f)).data, 1e-6f)
    }

    // ---- models and files ------------------------------------------------------------------

    private fun io(name: String, vararg shape: Long) = IoSpec(name, DType.FLOAT32, shape, null, null)

    @Test fun offersOnlyWhatIsInstalled() {
        assertEquals(PostCaps(), PostModels.capsOf(emptyList(), false))
        assertFalse(PostCaps().any(512, 320))
        assertEquals(setOf(2), PostModels.capsOf(emptyList(), true).upscale)     // Neodragon alone gives 2x
        val c = PostModels.capsOf(listOf("rife425_1024x640", "up4_realesr_128"), false)
        assertEquals(setOf(4), c.upscale); assertTrue(c.canSmooth(640, 1024)); assertFalse(c.canSmooth(1080, 1920))
    }
    @Test fun findsGraphsInBothKindsOfPack() {
        assertEquals(listOf("rife425_1024x640", "up4_x"), PostModels.graphNames(emptySet(), listOf("up4_x_v79.bin", "rife425_1024x640_v79.bin", "readme.txt")))
        assertEquals(listOf("up2_a"), PostModels.graphNames(setOf("up2_a"), listOf("up2_a.bin")))
    }
    @Test fun readsBothTensorLayouts() {
        val chw = FloatArray(3 * 2 * 4) { it.toFloat() }
        val first = PictureIo(io("a", 1, 3, 2, 4)); assertEquals(4 to 2, first.w to first.h); assertArrayEquals(chw, first.pack(chw), 0f)
        val last = PictureIo(io("a", 1, 2, 4, 3)); assertEquals(4 to 2, last.w to last.h)
        assertArrayEquals(floatArrayOf(0f, 8f, 16f, 1f), last.pack(chw).copyOf(4), 0f)
        assertArrayEquals(chw, last.unpack(last.pack(chw)), 0f)
    }
    @Test fun tellsAnInterpolationModelsInputsApart() {
        val out = io("mid", 1, 3, 64, 64)
        val r = NpuPairNet.roles(GraphSpec("rife", "", "", listOf(io("timestep", 1, 1, 64, 64), io("img1", 1, 3, 64, 64), io("img0", 1, 3, 64, 64)), listOf(out)))
        assertEquals(listOf("img0", "img1", "timestep", "mid"), r.map { it!!.name })
        assertEquals(null, NpuPairNet.roles(GraphSpec("rife", "", "", listOf(io("img0", 1, 3, 64, 64), io("img1", 1, 3, 64, 64)), listOf(out)))[2])
    }
    @Test fun bitRates() {
        assertEquals(2.8, VideoEncoder.bitRate(512, 320, 24) / 1e6, 0.05)       // it was 0.6
        assertEquals(5.1, VideoEncoder.bitRate(1024, 640, 24) / 1e6, 0.1)
        assertEquals(12.0, VideoEncoder.bitRate(1080, 1920, 24) / 1e6, 0.2)
        assertEquals(256 * 256 * 16, VideoEncoder.bitRate(256, 256, 16))        // one bit per pixel is plenty
        assertEquals(40_000_000, VideoEncoder.bitRate(3840, 2160, 48))
    }
    @Test fun gifsAreImagesWithTheirOwnType() {
        val f = File("r1.gif")
        assertTrue(VideoLibrary.isImage(f)); assertEquals("image/gif", VideoLibrary.mime(f)); assertEquals("image/png", VideoLibrary.mime(File("a.png")))
    }
    @Test fun textStaysInsideAndClearOfTheNetworksButtons() {
        assertEquals(230, TextOverlay.top(1920, 100, TextPos.TOP, tall = true))
        assertEquals(910, TextOverlay.top(1920, 100, TextPos.MIDDLE, tall = true))
        assertTrue(TextOverlay.top(1920, 100, TextPos.BOTTOM, tall = true) + 100 <= 1920 * 0.76 + 1)
        assertEquals(0, TextOverlay.top(100, 400, TextPos.BOTTOM, tall = false))
    }
    @Test fun frameRateFromTheFrameTimes() {
        assertEquals(24, VideoInfo.rate(49, 2_000_000)); assertEquals(16, VideoInfo.rate(17, 1_000_000)); assertEquals(48, VideoInfo.rate(98, 97 * 1_000_000L / 48))
        assertEquals(24, VideoInfo.rate(1, 0))
    }

    // ---- words -----------------------------------------------------------------------------

    @Test fun describesTheEditInHebrew() {
        assertEquals("עותק", EditSpec().describe(49))
        assertEquals("חיתוך · בומרנג · מהירות \u2066×0.5\u2069 · לאורך", EditSpec(start = 2, motion = Motion.BOOMERANG, speed = 0.5f, format = Format.TALL_BLUR).describe(49))
        assertEquals("מהירות \u2066×2\u2069 · GIF", EditSpec(speed = 2f, gif = true).describe(49))
    }
}
