package com.vidzy.app.log

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.vidzy.app.ui.Fmt

/**
 * Plain-text reports for the copy buttons in "דוחות ותקלות": one run, one crash, or everything in
 * one block, so a report can be pasted into a chat as is. Same content as the zip export
 * (prompts only if the user turned that on, since params are already redacted when recorded).
 */
object ReportText {
    /** Android's clipboard passes through a binder call (about 1 MB); longer text is cut. */
    const val MAX_CHARS = 300_000

    fun line(ev: Event) = buildString {
        append(Fmt.time(ev.time)).append(' ').append(ev.level.code).append(' ').append(ev.area)
        ev.stage?.let { append(" [").append(it).append(']') }
        ev.ms?.let { append(" ").append(it).append("ms") }
        append("  ").append(ev.msg)
        if (ev.extra.isNotEmpty()) append("  ").append(ev.extra.entries.joinToString(" ") { "${it.key}=${it.value}" })
    }

    fun run(r: RunRec, lines: List<Event> = emptyList()) = buildString {
        append("ריצה ").append(r.id).append(" · ").append(r.kind).append(" · ").append(r.model).append('\n')
        append("מצב: ").append(r.status.he).append(" · זמן כולל: ").append(Fmt.ms(r.totalMs)).append('\n')
        append("התחלה: ").append(Fmt.date(r.start)).append('\n')
        append("שיא זיכרון: ").append(r.peakRss).append(" MB").append('\n')
        append("חום: ").append(r.thermalStart).append(" → ").append(r.thermalEnd)
        append(" · סוללה: ").append(r.batteryStart).append("% → ").append(r.batteryEnd).append('%')
        if (r.charging) append(" (בטעינה)")
        append('\n')
        r.failedStage?.let { append("נכשל בשלב: ").append(it).append('\n') }
        r.error?.let { append("שגיאה: ").append(it).append('\n') }
        if (r.params.isNotEmpty()) {
            append("פרמטרים:\n")
            r.params.forEach { (k, v) -> append("  ").append(k).append(" = ").append(v ?: "—").append('\n') }
        }
        if (r.stages.isNotEmpty()) {
            append("שלבים:\n")
            r.stages.forEach { s ->
                append("  ").append(s.name).append(": ").append(Fmt.ms(s.ms))
                if (!s.ok) append(" (נכשל)")
                append(" · זיכרון ").append(s.rssStart).append("→").append(s.rssEnd).append(" MB")
                append(" · פנוי ").append(s.availStart).append("→").append(s.availEnd).append(" MB")
                append(" · חום ").append(s.thermal)
                s.note?.let { append(" · ").append(it) }
                append('\n')
            }
        }
        if (lines.isNotEmpty()) {
            append("שורות לוג (").append(lines.size).append("):\n")
            lines.takeLast(400).forEach { append(line(it)).append('\n') }
        }
    }

    fun crash(c: CrashRec) = buildString {
        append("קריסה · ").append(Fmt.date(c.time)).append(" · ").append(c.kind).append(" · ").append(c.reason).append('\n')
        if (c.rssMb > 0 || c.pssMb > 0) append("זיכרון ביציאה: RSS ").append(c.rssMb).append(" MB · PSS ").append(c.pssMb).append(" MB\n")
        if (c.detail.isNotBlank()) append(c.detail).append('\n')
    }

    /** Everything in one block: device, crashes, then runs (newest first), each run with its log lines. */
    fun all(device: String, runs: List<RunRec>, crashes: List<CrashRec>, events: List<Event>) = buildString {
        append("דוח Vidzy מלא\n\n== התקן ==\n").append(device.trim()).append("\n\n")
        append("== קריסות (").append(crashes.size).append(") ==\n")
        crashes.sortedByDescending { it.time }.forEach { append(crash(it)).append('\n') }
        if (crashes.isEmpty()) append("אין.\n\n")
        append("== ריצות (").append(runs.size).append(") ==\n")
        val byRun = events.groupBy { it.run }
        runs.sortedByDescending { it.start }.forEach { append(run(it, byRun[it.id].orEmpty())).append('\n') }
        if (runs.isEmpty()) append("אין.\n")
    }

    /** Cuts to [MAX_CHARS], keeping the start (newest reports come first). */
    fun clip(text: String): String =
        if (text.length <= MAX_CHARS) text
        else text.take(MAX_CHARS) + "\n…(נחתך: הדוח ארוך מדי להעתקה. הדוח המלא: ייצוא zip)"

    /** Copies to the clipboard; returns whether the text had to be cut. */
    fun copy(ctx: Context, label: String, text: String): Boolean {
        val cut = text.length > MAX_CHARS
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, clip(text)))
        L.i("ui", "report copied", extra = mapOf("label" to label, "chars" to text.length, "cut" to cut))
        return cut
    }
}
