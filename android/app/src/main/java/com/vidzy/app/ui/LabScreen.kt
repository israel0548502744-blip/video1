package com.vidzy.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.StarRate
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.Jobs
import com.vidzy.app.Nav
import com.vidzy.app.Tab
import com.vidzy.app.engine.Backend
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Packs
import com.vidzy.app.lab.Comparison
import com.vidzy.app.lab.ImageUse
import com.vidzy.app.lab.Lab
import com.vidzy.app.lab.LabEntry
import com.vidzy.app.lab.LabForm
import com.vidzy.app.lab.LabIdeas
import com.vidzy.app.lab.LabKind
import com.vidzy.app.lab.LabModels
import com.vidzy.app.lab.LabNav
import com.vidzy.app.lab.LabStats
import com.vidzy.app.lab.LabStatus
import com.vidzy.app.lab.LabSummary
import com.vidzy.app.log.L
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Runs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The way into the lab, on the create and models screens. */
@Composable
fun LabEntryRow() {
    val running = Lab.running
    Section {
        NavRow(Icons.Rounded.Science, "מעבדת המודלים",
            if (running == null) "לנסות רעיון אחד על כמה מודלים ולדרג" else "השוואה רצה עכשיו: ${running.finished} מתוך ${running.items.size}") { LabNav.open() }
    }
}

/** The lab: its first page, one comparison, or the list of models. */
@Composable
fun LabScreen() {
    val ctx = LocalContext.current
    remember { Lab.load(ctx) }
    BackHandler { LabNav.back() }
    when (val p = LabNav.page) {
        is LabNav.Page.Result -> key(p.id) { LabResultPage(p.id) }
        is LabNav.Page.Models -> LabModelsPage()
        else -> LabHome()
    }
}

/** The run reports, read off the main thread and again after every run. */
@Composable
internal fun rememberRuns(): List<RunRec> = produceState(emptyList<RunRec>(), Runs.tick.intValue) {
    value = withContext(Dispatchers.IO) { Runs.all() }
}.value

/** A model's name; inside a blind comparison, only "result A". */
internal fun labName(key: String): String = LabModels.entry(key)?.name ?: key

internal fun copyText(ctx: Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    L.i("lab", "copied $label (${text.length} chars)")
    Jobs.message = "הסיכום הועתק. אפשר להדביק אותו בצ'אט"
}

