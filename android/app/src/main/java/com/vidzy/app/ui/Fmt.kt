package com.vidzy.app.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Number and time formatting shared by the screens (Hebrew units, Western digits). */
object Fmt {
    fun ms(ms: Long): String = when {
        ms < 1000 -> "$ms מ\"ש"
        ms < 60_000 -> "%.1f ש'".format(Locale.US, ms / 1000.0)
        else -> "%d:%02d דק'".format(Locale.US, ms / 60_000, (ms / 1000) % 60)
    }
    fun mb(mb: Long): String = if (mb < 0) "?" else ltr(if (mb >= 1024) "%.1f GB".format(Locale.US, mb / 1024.0) else "$mb MB")
    /** Keeps a Latin/number run (units, arrows, ranges) in its own order inside a Hebrew line. */
    fun ltr(s: String) = "\u2066$s\u2069"
    fun range(a: Any, b: Any, unit: String = "") = ltr("$a$unit→$b$unit")
    /** Battery chip text. Built without String.format: a literal '%' after the percent crashed it (apk-3). */
    fun battery(percent: Int, tempC: Float, charging: Boolean): String =
        "סוללה $percent% · ${Math.round(tempC)}°" + if (charging) " · בטעינה" else ""
    fun bytes(b: Long): String = mb(b shr 20)
    private val dt = ThreadLocal.withInitial { SimpleDateFormat("dd.MM HH:mm:ss", Locale.US) }
    private val tm = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    fun date(t: Long): String = dt.get()!!.format(Date(t))
    fun time(t: Long): String = tm.get()!!.format(Date(t))
}
