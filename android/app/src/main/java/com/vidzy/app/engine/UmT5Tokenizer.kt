package com.vidzy.app.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.Normalizer

/**
 * SentencePiece Unigram tokenizer for UMT5-XXL (Wan's text encoder): NFKC, Metaspace ("▁" for
 * spaces, one prepended), Viterbi over the pieces, byte fallback for characters the vocabulary
 * lacks, then `</s>`. Ids: `<pad>` 0, `</s>` 1, `<unk>` 2 (google/umt5-xxl).
 *
 * The converted pack ships the vocabulary as text/umt5_vocab.bin, whose layout is not documented
 * (Latent Studio's runtime is closed). [parse] therefore tries the usual layouts of such files and
 * keeps the one that reads the whole file into exactly the expected number of pieces; it fails
 * with a clear message instead of guessing when none fits.
 */
class UmT5Tokenizer(private val pieces: List<String>, private val scores: FloatArray) {
    companion object {
        const val PAD_ID = 0
        const val EOS_ID = 1
        private const val SPACE = '▁'

        enum class Len { U8, U16, U32, VARINT, NUL }
        enum class Score { BEFORE, AFTER, NONE, BLOCK_AFTER }

        data class Layout(val header: Int, val len: Len, val score: Score) {
            override fun toString() = "header $header, length ${len.name}, score ${score.name}"
        }

        /** Reads umt5_vocab.bin. [expected]: the vocabulary size from umt5_te.json (256384). */
        fun parse(bytes: ByteArray, expected: Int = FastWanMath.TEXT_VOCAB): Pair<UmT5Tokenizer, String> {
            text(bytes, expected)?.let { return it to "text lines" }
            for (header in intArrayOf(0, 4, 8)) for (len in Len.entries) for (score in Score.entries) {
                val l = Layout(header, len, score)
                val r = runCatching { binary(bytes, expected, l) }.getOrNull() ?: continue
                return r to l.toString()
            }
            throw IllegalStateException("לא הצלחתי לקרוא את אוצר המילים של מקודד הטקסט (umt5_vocab.bin, ${bytes.size} בתים). " +
                "צריך את המבנה שלו מהסקריפט convert/fastwan_inspect.py")
        }

        private fun text(bytes: ByteArray, expected: Int): UmT5Tokenizer? {
            if (bytes.take(64).any { it.toInt() == 0 }) return null
            val s = runCatching { strictUtf8(bytes, 0, bytes.size) }.getOrNull() ?: return null
            val lines = s.split('\n').let { if (it.lastOrNull()?.isEmpty() == true) it.dropLast(1) else it }
            if (lines.size != expected) return null
            val p = ArrayList<String>(expected); val sc = FloatArray(expected)
            for ((i, line) in lines.withIndex()) {
                val tab = line.lastIndexOf('\t')
                if (tab < 0) { p += line; sc[i] = -i.toFloat() } else { p += line.substring(0, tab); sc[i] = line.substring(tab + 1).trim().toFloat() }
            }
            return UmT5Tokenizer(p, sc)
        }

        private fun strictUtf8(b: ByteArray, off: Int, n: Int): String =
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b, off, n)).toString()

        /** One binary layout; null unless it reads the whole file into exactly the count it names (or [expected]). */
        fun binary(bytes: ByteArray, expected: Int, l: Layout): UmT5Tokenizer? {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            // A header carries the piece count in its first 8 bytes. It can be below [expected]: the
            // real pack's file says 256300 pieces while the embedding table has 256384 rows (padding).
            val count = if (l.header > 0) {
                if (bytes.size < l.header) return null
                val c0 = bb.getInt(0); val c1 = if (l.header >= 8) bb.getInt(4) else -1
                when { c0 in 1..expected -> c0; c1 in 1..expected -> c1; else -> return null }
            } else expected
            var pos = l.header
            val end = if (l.score == Score.BLOCK_AFTER) bytes.size - 4 * count else bytes.size
            if (end < pos) return null
            val p = ArrayList<String>(count); val sc = FloatArray(count)
            var bad = 0
            for (i in 0 until count) {
                if (l.score == Score.BEFORE) { if (pos + 4 > end) return null; sc[i] = bb.getFloat(pos); pos += 4 }
                val n: Int
                when (l.len) {
                    Len.U8 -> { if (pos + 1 > end) return null; n = bytes[pos].toInt() and 0xFF; pos += 1 }
                    Len.U16 -> { if (pos + 2 > end) return null; n = bb.getShort(pos).toInt() and 0xFFFF; pos += 2 }
                    Len.U32 -> { if (pos + 4 > end) return null; n = bb.getInt(pos); pos += 4 }
                    Len.VARINT -> {
                        var v = 0; var shift = 0
                        while (true) {
                            if (pos >= end || shift > 28) return null
                            val b = bytes[pos++].toInt() and 0xFF
                            v = v or ((b and 0x7F) shl shift); shift += 7
                            if (b and 0x80 == 0) break
                        }
                        n = v
                    }
                    Len.NUL -> {
                        var e = pos
                        while (e < end && bytes[e].toInt() != 0) e++
                        if (e >= end) return null
                        n = e - pos
                    }
                }
                if (n < 0 || n > 256 || pos + n > end) return null
                val s = try { strictUtf8(bytes, pos, n) } catch (e: CharacterCodingException) { bad++; String(bytes, pos, n, Charsets.UTF_8) }
                p += s
                pos += n
                if (l.len == Len.NUL) pos += 1
                if (l.score == Score.AFTER) { if (pos + 4 > end) return null; sc[i] = bb.getFloat(pos); pos += 4 }
                if (l.score == Score.NONE) sc[i] = -kotlin.math.ln(1.0 + i).toFloat()
            }
            if (pos != end) return null
            if (l.score == Score.BLOCK_AFTER) for (i in 0 until count) sc[i] = bb.getFloat(end + 4 * i)
            // Sanity: unigram scores are finite log-probabilities, nearly all ≤ 0; pieces are text.
            if (sc.any { !it.isFinite() }) return null
            if (sc.count { it > 0.5f } > count / 100) return null
            if (bad > count / 100) return null
            if (p.size > 2 && p[EOS_ID] != "</s>" && p.take(4).none { it == "</s>" || it == "<pad>" }) return null
            return UmT5Tokenizer(p, sc)
        }
    }

    private val index = HashMap<String, Int>(pieces.size * 2)
    private var maxLen = 1
    private val unkId: Int
    private val byteIds = IntArray(256) { -1 }

    init {
        for ((i, s) in pieces.withIndex()) {
            if (s !in index) index[s] = i
            if (s.length > maxLen) maxLen = s.length
            if (s.length == 6 && s.startsWith("<0x") && s.endsWith(">")) s.substring(3, 5).toIntOrNull(16)?.let { byteIds[it] = i }
        }
        unkId = index["<unk>"] ?: 2
    }

    val size get() = pieces.size
    fun piece(id: Int) = pieces[id]

    fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).replace(Regex("\\s+"), " ").trim()

    /** Piece ids without `</s>`. */
    fun encodeRaw(text: String): List<Int> {
        val n0 = normalize(text)
        if (n0.isEmpty()) return emptyList()
        val s = (SPACE + n0).replace(' ', SPACE)
        val n = s.length
        val best = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val back = IntArray(n + 1) { -1 }
        val start = IntArray(n + 1) { -1 }
        best[0] = 0.0
        for (i in 0 until n) {
            if (best[i] == Double.NEGATIVE_INFINITY) continue
            for (j in i + 1..minOf(n, i + maxLen)) {
                val id = index[s.substring(i, j)] ?: continue
                val c = best[i] + scores[id]
                if (c > best[j]) { best[j] = c; back[j] = id; start[j] = i }
            }
            // A character no piece covers: one step at a penalty, spelled out in bytes below.
            val j = if (Character.isHighSurrogate(s[i]) && i + 1 < n) i + 2 else i + 1
            // Only where no piece ends at all, so a known piece is never replaced by the fallback.
            if (back[j] == -1 && best[i] - 10.0 > best[j]) { best[j] = best[i] - 10.0; back[j] = -2; start[j] = i }
        }
        val out = ArrayList<Int>()
        var p = n
        while (p > 0) {
            val id = back[p]
            val st = start[p]
            if (st < 0) break
            if (id == -2) {
                val bytes = s.substring(st, p).toByteArray(Charsets.UTF_8)
                if (bytes.all { byteIds[it.toInt() and 0xFF] >= 0 }) for (k in bytes.indices.reversed()) out += byteIds[bytes[k].toInt() and 0xFF]
                else out += unkId
            } else out += id
            p = st
        }
        out.reverse()
        return out
    }

    /** Ids ending in `</s>`, at most [max] of them (no padding: the caller pads). */
    fun encode(text: String, max: Int = FastWanMath.TEXT_MAX): IntArray {
        val body = encodeRaw(text).take(max - 1)
        return (body + EOS_ID).toIntArray()
    }
}