@Composable
private fun LabHome() {
    val ctx = LocalContext.current
    val f = LabForm
    val runs = rememberRuns()
    val entries = remember { LabModels.entries() }
    val pack = Packs.tick.intValue
    val busy = Jobs.active != null
    val hasImage = f.image != null
    val why = remember(pack, busy, hasImage) { entries.associate { it.key to Lab.whyNot(ctx, it, hasImage) } }
    val chosen = entries.filter { why[it.key] == null && it.key !in f.off }

    Screen("מעבדת המודלים", onBack = { LabNav.close() }) {
        GradientText("רעיון אחד, כמה מודלים. מי הכי טוב?", 20.sp, Modifier.enter(0))
        Lab.running?.let { RunningCard(it) }

        Section(Modifier.enter(1), title = "הרעיון") { IdeaEditor(edit = chosen.isNotEmpty() && chosen.all { it.runner.kind == LabKind.EDIT }) }
        if (entries.any { it.runner.image != ImageUse.NO }) Section(Modifier.enter(2), title = "תמונה (לא חובה)") { ImagePicker() }

        Section(Modifier.enter(3), title = "אילו מודלים ישתתפו") {
            for (kind in LabKind.entries) {
                val mine = entries.filter { it.runner.kind == kind }
                if (mine.isEmpty()) continue
                Text(kind.he, color = C.Faint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                mine.forEach { e ->
                    ParticipantRow(e, why[e.key], e.key !in f.off, LabStats.of(e, runs, e.runner.setting(e.spec, f.fast)).typicalMs, hasImage) { on ->
                        f.off = if (on) f.off - e.key else f.off + e.key
                    }
                }
            }
        }

        Section(Modifier.enter(4), title = "איך להשוות") {
            Segmented(listOf(true, false), f.fast, { if (it) "מהיר" else "איכותי" }) { f.fast = it }
            Text(if (f.fast) "כל מודל רץ בהגדרה המהירה שלו. טוב לסיבוב ראשון." else "כל מודל רץ בהגדרה הכי טובה שלו. לוקח הרבה יותר זמן.", color = C.Sub, fontSize = 12.sp)
            RowDivider()
            ToggleRow("מבחן עיוור", "שמות המודלים מוסתרים עד שבוחרים מי הכי טוב", f.blind) { f.blind = it }
            RowDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("מספר התחלה: ${Fmt.ltr(f.seed.toString())}", color = C.Text, fontSize = 14.sp)
                    Text("אותו מספר לכל המודלים. מספר אחר נותן גרסה אחרת.", color = C.Faint, fontSize = 11.sp)
                }
                CircleIcon(Icons.Rounded.Casino, "מספר התחלה אקראי") { f.seed = (0L..999_999L).random() }
            }
        }

        val (known, unknown) = LabSummary.estimate(chosen.map { LabStats.of(it, runs, it.runner.setting(it.spec, f.fast)).typicalMs })
        if (Jobs.pending != null && chosen.any { it.spec.id == Packs.NEODRAGON }) Section {
            Text("יש יצירה של Neodragon שנקטעה ומחכה להמשך במסך היצירה. ההשוואה תמחק אותה, אז כדאי לסיים אותה קודם או לכבות כאן את Neodragon.",
                color = C.Text, fontSize = 13.sp)
        }
        PrimaryButton(if (chosen.size == 1) "להריץ מודל אחד" else "להריץ ${chosen.size} מודלים", Modifier.fillMaxWidth(), icon = Icons.Rounded.PlayArrow,
            enabled = chosen.isNotEmpty() && f.prompt.isNotBlank() && !busy && Lab.running == null) {
            Lab.start(ctx, chosen)?.let { LabNav.open(LabNav.Page.Result(it.id)) }
        }
        Text(when {
            busy || Lab.running != null -> "משהו כבר רץ עכשיו. אפשר להתחיל כשהוא יסתיים."
            chosen.isEmpty() -> "צריך לפחות מודל אחד מותקן ומסומן."
            f.prompt.isBlank() -> "צריך לכתוב רעיון, או לגעת באחת הדוגמאות."
            known == 0L -> "עוד אין זמנים מהטלפון הזה. אחרי הריצה הראשונה תופיע כאן הערכה."
            unknown == 0 -> "בערך ${Fmt.ms(known)} בסך הכול, לפי הריצות הקודמות בטלפון הזה."
            else -> "בערך ${Fmt.ms(known)}, ועוד " + (if (unknown == 1) "מודל אחד שעוד לא נמדד" else "$unknown מודלים שעוד לא נמדדו") + "."
        }, color = C.Sub, fontSize = 12.sp)
        Text("המודלים רצים אחד אחרי השני, אף פעם לא יחד. אפשר לצאת מהאפליקציה, ותגיע התראה בסוף.", color = C.Faint, fontSize = 11.sp)

        Section {
            NavRow(Icons.Rounded.StarRate, "כל המודלים והציונים", "מה כל אחד עושה, מה מצבו, להסתיר או למחוק") { LabNav.open(LabNav.Page.Models) }
        }
        if (Lab.comparisons.isNotEmpty()) Section(title = "השוואות קודמות") {
            var all by rememberSaveable { mutableStateOf(false) }
            val shown = if (all) Lab.comparisons else Lab.comparisons.take(5)
            shown.forEachIndexed { i, c -> if (i > 0) RowDivider(); PastRow(c) }
            if (!all && Lab.comparisons.size > 5) SoftButton("להראות את כל ${Lab.comparisons.size} ההשוואות", Modifier.fillMaxWidth()) { all = true }
        }
    }
}

/** The text field with ideas to tap, a surprise, and style words that are added in plain sight. */
@Composable
private fun IdeaEditor(edit: Boolean) {
    val f = LabForm
    val groups = if (edit) LabIdeas.edits else LabIdeas.scenes
    var group by rememberSaveable(edit) { mutableIntStateOf(0) }
    OutlinedTextField(f.prompt, { f.prompt = it }, Modifier.fillMaxWidth().heightIn(min = 90.dp),
        placeholder = { Text("לבחור דוגמה למטה, או לכתוב באנגלית", color = C.Faint) },
        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrLtr),
        colors = fieldColors(), shape = RoundedCornerShape(16.dp))
    if (Txt.hasHebrew(f.prompt)) Text("יש בטקסט עברית, והמודלים מבינים רק אנגלית.", color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("נגיעה בדוגמה ממלאת את התיאור", color = C.Sub, fontSize = 12.sp, modifier = Modifier.weight(1f))
        CircleIcon(Icons.Rounded.Casino, "להפתיע אותי", size = 36.dp) { f.prompt = LabIdeas.surprise(groups, f.prompt).prompt }
        if (f.prompt.isNotEmpty()) CircleIcon(Icons.Rounded.Close, "ניקוי התיאור", size = 36.dp) { f.prompt = "" }
    }
    val g = groups[group.coerceIn(groups.indices)]
    if (groups.size > 1) ChoiceChips(groups, g, { it.he }) { group = groups.indexOf(it) }
    PillRow(g.ideas, { it.he }, { it.prompt == f.prompt }) { f.prompt = it.prompt }
    Text(g.why, color = C.Faint, fontSize = 11.sp)
    if (!edit) {
        RowDivider()
        Text("להוסיף סגנון", color = C.Sub, fontSize = 12.sp)
        PillRow(LabIdeas.styles, { it.he }, { LabIdeas.hasStyle(f.prompt, it) }) { f.prompt = LabIdeas.toggleStyle(f.prompt, it) }
    }
}

