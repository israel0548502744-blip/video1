package com.vidzy.app.post

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.Layout as TextLayout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import com.vidzy.app.R
import com.vidzy.app.engine.EncodedAudio
import com.vidzy.app.engine.VideoEncoder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

// The Android side of the editing pipeline: reading and writing real files with the phone's own
// codecs. Kept thin on purpose, because none of it can run in a unit test.

fun Bitmap.toFrame(): Frame {
    val b = if (config == Bitmap.Config.HARDWARE) copy(Bitmap.Config.ARGB_8888, false) else this
    return Frame(b.width, b.height).also { b.getPixels(it.px, 0, b.width, 0, 0, b.width, b.height) }
}

fun Frame.toBitmap(): Bitmap = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)

/** What a video file holds, read from its header. */
data class VideoInfo(val w: Int, val h: Int, val frames: Int, val fps: Int, val sound: Boolean) {
    val seconds get() = frames / fps.toDouble()

    companion object {
        /**
         * Pictures a second, from the time of the first and the last picture. The file's stated
         * length is not used: some writers count the last picture's own time in it and some don't,
         * which turns 24 into 25 in a two-second clip.
         */
        fun rate(frames: Int, spanUs: Long): Int = if (frames < 2 || spanUs <= 0) 24 else Math.round((frames - 1) * 1e6 / spanUs).toInt().coerceIn(1, 120)

        private fun spanUs(f: File): Long {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(f.path)
                val t = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return 0
                ex.selectTrack(t)
                var lo = Long.MAX_VALUE; var hi = Long.MIN_VALUE
                while (ex.sampleTime >= 0) { lo = minOf(lo, ex.sampleTime); hi = maxOf(hi, ex.sampleTime); if (!ex.advance()) break }
                return if (hi > lo) hi - lo else 0
            } finally { ex.release() }
        }

        fun of(f: File): VideoInfo = MediaMetadataRetriever().use { r ->
            r.setDataSource(f.path)
            fun n(k: Int) = r.extractMetadata(k)?.toLongOrNull() ?: 0L
            val frames = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT).toInt()
            val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(); val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            if (frames <= 0 || w <= 0 || h <= 0) throw IllegalStateException("לא ניתן לקרוא את הסרטון ${f.name}")
            VideoInfo(w, h, frames, rate(frames, spanUs(f)),
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
        }
    }
}

/** Decodes a video's frames in order, a few at a time (each batch is one pass of the decoder). */
object VideoReader {
    private const val BATCH = 8

    fun frames(f: File, range: IntRange, check: () -> Unit = {}, each: (Int, Bitmap) -> Unit) {
        MediaMetadataRetriever().use { r ->
            r.setDataSource(f.path)
            val params = MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.ARGB_8888 }
            var i = range.first
            while (i <= range.last) {
                check()
                val list = r.getFramesAtIndex(i, minOf(BATCH, range.last - i + 1), params)
                if (list.isEmpty()) throw IllegalStateException("פריים $i בסרטון לא נקרא")
                for (b in list) { each(i++, b); b.recycle() }
            }
        }
    }

    /** One frame (the last one, for continuing a video from it). */
    fun one(f: File, i: Int): Bitmap = MediaMetadataRetriever().use { r ->
        r.setDataSource(f.path)
        r.getFrameAtIndex(i) ?: throw IllegalStateException("פריים $i בסרטון לא נקרא")
    }.let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
}

/** A video's frames, unpacked into a temporary file so they can be read in any order. */
class DecodedVideo(file: File, val info: VideoInfo, private val range: IntRange, tmp: File, check: () -> Unit,
                   progress: (Int, Int) -> Unit) : FrameSource, java.io.Closeable {
    private val store = DiskFrames(tmp, info.w, info.h)
    override val w get() = info.w
    override val h get() = info.h
    override val fps get() = info.fps
    override val count get() = info.frames

    init {
        try {
            VideoReader.frames(file, range, check) { i, b ->
                // Some decoders hand back a size rounded to 16; the header's size is the real one.
                val f = b.toFrame()
                store.put(i, if (f.w == w && f.h == h) f else Resize.resize(f, w, h))
                progress(i - range.first + 1, range.last - range.first + 1)
            }
        } catch (e: Throwable) { store.close(); throw e }
    }

    override fun read(i: Int): Frame = store.get(i)
    override fun close() = store.close()

    companion object {
        fun bytes(info: VideoInfo, range: IntRange) = info.w.toLong() * info.h * 4 * (range.last - range.first + 1)
    }
}

