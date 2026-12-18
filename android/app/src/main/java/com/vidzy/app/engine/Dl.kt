package com.vidzy.app.engine

import java.io.IOException

/** An HTTP answer that is not the file: [code] for the retry rule, a Hebrew [message] for the user. */
class HttpError(val code: Int, message: String) : IOException(message)

/**
 * Download rules that need no Android (where to resume, which errors to retry, how long to wait,
 * what to tell the user), kept apart from [Packs] so they are unit-tested.
 */
object Dl {
    /** Failed tries in a row, with no new bytes in between, before a file is given up. */
    const val MAX_TRIES_WITHOUT_PROGRESS = 6

    const val NO_SPACE = "אין מספיק מקום פנוי בטלפון כדי להמשיך בהורדה. אפשר לפנות מקום ולהוריד שוב; מה שכבר ירד נשמר"

    /**
     * Where a file continues from. A file at (or over) its full size reaches this point only when
     * its check failed, so it starts again from 0; asking the server for "bytes=size-" would only
     * get HTTP 416 on every try.
     */
    fun resumeFrom(existing: Long, size: Long): Long = if (existing in 1 until size) existing else 0L

    /** The bytes of a file that count as done in the overall progress (never more than its size). */
    fun counted(existing: Long, size: Long): Long = existing.coerceIn(0L, maxOf(0L, size))

    /** 2, 4, 8, 16, 30, 30… seconds. */
    fun backoffMs(attempt: Int): Long = minOf(30_000L, 2_000L shl (attempt - 1).coerceIn(0, 4))

    /** 4xx answers are final, except a timeout (408), "too many requests" (429) and a bad range (416, retried from 0). */
    fun retryable(code: Int): Boolean = code == 408 || code == 416 || code == 429 || code >= 500

    /** Whether [e] (or what caused it) is the disk being full. */
    fun isNoSpace(e: Throwable?): Boolean {
        var t = e
        var depth = 0
        while (t != null && depth++ < 8) {
            val m = t.message.orEmpty()
            if ("ENOSPC" in m || "No space left" in m) return true
            t = t.cause
        }
        return false
    }

    fun httpMessage(code: Int, name: String): String = when (code) {
        401, 403 -> "השרת לא נותן להוריד את $name (HTTP $code). ייתכן שהקישור כבר לא פתוח"
        404, 410 -> "הקובץ $name לא נמצא בשרת (HTTP $code)"
        416 -> "השרת לא הסכים להמשיך את $name מהאמצע (HTTP 416). מוריד אותו מההתחלה"
        429 -> "השרת עמוס כרגע (HTTP 429). כדאי לנסות שוב בעוד כמה דקות"
        in 500..599 -> "תקלה בשרת ההורדות (HTTP $code). כדאי לנסות שוב מאוחר יותר"
        else -> "ההורדה של $name נכשלה (HTTP $code)"
    }

    /** Progress between 0 and 1, also when the total is 0 or unknown. */
    fun fraction(done: Long, total: Long): Float = if (total <= 0L) 0f else clamp((done.toDouble() / total).toFloat())

    /** NaN, infinite or out-of-range progress becomes a valid 0..1 value (a NaN breaks the progress ring). */
    fun clamp(f: Float): Float = if (f.isNaN()) 0f else f.coerceIn(0f, 1f)
}
