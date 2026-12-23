package com.vidzy.app.post

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** Sound as floats (-1..1), channels interleaved. */
class Pcm(val rate: Int, val ch: Int, val data: FloatArray) {
    init { require(ch > 0 && rate > 0 && data.size % ch == 0) { "bad sound: $rate Hz, $ch channels, ${data.size} values" } }
    /** Length in samples per channel. */
    val n get() = data.size / ch
    val seconds get() = n / rate.toDouble()
}

/** Edits the sound to follow the picture. Plain math, no Android. */
object Sound {
    const val RATE = 48_000
    const val CH = 2

    /** Stereo at 48 kHz, the shape everything is mixed and saved in. */
    fun normalize(p: Pcm): Pcm {
        val st = if (p.ch == 2) p.data else FloatArray(p.n * 2) { i -> p.data[(i / 2) * p.ch + if (p.ch > 1) i % 2 else 0] }
        if (p.rate == RATE) return Pcm(RATE, CH, st)
        val n = (p.n.toLong() * RATE / p.rate).toInt()
        val out = FloatArray(n * CH)
        val step = p.rate.toDouble() / RATE
        for (i in 0 until n) {
            val x = i * step; val k = floor(x).toInt(); val t = (x - k).toFloat()
            for (c in 0 until CH) {
                fun s(j: Int) = st[(k + j).coerceIn(0, p.n - 1) * CH + c]
                val a = s(-1); val b = s(0); val d = s(1); val e = s(2)      // cubic through four samples
                out[i * CH + c] = b + 0.5f * t * (d - a + t * (2 * a - 5 * b + 4 * d - e + t * (3 * (b - d) + e - a)))
            }
        }
        return Pcm(RATE, CH, out)
    }

    /** [n] samples from [from]; silence where the source has none. */
    fun slice(p: Pcm, from: Int, n: Int): Pcm {
        val out = FloatArray(n * p.ch)
        val a = from.coerceIn(0, p.n); val b = (from.toLong() + n).coerceIn(a.toLong(), p.n.toLong()).toInt()
        if (b > a) System.arraycopy(p.data, a * p.ch, out, (a - from) * p.ch, (b - a) * p.ch)
        return Pcm(p.rate, p.ch, out)
    }

    fun reverse(p: Pcm): Pcm {
        val n = p.n
        return Pcm(p.rate, p.ch, FloatArray(p.data.size) { i -> p.data[(n - 1 - i / p.ch) * p.ch + i % p.ch] })
    }

    /** Joins pieces; a 5 ms dip at each joint keeps it from clicking. */
    fun join(parts: List<Pcm>, soft: Boolean = true): Pcm {
        val f = parts.first()
        val out = FloatArray(parts.sumOf { it.data.size })
        var at = 0
        parts.forEachIndexed { k, p ->
            require(p.ch == f.ch && p.rate == f.rate) { "different sound shapes" }
            val d = if (soft) fade(p, if (k > 0) 0.005 else 0.0, if (k < parts.size - 1) 0.005 else 0.0).data else p.data
            System.arraycopy(d, 0, out, at, d.size); at += d.size
        }
        return Pcm(f.rate, f.ch, out)
    }

    fun fade(p: Pcm, inSec: Double, outSec: Double): Pcm {
        val a = minOf((inSec * p.rate).toInt(), p.n); val b = minOf((outSec * p.rate).toInt(), p.n)
        if (a == 0 && b == 0) return p
        val d = p.data.copyOf()
        for (i in 0 until a) for (c in 0 until p.ch) d[i * p.ch + c] *= i / a.toFloat()
        for (i in 0 until b) for (c in 0 until p.ch) d[(p.n - 1 - i) * p.ch + c] *= i / b.toFloat()
        return Pcm(p.rate, p.ch, d)
    }

    /** One pass of the picture's motion, in sound: the same cuts [Timeline.cycle] makes. */
    fun cycle(p: Pcm, r: IntRange, fps: Int, motion: Motion): Pcm {
        fun at(frame: Int) = (frame.toLong() * p.rate / fps).toInt()
        fun part(a: Int, endExclusive: Int) = slice(p, at(a), at(endExclusive) - at(a))
        val len = r.last - r.first + 1
        return when (motion) {
            Motion.FORWARD -> part(r.first, r.last + 1)
            Motion.REVERSE -> reverse(part(r.first, r.last + 1))
            Motion.BOOMERANG -> if (len <= 2) part(r.first, r.last + 1)
                else join(listOf(part(r.first, r.last + 1), reverse(part(r.first + 1, r.last))))
            Motion.LOOP -> {
                val n = Timeline.loopFade(len)
                if (n == 0) part(r.first, r.last + 1) else {
                    val main = part(r.first, r.last + 1 - n); val tail = part(r.last + 1 - n, r.last + 1)
                    val f = minOf(tail.n, main.n)
                    val d = main.data.copyOf()
                    for (i in 0 until f) {
                        val x = (i + 0.5) / f * PI / 2
                        for (c in 0 until p.ch) { val k = i * p.ch + c; d[k] = (d[k] * sin(x) + tail.data[k] * cos(x)).toFloat() }
                    }
                    Pcm(p.rate, p.ch, d)
                }
            }
        }
    }

