package com.vidzy.app.ui

import com.vidzy.app.engine.Gpu
import com.vidzy.app.engine.WanSelfTest
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.Jobs
import com.vidzy.app.Nav
import com.vidzy.app.Prefs
import com.vidzy.app.log.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Pane(val he: String) { RUNS("ריצות"), CRASHES("קריסות"), LOG("לוג"), SETTINGS("הגדרות") }

@Composable
fun ReportsScreen() {
    val ctx = LocalContext.current
    var pane by rememberSaveable { mutableStateOf(Pane.RUNS) }
    val runs by produceState(emptyList<RunRec>(), Runs.tick.intValue) { value = withContext(Dispatchers.IO) { Runs.all() } }
    val crashes by produceState(emptyList<CrashRec>(), Crashes.tick.intValue) { value = withContext(Dispatchers.IO) { Crashes.all() } }

    Nav.openRun?.let { id -> runs.firstOrNull { it.id == id }?.let { RunDetail(it) { Nav.openRun = null }; return } }

    Column(Modifier.fillMaxSize()) {
        TopBar("דוחות ותקלות", onBack = { Nav.go(com.vidzy.app.Tab.TOOLS) }) {
            CircleIcon(Icons.Rounded.ContentCopy, "העתקת כל הדוחות") { copyAll(ctx) }
            Spacer(Modifier.width(8.dp))
            CircleIcon(Icons.Rounded.IosShare, "ייצוא דוח") {
                Export.shareLater(ctx, "application/zip", { Jobs.message = it }) { Export.reportZip(it) }
            }
        }
        Box(Modifier.padding(horizontal = 16.dp)) {
            Segmented(Pane.entries, pane, { p ->
                when (p) {
                    Pane.CRASHES -> if (crashes.isEmpty()) p.he else "${p.he} (${crashes.size})"
                    Pane.RUNS -> runs.count { it.status != Status.OK }.let { if (it == 0) p.he else "${p.he} ($it✕)" }
                    else -> p.he
                }
            }) { pane = it }
        }
        Spacer(Modifier.height(12.dp))
        when (pane) {
            Pane.RUNS -> RunsPane(runs)
            Pane.CRASHES -> CrashesPane(crashes)
            Pane.LOG -> LogPane()
            Pane.SETTINGS -> SettingsPane()
        }
    }
}

