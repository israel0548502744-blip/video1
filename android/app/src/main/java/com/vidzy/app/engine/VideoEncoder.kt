// Adapted from neodragon-demo's VideoWriter.kt (https://github.com/AbrahamPaulJ/neodragon-demo),
// Copyright (c) 2026, the neodragon-demo contributors, BSD-3-Clause-Clear (docs/THIRD_PARTY.md).
// Changes: streams frames one at a time instead of taking a list; the gallery copy is separate.
package com.vidzy.app.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import com.vidzy.app.log.L
import java.io.File

/**
 * H.264 MP4 through MediaCodec with an input Surface: frames are drawn onto the encoder's
 * surface, so the driver does RGB→YUV. Presentation times are written as an exact 1/fps cadence
 * (with a Surface input the codec stamps frames with their submit time otherwise).
 */
class VideoEncoder(private val out: File, private val w: Int, private val h: Int, private val fps: Int) {
    private val codec: MediaCodec
    private val surface: android.view.Surface
    private val muxer: MediaMuxer
    private var track = -1
    private var muxing = false
    private var outFrame = 0L
    private val info = MediaCodec.BufferInfo()
    private val dst = Rect(0, 0, w, h)

    init {
        require(w % 2 == 0 && h % 2 == 0) { "odd frame size ${w}x$h" }
        out.parentFile?.mkdirs()
        val fmt = MediaFormat.createVideoFormat("video/avc", w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (w * h * fps * 0.15).toInt())
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec = MediaCodec.createEncoderByType("video/avc")
        // e.g. a size the hardware encoder refuses, or no room for the file: free what was made.
        surface = try {
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.createInputSurface().also { codec.start() }
        } catch (e: Throwable) { runCatching { codec.release() }; throw e }
        muxer = try { MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) }
            catch (e: Throwable) { runCatching { codec.stop() }; runCatching { codec.release() }; runCatching { surface.release() }; throw e }
    }

    companion object { private const val END_TIMEOUT_MS = 10_000L }

    fun add(bmp: Bitmap) {
        val canvas = surface.lockCanvas(dst)
        canvas.drawBitmap(bmp, null, dst, null)
        surface.unlockCanvasAndPost(canvas)
        drain(false)
    }

    fun finish() {
        try {
            codec.signalEndOfInputStream()
            drain(true)
        } finally { release() }
    }

    fun abort() { runCatching { release() }; out.delete() }

    private fun release() {
        runCatching { codec.stop() }; runCatching { codec.release() }; runCatching { surface.release() }
        if (muxing) runCatching { muxer.stop() }
        runCatching { muxer.release() }
        muxing = false
    }

    private fun drain(end: Boolean) {
        // At the end, wait for the encoder's last buffer, but not forever: some drivers never send
        // it after an error, and the run would hang on "saving" with no way out.
        var idleSince = System.currentTimeMillis()
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 10_000L)
            if (idx != MediaCodec.INFO_TRY_AGAIN_LATER) idleSince = System.currentTimeMillis()
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                    else if (System.currentTimeMillis() - idleSince > END_TIMEOUT_MS)
                        throw IllegalStateException("מקודד הווידאו לא סיים לשמור את הסרטון")
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat); muxer.start(); muxing = true
                }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxing) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        info.presentationTimeUs = outFrame * 1_000_000L / fps
                        outFrame++
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }
}

/** Copies a finished video into the gallery (Movies/Vidzy). */
object Gallery {
    /** Videos go to Movies/Vidzy, images (image mode) to Pictures/Vidzy. */
    fun save(ctx: Context, file: File): Uri {
        val image = VideoLibrary.isImage(file)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, VideoLibrary.mime(file))
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (image) "Pictures/Vidzy" else "Movies/Vidzy")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val target = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val uri = r.insert(target, values) ?: error(if (image) "הגלריה לא קיבלה את התמונה" else "הגלריה לא קיבלה את הסרטון")
        try {
            (r.openOutputStream(uri) ?: error("לא ניתן לכתוב לגלריה")).use { os -> file.inputStream().use { it.copyTo(os) } }
        } catch (e: Throwable) {
            runCatching { r.delete(uri, null, null) }  // no half-written, hidden entry left behind
            throw e
        }
        values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        r.update(uri, values, null, null)
        L.i("video", "saved ${file.name} to gallery (${file.length() shr 10} KB)")
        return uri
    }
}