/** Pills that scroll sideways; any number of them can be on. */
@Composable
internal fun <T> PillRow(items: List<T>, label: (T) -> String, on: (T) -> Boolean, onTap: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in items) {
            val sel = on(i)
            Text(label(i), color = if (sel) C.OnPrimary else C.Text, fontSize = 13.sp, maxLines = 1,
                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.clip(CircleShape).background(if (sel) C.Text else C.veil(0x14)).border(1.dp, C.Stroke, CircleShape)
                    .toggleable(sel, role = Role.Checkbox) { onTap(i) }.padding(horizontal = 14.dp, vertical = 11.dp))
        }
    }
}

@Composable
private fun ImagePicker() {
    val ctx = LocalContext.current
    val f = LabForm
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) Lab.readImage(ctx, uri)?.let { f.image = it } ?: run { Jobs.message = "לא הצלחתי לקרוא את התמונה. אפשר לנסות תמונה אחרת" }
    }
    val img = f.image
    if (img == null) {
        SoftButton("בחירת תמונה", Modifier.fillMaxWidth(), icon = Icons.Rounded.Image) {
            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        Text("מודלים שמחיים תמונה צריכים אותה. מודלים שעובדים רק מטקסט פשוט מתעלמים ממנה.", color = C.Faint, fontSize = 11.sp)
    } else Row(verticalAlignment = Alignment.CenterVertically) {
        Image(img.asImageBitmap(), null, Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
        Spacer(Modifier.width(12.dp))
        Text("כל מודל שיודע להתחיל מתמונה יקבל את זו", color = C.Sub, fontSize = 13.sp, modifier = Modifier.weight(1f))
        CircleIcon(Icons.Rounded.Close, "הסרת התמונה") { f.image = null }
    }
}

@Composable
private fun ParticipantRow(e: LabEntry, why: String?, on: Boolean, typicalMs: Long?, hasImage: Boolean, onChange: (Boolean) -> Unit) {
    val missing = why == "לא מותקן"
    val base = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
    Row(when {
        missing -> base.pressable { Nav.go(Tab.MODELS) }
        why == null -> base.toggleable(on, role = Role.Checkbox, onValueChange = onChange)
        else -> base
    }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(when { missing -> Icons.Rounded.Download; why == null && on -> Icons.Rounded.CheckCircle; else -> Icons.Rounded.RadioButtonUnchecked },
            null, tint = if (why == null && on) C.Text else C.Faint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).alpha(if (why == null) 1f else 0.65f)) {
            Text(Fmt.ltr(e.name).takeIf { e.runner.label == null } ?: e.name, color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(when {
                missing -> "לא מותקן · ${Fmt.bytes(e.spec.totalBytes)} · נגיעה פותחת את מסך המודלים"
                why != null -> why
                else -> (if (typicalMs != null) "בערך ${Fmt.ms(typicalMs)}" else "עוד לא נמדד") +
                    (if (e.spec.backend == Backend.NPU) " · שבב מהיר" else " · מעבד ראשי") +
                    if (hasImage && e.runner.image == ImageUse.NO) " · בלי התמונה" else ""
            }, color = C.Sub, fontSize = 12.sp)
        }
        Lab.notes.ratings[e.key]?.verdict?.let { Chip(it.he) }
    }
}

/** What runs now, on the first page and on the comparison's own page. */
@Composable
internal fun RunningCard(c: Comparison, link: Boolean = true) {
    val job = Jobs.active
    val now = c.items.firstOrNull { it.status == LabStatus.RUNNING }
    val part = (job?.fraction ?: 0f).coerceIn(0f, 1f)
    Section(title = "מודל ${(c.finished + 1).coerceAtMost(c.items.size)} מתוך ${c.items.size}") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProgressRing(part, Modifier.size(72.dp), stroke = 6.dp) {
                Text("${(part * 100).toInt()}%", color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                if (now != null) Text(if (c.blind && c.winner == null) "מודל סודי" else labName(now.key), color = C.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(Lab.pause ?: job?.let { it.detail.ifBlank { it.step } } ?: "מתכוננים", color = C.Sub, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (job != null) ElapsedText(job.startedAt)
            }
        }
        GlowBar((c.finished + part) / c.items.size.coerceAtLeast(1), Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SoftButton("לדלג", Modifier.weight(1f), icon = Icons.Rounded.SkipNext) { Lab.skip() }
            SoftButton("לעצור הכול", Modifier.weight(1f), icon = Icons.Rounded.Close) { Lab.stop() }
        }
        if (link) SoftButton("לראות מה כבר מוכן", Modifier.fillMaxWidth()) { LabNav.open(LabNav.Page.Result(c.id)) }
    }
}

@Composable
private fun PastRow(c: Comparison) {
    val ok = c.items.count { it.status == LabStatus.OK }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).pressable { LabNav.open(LabNav.Page.Result(c.id)) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val first = c.items.firstNotNullOfOrNull { Lab.resultFile(LocalContext.current, it) }
        if (first != null) { Thumb(first); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(Txt.short(c.prompt, 50), color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(Fmt.date(c.created) + " · $ok מתוך ${c.items.size} הצליחו", color = C.Sub, fontSize = 12.sp)
            c.winner?.let { Text("הכי טוב: ${labName(it)}", color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}