@Composable
private fun RunsPane(runs: List<RunRec>) {
    val ctx = LocalContext.current
    val list = runs.sortedByDescending { it.start }
    Column(Modifier.fillMaxSize().verticalScrollable().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val failed = list.count { it.status != Status.OK && it.status != Status.RUNNING }
        Section {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("${list.size} ריצות")
                Chip("$failed לא הצליחו", strong = failed > 0)
            }
            Spacer(Modifier.height(6.dp))
            Text("כל יצירה ומדידה נשמרת כאן עם הזמן והזיכרון של כל שלב. נגיעה בריצה פותחת אותה.", color = C.Sub, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            SoftButton("העתקת כל הדוחות כטקסט אחד", Modifier.fillMaxWidth(), icon = Icons.Rounded.ContentCopy) { copyAll(ctx) }
        }
        if (list.isEmpty()) Section {
            Text("עוד אין ריצות. אחרי יצירה או מדידה הן יופיעו כאן.", color = C.Sub, fontSize = 13.sp)
        }
        if (list.isNotEmpty()) Section {
            list.take(200).forEachIndexed { i, r ->
                if (i > 0) RowDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { RunLine(r) { Nav.openRun = r.id } }
                    Spacer(Modifier.width(8.dp))
                    CircleIcon(Icons.Rounded.ContentCopy, "העתקת הדוח", size = 36.dp) { copyRun(ctx, r) }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** One run: parameters, every stage with its time and memory, and the run's own log lines. */
@Composable
private fun RunDetail(r: RunRec, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val lines by produceState(emptyList<Event>(), r.id) {
        value = withContext(Dispatchers.IO) { L.readAll().filter { it.run == r.id } }
    }
    Screen("ריצה ${r.id}", onBack = onBack) {
        Section {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(r.status.he, strong = r.status != Status.OK); Chip(modelName(r.model)); Chip(Fmt.ms(r.totalMs))
            }
            Spacer(Modifier.height(8.dp))
            InfoRow("התחלה", Fmt.date(r.start))
            InfoRow("שיא זיכרון של האפליקציה", Fmt.mb(r.peakRss))
            InfoRow("חום בהתחלה / בסוף", Sensors.thermalName(r.thermalStart) + " / " + Sensors.thermalName(r.thermalEnd))
            InfoRow("סוללה בהתחלה / בסוף", Fmt.ltr("${r.batteryStart}% / ${r.batteryEnd}%") + if (r.charging) " (בטעינה)" else "")
            r.failedStage?.let { InfoRow("נכשל בשלב", it) }
            r.error?.let { Spacer(Modifier.height(6.dp)); MonoBlock(it) }
            Spacer(Modifier.height(10.dp))
            SoftButton("העתקת הדוח", Modifier.fillMaxWidth(), icon = Icons.Rounded.ContentCopy) {
                copied(ReportText.copy(ctx, "ריצה ${r.id}", ReportText.run(r, lines)))
            }
        }
        Section(title = "פרמטרים") {
            r.params.forEach { (k, v) -> InfoRow(k, v?.toString() ?: "—") }
        }
        Section(title = "שלבים") {
            val total = r.totalMs.coerceAtLeast(1)
            r.stages.forEachIndexed { i, s ->
                if (i > 0) RowDivider()
                Column(Modifier.padding(vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.name, color = C.Text, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1)
                        if (!s.ok) { Chip("נכשל", strong = true); Spacer(Modifier.width(6.dp)) }
                        Text(Fmt.ms(s.ms), color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    GlowBar(s.ms.toFloat() / total, Modifier.fillMaxWidth().padding(vertical = 3.dp))
                    Text("זיכרון ${Fmt.ltr("${s.rssStart}→${s.rssEnd} MB")} · פנוי ${Fmt.ltr("${s.availStart}→${s.availEnd} MB")} · חום ${s.thermal}" +
                        (s.note?.let { " · $it" } ?: ""), color = C.Faint, fontSize = 11.sp)
                }
            }
            if (r.stages.isEmpty()) Text("אין שלבים רשומים.", color = C.Sub, fontSize = 12.sp)
        }
        Section(title = "שורות לוג של הריצה (${lines.size})") {
            if (lines.isEmpty()) Text("אין.", color = C.Sub, fontSize = 12.sp)
            else MonoBlock(lines.takeLast(400).joinToString("\n") { ReportText.line(it) })
        }
    }
}

@Composable
private fun CrashesPane(crashes: List<CrashRec>) {
    val ctx = LocalContext.current
    val list = crashes.sortedByDescending { it.time }
    Column(Modifier.fillMaxSize().verticalScrollable().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Section {
            Text(if (list.isEmpty()) "לא נרשמו קריסות." else "קריסות של האפליקציה, ויציאות שאנדרואיד דיווח עליהן (למשל סגירה בגלל זיכרון).",
                color = C.Sub, fontSize = 12.sp)
        }
        for (c in list.take(50)) Section {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(c.reason, strong = true)
                Text(Fmt.date(c.time), color = C.Sub, fontSize = 12.sp, modifier = Modifier.weight(1f))
                CircleIcon(Icons.Rounded.ContentCopy, "העתקת הקריסה", size = 36.dp) {
                    copied(ReportText.copy(ctx, "קריסה", ReportText.crash(c)))
                }
            }
            if (c.rssMb > 0 || c.pssMb > 0) Text("זיכרון בזמן היציאה: RSS ${c.rssMb} MB · PSS ${c.pssMb} MB", color = C.Faint, fontSize = 11.sp)
            if (c.detail.isNotBlank()) { Spacer(Modifier.height(6.dp)); MonoBlock(c.detail.take(6000)) }
        }
        Spacer(Modifier.height(16.dp))
    }
}

private val levelFilters = listOf<Level?>(null, Level.ERROR, Level.WARN, Level.INFO, Level.DEBUG)

@Composable
private fun LogPane() {
    var level by rememberSaveable { mutableStateOf<Level?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var allSessions by rememberSaveable { mutableStateOf(false) }
    val tick = L.tick.intValue
    val events by produceState(emptyList<Event>(), tick, allSessions) {
        delay(300) // many lines arrive together during a run; read once they settle
        value = if (allSessions) withContext(Dispatchers.IO) { L.readAll() } else L.recent()
    }
    val shown = remember(events, level, query) {
        events.asReversed().asSequence()
            .filter { level == null || it.level.ordinal <= level!!.ordinal }
            .filter { query.isBlank() || it.msg.contains(query, true) || it.area.contains(query, true) || it.run?.contains(query) == true }
            .take(1500).toList()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ChoiceChips(levelFilters, level, { it?.he ?: "הכל" }) { level = it }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true,
                placeholder = { Text("חיפוש", color = C.Faint) }, colors = fieldColors(), shape = RoundedCornerShape(16.dp))
            Spacer(Modifier.width(8.dp))
            ChoiceChips(listOf(false, true), allSessions, { if (it) "כל הקבצים" else "הפעלה זו" }) { allSessions = it }
        }
        Spacer(Modifier.height(8.dp))
        Text("${shown.size} שורות" + if (!Prefs.debugMode) " · מצב בדיקה כבוי, שורות דיבאג לא נרשמות" else "", color = C.Faint, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(shown) { ev -> LogLine(ev) }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

private fun lineText(ev: Event) = ReportText.line(ev)

private fun copied(cut: Boolean) {
    Jobs.message = if (cut) "הועתק, אבל הדוח ארוך מדי והסוף נחתך. לדוח המלא: ייצוא zip." else "הדוח הועתק. אפשר להדביק אותו בצ'אט."
}

/** Reads the log files off the main thread, then copies on it. */
private fun copyLater(ctx: android.content.Context, label: String, build: () -> String) {
    kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
        runCatching { copied(ReportText.copy(ctx, label, withContext(Dispatchers.IO) { build() })) }
            .onFailure { L.e("ui", "copy failed", it); Jobs.message = "ההעתקה נכשלה. " + Txt.whyFailed(it) }
    }
}

private fun copyRun(ctx: android.content.Context, r: RunRec) =
    copyLater(ctx, "ריצה ${r.id}") { ReportText.run(r, L.readAll().filter { it.run == r.id }) }

/** All runs, crashes and device info as one text block. */
private fun copyAll(ctx: android.content.Context) =
    copyLater(ctx, "דוח Vidzy מלא") { ReportText.all(Device.text(ctx), Runs.all(), Crashes.all(), L.readAll()) }

@Composable
private fun LogLine(ev: Event) {
    val strong = ev.level == Level.ERROR
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(10.dp), strong = strong).padding(horizontal = 8.dp, vertical = 5.dp)) {
            Text(ev.level.code, color = if (strong) C.Text else C.Faint, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                fontWeight = if (ev.level.ordinal <= Level.WARN.ordinal) FontWeight.Bold else FontWeight.Normal)
            Spacer(Modifier.width(6.dp))
            Text(lineText(ev).substringAfter(' ').substringAfter(' '), color = if (strong) C.Text else C.Sub, fontSize = 11.sp,
                fontFamily = FontFamily.Monospace, lineHeight = 14.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            Text(Fmt.time(ev.time), color = C.Faint, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
internal fun SettingsPane() {
    val ctx = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val files = remember(L.tick.intValue / 50) { L.files() }
    Column(Modifier.fillMaxSize().verticalScrollable().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Section(title = "רישום") {
            ToggleRow("מצב בדיקה", "רושם גם שורות דיבאג (כל קריאה למודל, צורות הטנזורים). הקבצים גדלים מהר יותר.",
                Prefs.debugMode) { Prefs.saveDebug(it) }
            RowDivider()
            ToggleRow("לכלול פרומפטים בדוחות", "כבוי: נשמרים רק האורך וטביעת אצבע קצרה.", Prefs.includePrompts) { Prefs.saveIncludePrompts(it) }
        }
        Section(title = "מנוע") {
            ToggleRow("תצוגה מקדימה בזמן היצירה",
                "ב-Wan: תמונה גסה של הסרטון כל כמה צעדים, כדי לראות מוקדם אם הוא בכיוון הנכון. מחושבת בלי פענוח.",
                Prefs.wanPreview) { Prefs.saveWanPreview(it) }
            RowDivider()
            ToggleRow("GPU (ניסיוני)",
                "מריץ את מודל הווידאו של Wan על שבב הגרפיקה (OpenCL). עוד לא נבדק בטלפון. אם משהו נכשל, הריצה עוברת לבד ל-CPU. נכנס לתוקף אחרי סגירה ופתיחה של האפליקציה.",
                Prefs.gpuExperimental) { Prefs.saveGpuExperimental(it) }
            if (Gpu.lastNote.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(Gpu.lastNote, color = C.Sub, fontSize = 12.sp)
            }
            RowDivider()
            ToggleRow("ספריות NPU תואמות ל-Neodragon",
                "מריץ את Neodragon עם ספריות ה-NPU של ${Fmt.ltr("QAIRT 2.49")}, הגרסה שבה נבנו הקבצים שלו. עוד לא נבדק בטלפון. " +
                    "אחרי Neodragon, הרצה של FastWan דורשת לסגור ולפתוח את האפליקציה. נכנס לתוקף אחרי סגירה ופתיחה של האפליקציה.",
                Prefs.qnnMatchNeodragon) { Prefs.saveQnnMatchNeodragon(it) }
            if (com.vidzy.app.engine.QnnRuntime.note.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(com.vidzy.app.engine.QnnRuntime.note, color = C.Sub, fontSize = 12.sp)
            }
        }
        if (Prefs.debugMode) Section(title = "אבחון Wan (מצב בדיקה)") {
            ToggleRow("שמירת ה-latent של כל סרטון Wan",
                "שומר את התוצאה של המודל לפני הפענוח (כ-320KB לסרטון, 4 אחרונים) ומצרף אותה לדוח המלא. כך אפשר לפענח אותה בשרת ולדעת אם הבעיה במודל או במפענח.",
                Prefs.saveLatent) { Prefs.saveSaveLatent(it) }
            RowDivider()
            Spacer(Modifier.height(8.dp))
            Text("דרך ההרצה של המנוע: ${WanSelfTest.mode(Prefs.wanMode).label}", color = C.Text, fontSize = 14.sp)
            Text("בחירה כאן מריצה שוב את בדיקת התקינות לפני הסרטון הבא, החל מהדרך שנבחרה.", color = C.Sub, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            ChoiceChips(WanSelfTest.MODES, WanSelfTest.mode(Prefs.wanMode), { it.label }) { Jobs.setWanMode(it.id) }
        }
        Section(title = "מראה") {
            ToggleRow("לבן על שחור", "כבוי: שחור על לבן", Prefs.dark) { Prefs.saveDark(it) }
        }
        Section(title = "קבצים") {
            InfoRow("קובצי לוג", "${files.size} · ${Fmt.bytes(files.sumOf { it.length() })} (עד 50 MB)")
            InfoRow("ריצות שמורות", Fmt.bytes(Runs.file().length()))
            Spacer(Modifier.height(10.dp))
            SoftButton("ייצוא דוח מלא (zip)", Modifier.fillMaxWidth(), icon = Icons.Rounded.IosShare) {
                Export.shareLater(ctx, "application/zip", { Jobs.message = it }) { Export.reportZip(it) }
            }
            Spacer(Modifier.height(8.dp))
            SoftButton("מחיקת כל הדוחות", Modifier.fillMaxWidth(), icon = Icons.Rounded.DeleteSweep) { confirm = true }
        }
        Section(title = "התקן") { MonoBlock(Device.text(ctx)) }
        Spacer(Modifier.height(16.dp))
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("למחוק את כל הדוחות?") },
        text = { Text("הלוגים, הריצות, המדידות והקריסות יימחקו מהטלפון.") },
        confirmButton = { TextButton({ confirm = false; L.clear(); Runs.clear(); Crashes.clear(); L.i("ui", "reports cleared by user") }) { Text("מחיקה", color = C.Text) } },
        dismissButton = { TextButton({ confirm = false }) { Text("ביטול", color = C.Sub) } },
        containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub,
    )
}
