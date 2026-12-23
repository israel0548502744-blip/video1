package com.vidzy.app.lab

import com.vidzy.app.ui.Fmt
import java.util.Locale

/** The texts the user copies out of the lab, and the order things are shown in. No Android here. */
object LabSummary {
    data class Row(val key: String, val name: String, val verdict: Verdict?, val note: String, val state: String,
                   val typicalMs: Long?, val wins: Int, val diskBytes: Long, val hidden: Boolean)

    /** How many comparisons each model won. */
    fun wins(all: List<Comparison>): Map<String, Int> = all.mapNotNull { it.winner }.groupingBy { it }.eachCount()

    /** Everything about every model, grouped by the user's verdict, ready to paste into a chat. */
    fun text(rows: List<Row>, comparisons: Int, phone: String, app: String): String = buildString {
        append("סיכום מעבדת המודלים של Vidzy\n")
        append("טלפון: $phone · גרסה: $app · השוואות: $comparisons\n")
        for (v in listOf(Verdict.KEEP, Verdict.BAD, Verdict.UNSURE, null)) {
            val mine = rows.filter { it.verdict == v }
            if (mine.isEmpty()) continue
            append('\n').append(when (v) { Verdict.KEEP -> "להשאיר"; Verdict.BAD -> "לא טוב, אפשר להוריד"; Verdict.UNSURE -> "לא בטוח"; null -> "עוד לא דורג" }).append(":\n")
            for (r in mine) {
                append("• ${r.name} [${r.key}]: ").append(listOfNotNull(r.state,
                    r.typicalMs?.let { "בערך ${duration(it)}" },
                    r.wins.takeIf { it > 0 }?.let { if (it == 1) "ניצח בהשוואה אחת" else "ניצח ב-$it השוואות" },
                    r.diskBytes.takeIf { it > 0 }?.let { "תופס ${size(it)}" },
                    if (r.hidden) "מוסתר ממסך היצירה" else null).joinToString(", ")).append('\n')
                if (r.note.isNotBlank()) append("  הערה: ${r.note.trim()}\n")
            }
        }
    }.trimEnd()

    /** One comparison as text. [name] gives a model's name from its key. */
    fun text(c: Comparison, name: (String) -> String): String = buildString {
        append("השוואה ב-Vidzy, ${if (c.fast) "מהיר" else "איכותי"}, מספר התחלה ${c.seed}\n")
        append("התיאור: ${c.prompt}\n")
        for (i in c.items) {
            append("• ${name(i.key)}: ").append(if (i.status == LabStatus.OK) facts(i) else i.status.he)
            if (c.winner == i.key) append(", הכי טוב")
            i.note?.let { append(" ($it)") }
            append('\n')
        }
    }.trimEnd()

    fun facts(i: LabItem): String = listOfNotNull(
        duration(i.ms) + if (i.coolMs >= 1000) " (מתוכם ${duration(i.coolMs)} המתנה לקירור)" else "",
        if (i.width > 0) "${i.width}×${i.height}" else null,
        if (i.frames > 1) "${i.frames} פריימים" else null,
        if (i.peakMb > 0) "שיא זיכרון ${size(i.peakMb shl 20)}" else null,
        if (i.batteryC.isNaN() || i.batteryC <= 0) null else "סוללה עד ${Math.round(i.batteryC)} מעלות").joinToString(", ")

    /** Plain text for pasting: no direction marks, which some chats show as boxes. */
    private fun duration(ms: Long) = Fmt.ms(ms)
    private fun size(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(Locale.US, b / (1L shl 30).toDouble()) else "${b shr 20} MB"

    /** "Result א", "Result ב": names for a blind comparison. */
    fun blindName(position: Int) = "תוצאה " + ('א' + position.coerceIn(0, 8)) + "'"

    /** A blind comparison shows its results in an order that gives nothing away, the same one every time. */
    fun order(c: Comparison): List<LabItem> =
        if (c.blind && c.winner == null) c.items.shuffled(java.util.Random(c.id.hashCode().toLong())) else c.items

    /** The time a comparison should take: the known times added up, and how many models have none yet. */
    fun estimate(times: List<Long?>): Pair<Long, Int> = times.filterNotNull().sum() to times.count { it == null }

    /** What a deletion really frees. Files another model shares ([links] > 1) stay on the phone. */
    data class Freed(val freed: Long, val shared: Long)
    fun freed(files: List<Pair<Long, Long>>): Freed =
        files.partition { it.second <= 1 }.let { (own, shared) -> Freed(own.sumOf { it.first }, shared.sumOf { it.first }) }
}
