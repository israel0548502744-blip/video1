package com.vidzy.app.post

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** A video's pictures, by number. */
interface FrameSource {
    val w: Int
    val h: Int
    val fps: Int
    val count: Int
    fun read(i: Int): Frame
}

/** Where finished pictures go: the MP4 encoder, a GIF, or a test. */
interface FrameSink { fun add(f: Frame) }

/** Raw frames in a temporary file: any order, any number, without filling the memory. */
class DiskFrames(private val file: File, val w: Int, val h: Int) : Closeable {
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0) }
    private val buf: ByteBuffer = ByteBuffer.allocateDirect(w * h * 4)
    private val slots = HashMap<Any, Int>()
    val size get() = slots.size

    operator fun contains(key: Any) = key in slots

    @Synchronized
    fun put(key: Any, f: Frame) {
        require(f.w == w && f.h == h) { "frame ${f.w}x${f.h} in a ${w}x$h store" }
        val slot = slots.getOrPut(key) { slots.size }
        buf.clear(); buf.asIntBuffer().put(f.px)
        var at = slot.toLong() * buf.capacity()
        while (buf.hasRemaining()) at += raf.channel.write(buf, at)
    }

    @Synchronized
    fun get(key: Any): Frame {
        val slot = slots[key] ?: throw IllegalArgumentException("no frame $key")
        buf.clear()
        var at = slot.toLong() * buf.capacity()
        while (buf.hasRemaining()) { val n = raf.channel.read(buf, at); check(n >= 0) { "frame file cut short" }; at += n }
        buf.clear()
        return Frame(w, h).also { buf.asIntBuffer().get(it.px) }
    }

    override fun close() { runCatching { raf.close() }; file.delete() }
}

/** The size of the result, before anything runs. */
data class OutSize(val w: Int, val h: Int)

/**
 * Makes the result picture by picture, in the order that costs least and looks best: new in-between
 * pictures at the small size, then the enlargement, then the final shape and the text.
 */
class Pipeline(
    private val src: FrameSource,
    private val spec: EditSpec,
    private val interpolator: FrameInterpolator? = null,
    private val upscaler: FrameUpscaler? = null,
    /** The text, drawn once at the output size, with transparency. */
    private val overlay: Frame? = null,
    /** Holds finished pictures that come back later (boomerang, repeats). */
    private val store: ((w: Int, h: Int) -> DiskFrames)? = null,
) {
    companion object {
        const val GIF_SIDE = 480

        fun outSize(w: Int, h: Int, spec: EditSpec): OutSize {
            var (ow, oh) = if (spec.tall) Layout.TALL_W to Layout.TALL_H else w * spec.upscale to h * spec.upscale
            if (spec.gif) {
                val k = minOf(1.0, GIF_SIDE.toDouble() / maxOf(ow, oh))
                ow = Math.round(ow * k).toInt(); oh = Math.round(oh * k).toInt()
            }
            return OutSize(Layout.even(ow), Layout.even(oh))
        }
    }

    val plan = Timeline.plan(src.count, src.fps, spec, interpolator?.fits(src.w, src.h) == true)
    val out = outSize(src.w, src.h, spec)

    /** Time spent in each part, for the report. */
    var interpolateMs = 0L; private set
    var upscaleMs = 0L; private set
    var composeMs = 0L; private set
    /** In-between pictures skipped because the two neighbours are a scene cut. */
    var cuts = 0; private set
    var interpolated = 0; private set
    var upscaled = 0; private set

    private inline fun <T> timed(add: (Long) -> Unit, body: () -> T): T {
        val t0 = System.nanoTime()
        try { return body() } finally { add(System.nanoTime() - t0) }
    }

    fun run(sink: FrameSink, check: () -> Unit = {}, progress: (Int, Int) -> Unit = { _, _ -> }) {
        // A picture that comes back later is kept on disk instead of being made again.
        val seen = HashMap<Shot, Int>()
        plan.shots.forEachIndexed { i, s -> if (i == 0 || plan.shots[i - 1] != s) seen.merge(s, 1, Int::plus) }
        val kept = if (seen.values.any { it > 1 }) store?.invoke(out.w, out.h) else null
        var last: Frame? = null
        try {
            plan.shots.forEachIndexed { i, shot ->
                check()
                val f = if (i > 0 && plan.shots[i - 1] == shot) last!!
                    else if (kept != null && shot in kept) kept.get(shot)
                    else finish(raw(shot)).also { if (kept != null && seen.getValue(shot) > 1) kept.put(shot, it) }
                last = f
                sink.add(f)
                progress(i + 1, plan.shots.size)
            }
        } finally { kept?.close() }
        interpolateMs = interpolateNs / 1_000_000; upscaleMs = upscaleNs / 1_000_000; composeMs = composeNs / 1_000_000
    }

    private var interpolateNs = 0L
    private var upscaleNs = 0L
    private var composeNs = 0L

    /** The last few pictures at the source size: neighbours share them. */
    private val recent = object : LinkedHashMap<Shot, Frame>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Shot, Frame>?) = size > 3
    }

    private fun raw(s: Shot): Frame = recent[s] ?: when (s) {
        is Src -> src.read(s.i)
        is Mix -> Px.mix(src.read(s.a), src.read(s.b), s.w)
        is Between -> {
            val a = raw(s.a); val b = raw(s.b)
            if (interpolator == null || SceneCut.between(a, b)) { cuts++; if (s.t < 0.5f) a else b }
            else timed({ interpolateNs += it }) { interpolated++; interpolator.between(a, b, s.t) }
        }
    }.also { recent[s] = it }

    private fun finish(f0: Frame): Frame {
        var f = f0
        if (upscaler != null) f = timed({ upscaleNs += it }) { upscaled++; upscaler.upscale(f) }
        return timed({ composeNs += it }) {
            var g = when (spec.format) {
                Format.ORIGINAL -> Resize.resize(f, out.w, out.h)
                Format.TALL_BLUR -> Layout.tallBlur(f, out.w, out.h)
                Format.TALL_FILL -> Layout.tallFill(f, out.w, out.h)
            }
            if (overlay != null) { if (g === f0) g = Frame(g.w, g.h, g.px.copyOf()); Px.overlay(g, overlay) }
            g
        }
    }
}
