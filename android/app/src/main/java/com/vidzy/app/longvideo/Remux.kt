package com.vidzy.app.longvideo

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.vidzy.app.engine.VideoEncoder
import com.vidzy.app.log.L
import com.vidzy.app.post.VideoInfo
import com.vidzy.app.post.VideoReader
import java.io.File
import java.nio.ByteBuffer

/**
 * The parts, one after the other, in one MP4. All parts come from the same encoder with the same
 * settings, so their pictures are copied as they are: quick, and no quality is lost. If the headers
 * differ, or the copy does not hold every picture, the parts are decoded and encoded again instead.
 */
object Remux {
    fun join(parts: List<File>, out: File) {
        require(parts.isNotEmpty())
        val t0 = System.currentTimeMillis()
        val want = parts.sumOf { VideoInfo.of(it).frames }
        val tmp = File(out.path + ".tmp").apply { delete() }
        val copied = runCatching { copy(parts, tmp) && VideoInfo.of(tmp).frames == want }
            .onFailure { L.w("long", "copying the parts failed: ${it.message}") }.getOrDefault(false)
        if (!copied) { tmp.delete(); encode(parts, tmp) }
        if (!tmp.renameTo(out)) { out.delete(); check(tmp.renameTo(out)) { "לא ניתן לשמור את הסרטון המחובר" } }
        L.i("long", "joined ${parts.size} parts, $want frames, ${if (copied) "copied" else "encoded again"}, ${System.currentTimeMillis() - t0} ms")
    }

    private fun header(f: MediaFormat) = listOf("csd-0", "csd-1").map { k ->
        if (f.containsKey(k)) f.getByteBuffer(k)?.duplicate()?.let { b -> b.rewind(); ByteArray(b.remaining()).also { b.get(it) }.toList() } else null
    }

    /** False when the parts don't have the same header. */
    private fun copy(parts: List<File>, out: File): Boolean {
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false; var done = false
        try {
            var track = -1; var head: List<List<Byte>?>? = null
            var offset = 0L
            val buf = ByteBuffer.allocateDirect(4 shl 20)
            val info = MediaCodec.BufferInfo()
            for (p in parts) {
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(p.path)
                    val t = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                    val f = ex.getTrackFormat(t)
                    ex.selectTrack(t)
                    if (head == null) { head = header(f); track = muxer.addTrack(f); muxer.start(); started = true }
                    else if (header(f) != head) return false
                    var n = 0; var first = Long.MAX_VALUE
                    while (true) {
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) break
                        if (first == Long.MAX_VALUE) first = ex.sampleTime
                        val key = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                        info.set(0, size, offset + ex.sampleTime - first, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(track, buf, info)
                        n++; ex.advance()
                    }
                    offset += n * 1_000_000L / Plan.FPS
                } finally { ex.release() }
            }
            done = true
            return true
        } finally {
            if (started) { if (done) muxer.stop() else runCatching { muxer.stop() } }
            runCatching { muxer.release() }
        }
    }

    private fun encode(parts: List<File>, out: File) {
        val a = VideoInfo.of(parts[0])
        val enc = VideoEncoder(out, a.w, a.h, Plan.FPS)
        try {
            for (p in parts) VideoReader.frames(p, 0 until VideoInfo.of(p).frames) { _, b -> enc.add(b) }
            enc.finish()
        } catch (e: Throwable) { enc.abort(); throw e }
    }
}