/** Feeds finished pictures to the MP4 encoder through one reused bitmap. */
class EncoderSink(private val enc: VideoEncoder, w: Int, h: Int) : FrameSink {
    private val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    override fun add(f: Frame) { bmp.setPixels(f.px, 0, f.w, 0, 0, f.w, f.h); enc.add(bmp) }
}

object AudioIn {
    /** The sound of one of our videos, or null when it has none. */
    fun fromVideo(f: File, check: () -> Unit): Pcm? = decode({ it.setDataSource(f.path) }, 0.0, Double.MAX_VALUE, check)

    /** Up to [seconds] of a song on the phone, from [startSec]. */
    fun fromUri(ctx: Context, uri: Uri, startSec: Double, seconds: Double, check: () -> Unit): Pcm =
        decode({ it.setDataSource(ctx, uri, null) }, startSec, seconds, check) ?: throw IllegalStateException("אין צליל בקובץ שנבחר")

    /** A song's length in seconds, or null when it can't be read. */
    fun seconds(ctx: Context, uri: Uri): Double? = runCatching {
        MediaMetadataRetriever().use { it.setDataSource(ctx, uri); it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()?.div(1000.0) }
    }.getOrNull()

    private fun decode(open: (MediaExtractor) -> Unit, startSec: Double, seconds: Double, check: () -> Unit): Pcm? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            open(ex)
            val t = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            val fmt = ex.getTrackFormat(t)
            ex.selectTrack(t)
            val startUs = (startSec * 1e6).toLong()
            if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            c.configure(fmt, null, null, 0); c.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT); var float = false
            val chunks = ArrayList<FloatArray>()
            var have = 0L; var fed = false; val info = MediaCodec.BufferInfo()
            var idle = 0
            while (true) {
                check()
                if (!fed) {
                    val i = c.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                        if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                        else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) { if (++idle > 2000) throw IllegalStateException("פענוח הצליל נתקע"); continue }
                idle = 0
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    if (info.size > 0) {
                        val b = c.getOutputBuffer(o)!!.apply { position(info.offset); limit(info.offset + info.size) }.slice().order(ByteOrder.nativeOrder())
                        var a = if (float) b.asFloatBuffer().let { s -> FloatArray(s.remaining()).also { s.get(it) } }
                            else b.asShortBuffer().let { s -> FloatArray(s.remaining()) { i -> s.get(i) / 32768f } }
                        // Seeking lands a little early: drop what comes before the chosen start.
                        val early = ((startUs - info.presentationTimeUs) * rate / 1_000_000).coerceAtLeast(0) * ch
                        if (early > 0) a = if (early >= a.size) FloatArray(0) else a.copyOfRange(early.toInt(), a.size)
                        if (a.isNotEmpty()) { chunks += a; have += a.size / ch }
                    }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || have >= seconds * rate) break
                }
            }
            if (have == 0L) return null
            val all = FloatArray(chunks.sumOf { it.size }); var at = 0
            for (a in chunks) { System.arraycopy(a, 0, all, at, a.size); at += a.size }
            return Pcm(rate, ch, if (all.size % ch == 0) all else all.copyOf(all.size / ch * ch))
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            ex.release()
        }
    }
}

object AudioOut {
    private const val BIT_RATE = 192_000

