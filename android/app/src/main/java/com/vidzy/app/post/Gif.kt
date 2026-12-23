package com.vidzy.app.post

import java.io.File
import java.io.OutputStream

/**
 * Animated GIF writer (GIF89a). One palette for the whole clip and a fixed dither pattern, so still
 * areas stay perfectly still; unchanged pixels are written as "same as before", which keeps files small.
 * Written for Vidzy, no outside code.
 */
class GifSink(private val out: File, private val tmp: File, private val fps: Int, private val check: () -> Unit = {}) : FrameSink {
    private var store: DiskFrames? = null
    private var n = 0
    private val hist = IntArray(32768)

    override fun add(f: Frame) {
        val s = store ?: DiskFrames(tmp, f.w, f.h).also { store = it }
        s.put(n++, f)
        for (i in f.px.indices step 2) hist[code(f.px[i])]++
    }

    fun finish() {
        val s = store ?: throw IllegalStateException("אין תמונות ל-GIF")
        val palette = Palette.build(hist)
        out.outputStream().buffered(1 shl 16).use { os ->
            val w = GifWriter(os, s.w, s.h, palette.colors)
            for (i in 0 until n) { check(); w.frame(palette.index(s.get(i)), Gif.delay(i, fps)) }
            w.end()
        }
        close()
    }

    fun close() { store?.close(); store = null }

    private fun code(p: Int) = (p shr 19 and 31 shl 10) or (p shr 11 and 31 shl 5) or (p shr 3 and 31)
}

object Gif {
    /** GIF times are in 1/100 s: rounding each frame's end (not its length) keeps the overall speed right. */
    fun delay(i: Int, fps: Int) = Math.round((i + 1) * 100.0 / fps).toInt() - Math.round(i * 100.0 / fps).toInt()
}

/** Up to 255 colours chosen from the clip's own (median cut), and the nearest one for each pixel. */
class Palette(val colors: IntArray) {
    private val nearest = ShortArray(32768) { -1 }

    private fun find(code: Int): Int {
        nearest[code].toInt().let { if (it >= 0) return it }
        val r = (code shr 10 and 31) * 255 / 31; val g = (code shr 5 and 31) * 255 / 31; val b = (code and 31) * 255 / 31
        var best = 0; var bestD = Int.MAX_VALUE
        for (i in colors.indices) {
            val c = colors[i]
            val dr = (c shr 16 and 255) - r; val dg = (c shr 8 and 255) - g; val db = (c and 255) - b
            val d = 3 * dr * dr + 6 * dg * dg + db * db
            if (d < bestD) { bestD = d; best = i }
        }
        nearest[code] = best.toShort()
        return best
    }

    fun index(f: Frame): ByteArray {
        val out = ByteArray(f.px.size)
        for (y in 0 until f.h) for (x in 0 until f.w) {
            val p = f.px[y * f.w + x]
            val d = BAYER[(y and 3) * 4 + (x and 3)]
            fun q(v: Int) = ((v + d).coerceIn(0, 255) * 31 + 127) / 255
            out[y * f.w + x] = find((q(p shr 16 and 255) shl 10) or (q(p shr 8 and 255) shl 5) or q(p and 255)).toByte()
        }
        return out
    }

    companion object {
        private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5).map { it - 7 }.toIntArray()
        const val MAX = 255   // the 256th is "transparent": the pixel did not change

        private class Box(val codes: IntArray, val hist: IntArray) {
            val weight = codes.sumOf { hist[it].toLong() }
            val axis: Int; val spread: Int
            init {
                val lo = intArrayOf(31, 31, 31); val hi = IntArray(3)
                for (c in codes) for (a in 0..2) { val v = c shr (10 - 5 * a) and 31; if (v < lo[a]) lo[a] = v; if (v > hi[a]) hi[a] = v }
                axis = (0..2).maxByOrNull { hi[it] - lo[it] }!!
                spread = hi[axis] - lo[axis]
            }
            fun color(): Int {
                var r = 0L; var g = 0L; var b = 0L
                for (c in codes) { val n = hist[c]; r += (c shr 10 and 31).toLong() * n; g += (c shr 5 and 31).toLong() * n; b += (c and 31).toLong() * n }
                fun v(s: Long) = Math.round(s * 255.0 / 31 / weight).toInt()
                return rgb(v(r), v(g), v(b))
            }
        }

