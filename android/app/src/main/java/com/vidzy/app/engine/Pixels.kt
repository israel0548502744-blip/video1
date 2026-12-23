package com.vidzy.app.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

/** Between Android pictures and the -1..1 tensors of image and video models. */
object Pixels {
    fun toPlanar(b: Bitmap): FloatArray {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return toPlanar(px)
    }

    /** ARGB pixels -> [3, H, W] in [-1, 1]. */
    fun toPlanar(px: IntArray): FloatArray {
        val n = px.size
        val out = FloatArray(3 * n)
        for (i in 0 until n) {
            out[i] = ((px[i] shr 16) and 0xFF) / 127.5f - 1f
            out[n + i] = ((px[i] shr 8) and 0xFF) / 127.5f - 1f
            out[2 * n + i] = (px[i] and 0xFF) / 127.5f - 1f
        }
        return out
    }

    private fun byte(v: Float) = if (v.isNaN()) 0 else ((v + 1f) * 127.5f + 0.5f).toInt().coerceIn(0, 255)

    /**
     * Frame [f] of a decoder's output [v] in [-1, 1], as ARGB pixels. The layout is read from [shape]:
     * [1,3,F,H,W], [1,F,3,H,W], [1,F,H,W,3], or the same without the batch or (one frame) without F.
     */
    fun frame(v: FloatArray, shape: LongArray, f: Int, frames: Int, w: Int, h: Int): IntArray {
        val hw = w * h
        require(v.size == 3 * hw * frames) { "decoder output has ${v.size} values" }
        val s = shape.dropWhile { it == 1L }
        val F = frames.toLong(); val H = h.toLong(); val W = w.toLong()
        fun like(vararg d: Long) = s == d.dropWhile { it == 1L }
        val step: Int; val off: IntArray
        when {
            like(3, F, H, W) || (frames == 1 && like(3, H, W)) -> { step = 1; off = IntArray(3) { (it * frames + f) * hw } }
            like(F, 3, H, W) -> { step = 1; off = IntArray(3) { (f * 3 + it) * hw } }
            like(F, H, W, 3) -> { step = 3; off = IntArray(3) { f * hw * 3 + it } }
            else -> throw IllegalStateException("מבנה תמונה לא מוכר: ${shape.joinToString("×")}")
        }
        return IntArray(hw) { i ->
            (0xFF shl 24) or (byte(v[off[0] + i * step]) shl 16) or (byte(v[off[1] + i * step]) shl 8) or byte(v[off[2] + i * step])
        }
    }
}

/**
 * A small "AI" label in the corner of the picture. LTX-Video's license (Attachment A) forbids
 * passing its output on without saying clearly that a machine made it, so its videos carry the label.
 */
object AiMark {
    fun draw(b: Bitmap) {
        val c = Canvas(b)
        val s = minOf(b.width, b.height) * 0.05f
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = s; isFakeBoldText = true }
        val m = s * 0.5f
        val tw = text.measureText("AI")
        val box = RectF(m, b.height - m - s * 1.4f, m + tw + s * 0.8f, b.height - m)
        c.drawRoundRect(box, s * 0.35f, s * 0.35f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) })
        c.drawText("AI", box.left + s * 0.4f, box.bottom - s * 0.35f, text)
    }
}