    /** AAC, the sound every phone and every network plays. */
    fun aac(p: Pcm, check: () -> Unit): EncodedAudio {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, p.rate, p.ch).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start()
            val out = ArrayList<EncodedAudio.Packet>(); var made: MediaFormat? = null
            val info = MediaCodec.BufferInfo(); var at = 0; var fed = false; var idle = 0
            while (true) {
                check()
                if (!fed) {
                    val i = c.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val b: ByteBuffer = c.getInputBuffer(i)!!.order(ByteOrder.nativeOrder()); b.clear()
                        val n = minOf(b.remaining() / 2 / p.ch * p.ch, p.data.size - at)
                        val s = b.asShortBuffer()
                        for (k in 0 until n) s.put((p.data[at + k].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                        val us = (at / p.ch) * 1_000_000L / p.rate
                        at += n; fed = at >= p.data.size
                        c.queueInputBuffer(i, 0, n * 2, us, if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val o = c.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) { if (++idle > 2000) throw IllegalStateException("קידוד הצליל נתקע"); continue }
                idle = 0
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) made = c.outputFormat
                else if (o >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val a = ByteArray(info.size)
                        c.getOutputBuffer(o)!!.apply { position(info.offset); limit(info.offset + info.size) }.get(a)
                        out += EncodedAudio.Packet(a, maxOf(info.presentationTimeUs, out.lastOrNull()?.timeUs?.plus(1) ?: 0))
                    }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            return EncodedAudio(made ?: throw IllegalStateException("קידוד הצליל נכשל"), out)
        } finally { runCatching { c.stop() }; runCatching { c.release() } }
    }
}

/** Draws the text once, at the output size, on a transparent picture. */
object TextOverlay {
    /** Room the networks' own buttons and captions take on a tall video, as a share of its height. */
    private const val TALL_TOP = 0.12f
    private const val TALL_BOTTOM = 0.24f
    private const val PLAIN_EDGE = 0.06f

    /** Top of a text block [textH] high. Never outside the picture. */
    fun top(h: Int, textH: Int, pos: TextPos, tall: Boolean): Int {
        val y = when (pos) {
            TextPos.TOP -> h * if (tall) TALL_TOP else PLAIN_EDGE
            TextPos.MIDDLE -> (h - textH) / 2f
            TextPos.BOTTOM -> h * (1 - if (tall) TALL_BOTTOM else PLAIN_EDGE) - textH
        }
        return y.toInt().coerceIn(0, maxOf(0, h - textH))
    }

    fun draw(ctx: Context, spec: TextSpec, w: Int, h: Int, tall: Boolean): Frame {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = ctx.resources.getFont(R.font.rubik)
            fontVariationSettings = "'wght' 700"
            textSize = minOf(w, h) * spec.size.share
        }
        val width = (w * 0.86f).toInt()
        fun layout(text: String) = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(TextLayout.Alignment.ALIGN_CENTER).setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
            .setIncludePad(false).build()
        var l = layout(spec.text)
        // A long text gets smaller instead of covering the picture.
        while (l.height > h * 0.4f && paint.textSize > minOf(w, h) * 0.03f) { paint.textSize *= 0.9f; l = layout(spec.text) }
        canvas.translate((w - width) / 2f, top(h, l.height, spec.pos, tall).toFloat())
        if (spec.look == TextLook.BOX) {
            val pad = paint.textSize * 0.3f
            val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(190, 0, 0, 0) }
            for (i in 0 until l.lineCount) canvas.drawRoundRect(
                RectF(l.getLineLeft(i) - pad, l.getLineTop(i) - pad * 0.2f, l.getLineRight(i) + pad, l.getLineBottom(i) + pad * 0.2f), pad, pad, back)
        } else {
            paint.style = Paint.Style.STROKE; paint.strokeJoin = Paint.Join.ROUND; paint.strokeWidth = paint.textSize * 0.14f
            paint.color = if (spec.look == TextLook.WHITE) Color.BLACK else Color.WHITE
            l.draw(canvas)
            paint.style = Paint.Style.FILL
        }
        paint.color = if (spec.look == TextLook.BLACK) Color.BLACK else Color.WHITE
        l.draw(canvas)
        return bmp.toFrame().also { bmp.recycle() }
    }
}