        fun build(hist: IntArray): Palette {
            val used = hist.indices.filter { hist[it] > 0 }.toIntArray()
            require(used.isNotEmpty()) { "no colors" }
            val boxes = ArrayList<Box>().apply { add(Box(used, hist)) }
            while (boxes.size < MAX) {
                // Split the box with the most visible error: many pixels and a wide range.
                val b = boxes.filter { it.spread > 0 }.maxByOrNull { it.weight.toDouble() * it.spread * it.spread } ?: break
                val sorted = b.codes.sortedBy { it shr (10 - 5 * b.axis) and 31 }
                var acc = 0L; var cut = 0
                for ((i, c) in sorted.withIndex()) { acc += hist[c]; if (acc * 2 >= b.weight) { cut = i + 1; break } }
                // Never split between two equal values of the axis into an empty side.
                cut = cut.coerceIn(1, sorted.size - 1)
                boxes.remove(b)
                boxes += Box(sorted.subList(0, cut).toIntArray(), hist)
                boxes += Box(sorted.subList(cut, sorted.size).toIntArray(), hist)
            }
            return Palette(IntArray(boxes.size) { boxes[it].color() })
        }
    }
}

private class GifWriter(private val os: OutputStream, private val w: Int, private val h: Int, colors: IntArray) {
    private var before: ByteArray? = null

    init {
        os.write("GIF89a".toByteArray()); short(w); short(h)
        os.write(0xF7); os.write(0); os.write(0)              // global table of 256 colours
        for (i in 0 until 256) { val c = colors.getOrElse(i) { 0 }; os.write(c shr 16 and 255); os.write(c shr 8 and 255); os.write(c and 255) }
        os.write(byteArrayOf(0x21, 0xFF.toByte(), 11)); os.write("NETSCAPE2.0".toByteArray())
        os.write(byteArrayOf(3, 1, 0, 0, 0))                  // plays forever
    }

    private fun short(v: Int) { os.write(v and 255); os.write(v shr 8 and 255) }

    fun frame(idx: ByteArray, delay: Int) {
        val prev = before
        val data = if (prev == null) idx else ByteArray(idx.size) { if (idx[it] == prev[it]) TRANSPARENT else idx[it] }
        before = idx
        os.write(byteArrayOf(0x21, 0xF9.toByte(), 4, if (prev == null) 0x04 else 0x05)); short(delay); os.write(255); os.write(0)
        os.write(0x2C); short(0); short(0); short(w); short(h); os.write(0)
        lzw(data)
    }

    fun end() = os.write(0x3B)

    private fun lzw(data: ByteArray) {
        os.write(8)
        val block = ByteArray(255); var blockN = 0
        var acc = 0; var bits = 0
        fun byte(b: Int) { block[blockN++] = b.toByte(); if (blockN == 255) { os.write(255); os.write(block); blockN = 0 } }
        fun emit(code: Int, size: Int) { acc = acc or (code shl bits); bits += size; while (bits >= 8) { byte(acc and 255); acc = acc ushr 8; bits -= 8 } }
        val clear = 256; val stop = 257
        // Children of each code: a hash table keyed by (code, next byte).
        val keys = IntArray(HASH); val vals = IntArray(HASH)
        fun reset() = java.util.Arrays.fill(keys, -1)
        reset()
        var next = 258; var size = 9
        emit(clear, size)
        var cur = data[0].toInt() and 255
        for (i in 1 until data.size) {
            val c = data[i].toInt() and 255
            val key = (cur shl 8) or c
            var s = (key * -1640531527) ushr 19
            while (keys[s] != -1 && keys[s] != key) s = (s + 1) and (HASH - 1)
            if (keys[s] == key) { cur = vals[s]; continue }
            emit(cur, size)
            if (next < 4096) {
                keys[s] = key; vals[s] = next
                if (next == (1 shl size)) size++
                next++
            } else { emit(clear, size); reset(); next = 258; size = 9 }
            cur = c
        }
        emit(cur, size)
        // The reader adds one more code after the last one, which can widen the codes by a bit.
        if (next == (1 shl size) && size < 12) size++
        emit(stop, size)
        if (bits > 0) byte(acc and 255)
        if (blockN > 0) { os.write(blockN); os.write(block, 0, blockN) }
        os.write(0)
    }

    private companion object { const val HASH = 8192; const val TRANSPARENT: Byte = -1 }
}