    /**
     * Changes the length to [outN] samples and keeps the pitch (WSOLA: short overlapping pieces,
     * each taken from the spot that continues the last one best), so slow motion does not growl.
     */
    fun stretch(p: Pcm, outN: Int): Pcm {
        if (outN == p.n || p.n == 0) return if (outN == p.n) p else Pcm(p.rate, p.ch, FloatArray(outN * p.ch))
        val win = p.rate / 25 / 2 * 2; val hop = win / 2; val seek = p.rate / 100
        if (p.n < win * 2 || outN < win) {  // too short to stretch: repeat or cut
            return Pcm(p.rate, p.ch, FloatArray(outN * p.ch) { p.data[(it / p.ch % p.n) * p.ch + it % p.ch] })
        }
        val mono = FloatArray(p.n) { i -> var s = 0f; for (c in 0 until p.ch) s += p.data[i * p.ch + c]; s }
        val hann = FloatArray(win) { (0.5 - 0.5 * cos(2 * PI * (it + 0.5) / win)).toFloat() }
        val out = FloatArray((outN + win) * p.ch)
        val ratio = p.n.toDouble() / outN
        var prev = -1
        var o = -hop    // the first piece starts half a window early, so the opening is at full level
        while (o < outN) {
            val want = (o * ratio).toInt()
            var from = want
            if (prev >= 0) {
                // The piece that would follow naturally, and the most similar one near the wanted spot.
                val natural = prev + hop
                var best = -Double.MAX_VALUE
                var s = maxOf(want - seek, -hop); val e = minOf(want + seek, p.n - hop)
                while (s <= e) {
                    var dot = 0.0; var en = 1e-9
                    var i = 0
                    while (i < win) {
                        val a = mono.getOrElse(natural + i) { 0f }; val b = mono.getOrElse(s + i) { 0f }
                        dot += a * b; en += b * b; i += 4
                    }
                    val score = dot / sqrt(en)
                    if (score > best) { best = score; from = s }
                    s += 4
                }
            }
            for (i in 0 until win) {
                val di = o + i; val si = from + i
                if (di < 0 || si < 0 || si >= p.n) continue
                for (c in 0 until p.ch) out[di * p.ch + c] += p.data[si * p.ch + c] * hann[i]
            }
            prev = from
            o += hop
        }
        return Pcm(p.rate, p.ch, out.copyOf(outN * p.ch))
    }

    /** The video's own sound after the edit: same cuts, order, repeats and speed as the picture. */
    fun follow(p: Pcm, r: IntRange, fps: Int, spec: EditSpec, seconds: Double): Pcm {
        val one = cycle(normalize(p), r, fps, spec.motion)
        val all = if (spec.repeat <= 1) one else join(List(spec.repeat) { one }, soft = spec.motion != Motion.LOOP)
        return stretch(all, (seconds * RATE).toInt())
    }

    /** A song under the whole video: from [startSec], again from there if it is too short, fading out at the end. */
    fun music(p: Pcm, seconds: Double): Pcm {
        val s = normalize(p); val n = (seconds * RATE).toInt()
        require(s.n > 0) { "השיר ריק" }
        val fill = if (s.n >= n) slice(s, 0, n) else slice(join(List(n / s.n + 1) { s }), 0, n)
        return fade(fill, 0.03, minOf(0.6, seconds / 4))
    }

    /** Adds sounds at their volumes. Loud peaks are rounded off instead of cracking. */
    fun mix(parts: List<Pair<Pcm, Float>>): Pcm {
        val n = parts.maxOf { it.first.data.size }
        val out = FloatArray(n)
        for ((p, v) in parts) for (i in p.data.indices) out[i] += p.data[i] * v
        for (i in out.indices) {
            val x = out[i]; val a = if (x < 0) -x else x
            if (a > 0.8f) { val y = 0.8f + 0.2f * (1 - 1 / (1 + (a - 0.8f) / 0.2f)); out[i] = if (x < 0) -y else y }
        }
        return Pcm(parts[0].first.rate, parts[0].first.ch, out)
    }
}
