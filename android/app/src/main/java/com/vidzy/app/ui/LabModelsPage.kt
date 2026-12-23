package com.vidzy.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.BuildConfig
import com.vidzy.app.Jobs
import com.vidzy.app.Nav
import com.vidzy.app.Tab
import com.vidzy.app.engine.Availability
import com.vidzy.app.engine.ModelSpec
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Packs
import com.vidzy.app.lab.Lab
import com.vidzy.app.lab.LabEntry
import com.vidzy.app.lab.LabModels
import com.vidzy.app.lab.LabNav
import com.vidzy.app.lab.LabState
import com.vidzy.app.lab.LabStats
import com.vidzy.app.lab.LabSummary
import com.vidzy.app.log.RunRec

/** Every model: what it does, how it did on this phone, the user's verdict, hide and delete. */
@Composable
internal fun LabModelsPage() {
    val ctx = LocalContext.current
    val runs = rememberRuns()
    val tick = Packs.tick.intValue
    val idle = Jobs.active == null && Lab.running == null
    val wins = LabSummary.wins(Lab.comparisons)
    val disk = remember(tick, idle) { Models.all.associate { it.id to Packs.diskBytes(ctx, it.id) } }
    var delete by remember { mutableStateOf<ModelSpec?>(null) }

    Screen("המודלים והציונים", onBack = { LabNav.back() }) {
        val rated = Lab.notes.ratings.count { it.value.verdict != null }
        Section(Modifier.enter(0), title = "הסיכום שלך") {
            Text(if (rated == 0) "עוד לא דירגת אף מודל. אחרי שמדרגים, מעתיקים מכאן את הסיכום ומדביקים בצ'אט."
                else "דירגת $rated. הסיכום כולל את הציונים, ההערות, הזמנים והמקום שכל מודל תופס.", color = C.Sub, fontSize = 13.sp)
            PrimaryButton("העתקת הסיכום", Modifier.fillMaxWidth(), icon = Icons.Rounded.ContentCopy) {
                copyText(ctx, "summary", LabSummary.text(rows(runs, wins, disk), Lab.comparisons.size,
                    "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}", BuildConfig.VERSION_CODE.toString()))
            }
        }
        Models.all.forEachIndexed { i, spec ->
            ModelLabCard(spec, Modifier.enter(i + 1), LabModels.forModel(spec), runs, wins, disk[spec.id] ?: 0, tick, idle) { delete = spec }
        }
    }

    delete?.let { spec ->
        val f = remember(spec.id, tick) { Lab.freed(ctx, spec.id) }
        AlertDialog(
            onDismissRequest = { delete = null },
            title = { Text("למחוק את ${Fmt.ltr(spec.title)}?") },
            text = { Text("יתפנו ${Fmt.bytes(f.freed)}." + (if (f.shared > 0) " עוד ${Fmt.bytes(f.shared)} נשארים, כי מודל אחר משתמש באותם קבצים." else "") +
                " הסרטונים והציונים נשארים, ואפשר להוריד את המודל שוב אחר כך.") },
            confirmButton = { TextButton({ delete = null; Jobs.deleteModel(ctx, spec.id) }) { Text("מחיקה", color = C.Text) } },
            dismissButton = { TextButton({ delete = null }) { Text("ביטול", color = C.Sub) } },
            containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub,
        )
    }
}

private fun rows(runs: List<RunRec>, wins: Map<String, Int>, disk: Map<String, Long>): List<LabSummary.Row> = LabModels.entries().map { e ->
    val s = LabStats.of(e, runs)
    val r = Lab.notes.ratings[e.key]
    LabSummary.Row(e.key, e.name, r?.verdict, r?.note ?: "", s.state.he + (s.lastError?.let { " ($it)" } ?: ""), s.typicalMs,
        wins[e.key] ?: 0, disk[e.spec.id] ?: 0, e.spec.id in Lab.notes.hidden)
}

@Composable
private fun ModelLabCard(spec: ModelSpec, modifier: Modifier, entries: List<LabEntry>, runs: List<RunRec>, wins: Map<String, Int>,
                         disk: Long, tick: Int, idle: Boolean, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val state = remember(tick, idle, spec.id) { Packs.state(ctx, spec.id) }
    val installed = state is Packs.State.Ready
    Section(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Rounded.Memory, 42.dp, inverted = installed)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(spec.title, color = C.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(listOfNotNull(spec.backend.he, when {
                    disk > 0 -> "תופס ${Fmt.bytes(disk)}"
                    spec.totalBytes > 0 -> "${Fmt.bytes(spec.totalBytes)} להורדה"
                    else -> null
                }).joinToString(" · "), color = C.Sub, fontSize = 12.sp)
            }
        }
        Text(LabModels.about(spec), color = C.Text, fontSize = 14.sp)
        Text("רישיון: ${spec.license}", color = C.Faint, fontSize = 11.sp)
        if (entries.isEmpty()) {
            Row { Chip(if (spec.availability == Availability.DOWNLOAD) "עוד לא מחובר למעבדה" else spec.availability.he, strong = true) }
        }
        for (e in entries) {
            RowDivider()
            val s = LabStats.of(e, runs)
            if (e.runner.label != null) Text(e.runner.label, color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Row { Chip(s.state.he, strong = s.state == LabState.FAILED || s.state == LabState.MIXED) }
            Text(listOfNotNull(
                if (s.ok + s.failed > 0) "${s.ok} הצלחות, ${s.failed} כישלונות" else null,
                s.typicalMs?.let { "בדרך כלל ${Fmt.ms(it)}" },
                wins[e.key]?.let { if (it == 1) "ניצח פעם אחת" else "ניצח $it פעמים" },
                s.lastError?.let { "בפעם האחרונה: $it" }).joinToString(" · ").ifEmpty { e.runner.kind.he }, color = C.Sub, fontSize = 12.sp)
            RatingEditor(e.key)
        }
        if (Models.creatable.any { it.id == spec.id }) {
            RowDivider()
            ToggleRow("להציג במסך היצירה", if (spec.id in Lab.notes.hidden) "מוסתר עכשיו. הקבצים נשארים בטלפון" else null, spec.id !in Lab.notes.hidden) { Lab.setHidden(ctx, spec.id, !it) }
        }
        if (disk > 0) SoftButton("מחיקה מהטלפון (${Fmt.bytes(disk)})", Modifier.fillMaxWidth(), icon = Icons.Rounded.Delete, enabled = idle) { onDelete() }
        if (!installed && spec.availability == Availability.DOWNLOAD)
            SoftButton("להורדה במסך המודלים", Modifier.fillMaxWidth(), icon = Icons.Rounded.Download) { Nav.go(Tab.MODELS) }
    }
}
