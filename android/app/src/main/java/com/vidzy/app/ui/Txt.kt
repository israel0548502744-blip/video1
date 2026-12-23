package com.vidzy.app.ui

/** Plain-text helpers for the Hebrew UI. No Android classes here, so they run in plain unit tests. */
object Txt {
    private val hebrew = Regex("[\u0590-\u05FF]")

    /** True when the text has Hebrew letters (the models understand English only). */
    fun hasHebrew(s: String) = hebrew.containsMatchIn(s)

    /**
     * At most [max] characters, cut between words. For English prompts on the Hebrew screens: Compose's
     * own ellipsis cuts letters off the edge of a left-to-right line that is aligned to the right.
     */
    fun short(s: String, max: Int): String {
        val t = s.trim()
        if (t.length <= max) return t
        val cut = t.take(max)
        return (cut.substringBeforeLast(' ').takeIf { it.length > max / 2 } ?: cut).trimEnd(' ', ',', '.') + "…"
    }

    // Runs that the bidi algorithm turns around inside a Hebrew line:
    // "480×832" shows as "832×480", "80% / 79%" as "79% / 80%", "16 fps" as "fps 16".
    private const val NUM = """\d+(?:[.,]\d+)*%?"""
    private val ltrRun = Regex("""$NUM(?:\s*[×x/→:\-]\s*$NUM)+(?:\s*(?:fps|MB|GB|KB)\b)?|$NUM\s+(?:fps|MB|GB|KB)\b""")

    /** Wraps each such run in a left-to-right isolate, so it reads as written. */
    fun bidi(s: String): String = ltrRun.replace(s) { m -> Fmt.ltr(m.value) }

    /**
     * Time left, from the progress seen since [startMs]: null until there is enough to go on
     * (10 seconds and half a percent), so the first guess isn't wild.
     */
    fun etaMs(startMs: Long, startFraction: Float, nowMs: Long, fraction: Float): Long? {
        val dt = nowMs - startMs
        val df = fraction - startFraction
        if (dt < 10_000 || df < 0.005f || fraction >= 1f) return null
        return ((1f - fraction) / df * dt).toLong()
    }

    /**
     * Why an action on the screen failed, in Hebrew, for the banner. The exception itself (often in
     * English) still goes to the log; the user gets the reason and where to look.
     */
    fun whyFailed(t: Throwable): String {
        val chain = generateSequence(t) { it.cause }.take(8).toList()
        val text = chain.joinToString(" ") { it.javaClass.name + " " + (it.message ?: "") }
        return when {
            "ENOSPC" in text || "No space left" in text -> "אין מספיק מקום פנוי בטלפון. אפשר לפנות מקום ולנסות שוב."
            "ActivityNotFoundException" in text -> "לא נמצאה בטלפון אפליקציה שיכולה לפתוח את זה."
            chain.any { it is OutOfMemoryError } -> "נגמר הזיכרון. כדאי לסגור אפליקציות אחרות ולנסות שוב."
            chain.any { it is SecurityException } -> "לאפליקציה אין הרשאה לזה."
            else -> "משהו השתבש. הפרטים נשמרו במסך דוחות."
        }
    }
}
