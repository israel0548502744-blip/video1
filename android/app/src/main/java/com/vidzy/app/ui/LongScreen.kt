package com.vidzy.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.JobKind
import com.vidzy.app.Jobs
import com.vidzy.app.Nav
import com.vidzy.app.Tab
import com.vidzy.app.engine.Packs
import com.vidzy.app.log.L
import com.vidzy.app.longvideo.Eta
import com.vidzy.app.longvideo.LongVideo
import com.vidzy.app.longvideo.Plan
import com.vidzy.app.longvideo.Step
import com.vidzy.app.longvideo.Story
import com.vidzy.app.longvideo.StoryAi
import java.io.File

/**
 * Long videos, on a page of their own. Made for someone who knows nothing about models: one thing to
 * do on each page, and everything technical stays out of sight.
 *   the idea -> the AI writes the story -> check it -> the phone makes it -> watch, and fix a part
 */
@Composable
fun LongScreen() {
    val ctx = LocalContext.current
    remember { LongVideo.store(ctx) }
    val s = LongVideo.byId(LongVideo.open)
    if (s == null) { LongStart(); return }
    BackHandler { LongVideo.open = null }
    when (s.step) {
        Step.ASK -> LongAsk(s)
        Step.REVIEW -> LongReview(s)
        Step.MAKING -> LongMaking(s)
        Step.STOPPED, Step.DONE -> LongResult(s)
    }
}

private val back: () -> Unit = { LongVideo.open = null }

/** "שלב 2 מתוך 3", with a bar for each step. */
@Composable
private fun StepBar(n: Int, title: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in 1..3) Box(Modifier.weight(1f).height(5.dp).clip(CircleShape).background(if (i <= n) C.Text else C.veil(0x22)))
        }
        Text("שלב $n מתוך 3", color = C.Sub, fontSize = 12.sp)
        Text(title, color = C.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold, lineHeight = 27.sp)
    }
}

// ---- 1. the idea --------------------------------------------------------------------------------

private val IDEAS = listOf("שועל קטן מוצא בלון אדום ביער מושלג", "רובוט חמוד אופה עוגה במטבח", "ספינה יוצאת מהנמל בזריחה", "חתול כתום מטייל על גגות העיר בלילה")

@Composable
private fun LongStart() {
    val ctx = LocalContext.current
    var idea by rememberSaveable { mutableStateOf("") }
    var seconds by rememberSaveable { mutableStateOf(10) }
    var big by rememberSaveable { mutableStateOf(false) }
    var smooth by rememberSaveable { mutableStateOf(false) }
    var more by rememberSaveable { mutableStateOf(false) }
    var drop by remember { mutableStateOf<Story?>(null) }
    val packs = Packs.tick.intValue
    val why = remember(packs, Jobs.active == null) { LongVideo.whyNot(ctx) }
    val past = remember(Jobs.active == null) { LongVideo.pastMs() }

    Screen("סרטון ארוך") {
        // A video being made is the first thing to see on coming back.
        LongVideo.running?.let { r ->
            Section { NavRow(Icons.Rounded.Movie, "יוצר עכשיו סרטון", Txt.short(r.idea, 60)) { LongVideo.open = r.id } }
        }
        StepBar(1, "על מה הסרטון?")
        Section {
            OutlinedTextField(idea, { idea = it.take(600) }, Modifier.fillMaxWidth().heightIn(min = 110.dp),
                placeholder = { Text("לכתוב כאן את הרעיון, בעברית", color = C.Faint) },
                textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
                colors = fieldColors(), shape = RoundedCornerShape(16.dp))
            Text("אין רעיון? אפשר לבחור אחד:", color = C.Sub, fontSize = 12.sp)
            ChoiceChips(IDEAS, idea, { it }) { idea = it }
        }
        Section(title = "כמה ארוך?") {
            Segmented(listOf(10, 20), seconds, { "$it שניות" }) { seconds = it }
            Text("ייקח ${Eta.he(Eta.partMs(null, past) * Plan.parts(seconds, smooth))} להכין (הערכה). הטלפון עובד לבד, ואפשר לצאת מהאפליקציה בזמן הזה.",
                color = C.Sub, fontSize = 13.sp)
        }
        Text(if (more) "פחות אפשרויות" else "עוד אפשרויות", color = C.Sub, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.pressable { more = !more }.padding(vertical = 6.dp))
        if (more) Section {
            ToggleRow("תמונה גדולה וחדה יותר", "פי 2 לרוחב ולגובה. עוד לא נוסה בסרטון ארוך.", big) { big = it }
            RowDivider()
            ToggleRow("חיבור חלק (ניסיוני)", "כל חלק ממשיך גם את התנועה של החלק הקודם, ולא רק את התמונה האחרונה. לוקח יותר זמן.", smooth) { smooth = it }
        }
        if (why != null) Section {
            if (why == LongVideo.NO_MODEL) NavRow(Icons.Rounded.Download, "לפני הסרטון הראשון", why) { Nav.go(Tab.MODELS) }
            else Text(why, color = C.Text, fontSize = 14.sp)
        }
        PrimaryButton("הלאה", Modifier.fillMaxWidth(), enabled = idea.isNotBlank()) { LongVideo.create(ctx, idea, seconds, big, smooth); idea = "" }
        if (idea.isBlank()) Text("קודם כותבים רעיון או בוחרים אחד מלמעלה.", color = C.Sub, fontSize = 12.sp)

        val old = LongVideo.stories.filter { it.step != Step.MAKING }
        if (old.isNotEmpty()) Section(title = "הסרטונים הארוכים שלי") {
            old.forEachIndexed { i, s ->
                if (i > 0) RowDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).pressable { LongVideo.open = s.id }, verticalAlignment = Alignment.CenterVertically) {
                        Still(if (s.ready > 0) LongVideo.store(ctx).last(s.id, 0) else null, 72.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(Txt.short(s.idea, 60), color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                            Text(where(s), color = C.Sub, fontSize = 12.sp)
                        }
                    }
                    CircleIcon(Icons.Rounded.Delete, "מחיקה", size = 36.dp) { drop = s }
                }
            }
        }
    }
    drop?.let { s ->
        AlertDialog(onDismissRequest = { drop = null }, title = { Text("למחוק את הסרטון הזה?") },
            text = { Text("החלקים והטקסטים שלו יימחקו מכאן. סרטון גמור שכבר נמצא בגלריה נשאר שם.") },
            confirmButton = { DialogButton("מחיקה") { drop = null; LongVideo.delete(ctx, s.id) } },
            dismissButton = { DialogButton("ביטול", quiet = true) { drop = null } },
            containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub)
    }
}

private fun where(s: Story) = when (s.step) {
    Step.ASK -> "מחכה לסיפור מה-AI"
    Step.REVIEW -> "הסיפור מוכן, עוד לא נוצר"
    Step.MAKING -> "נוצר עכשיו"
    Step.STOPPED -> if (s.complete) "החלקים מוכנים" else "מוכנים ${s.ready} מתוך ${s.parts.size} חלקים"
    Step.DONE -> "מוכן, ${secs(s.readySeconds)} שניות"
}

private fun secs(v: Double) = Math.round(v).toString()

@Composable
private fun DialogButton(text: String, quiet: Boolean = false, onClick: () -> Unit) =
    androidx.compose.material3.TextButton(onClick) { Text(text, color = if (quiet) C.Sub else C.Text) }

// ---- 2. the AI writes the story -----------------------------------------------------------------

@Composable
private fun LongAsk(s: Story) {
    val ctx = LocalContext.current
    val message = remember(s.id) { StoryAi.message(s.idea, s.parts.size, s.seconds) }
    var sent by rememberSaveable(s.id) { mutableStateOf(false) }
    var look by rememberSaveable(s.id) { mutableStateOf(false) }
    var problem by remember(s.id) { mutableStateOf<String?>(null) }

    Screen("סרטון ארוך", back) {
        StepBar(2, "AI כותב את הסיפור")
        Text("הסרטון נבנה מ-${s.parts.size} חלקים קצרים, וצריך טקסט לכל אחד. כל AI יכול לכתוב אותם: Claude, ChatGPT או Gemini.",
            color = C.Sub, fontSize = 14.sp, lineHeight = 20.sp)
        Section {
            Numbered(1, "מעתיקים את ההודעה שהכנתי", done = sent)
            val copy = { put(ctx, message); sent = true; problem = null }
            if (!sent) PrimaryButton("העתקת ההודעה", Modifier.fillMaxWidth(), icon = Icons.Rounded.ContentCopy) { copy() }
            else SoftButton("ההודעה הועתקה. להעתיק שוב", Modifier.fillMaxWidth(), icon = Icons.Rounded.Check) { copy() }
            SoftButton("שליחה ישר לאפליקציה", Modifier.fillMaxWidth(), icon = Icons.Rounded.Send) { send(ctx, message); sent = true }
            Text(if (look) "להסתיר את ההודעה" else "לראות מה כתוב בה", color = C.Sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.pressable { look = !look })
            if (look) Text(message, color = C.Sub, fontSize = 12.sp, lineHeight = 17.sp,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Sink).padding(12.dp))
        }
        Section {
            Numbered(2, "מדביקים אותה בשיחה עם ה-AI, ומעתיקים את כל התשובה")
        }
        Section {
            Numbered(3, "חוזרים לכאן ומדביקים")
            val paste = {
                val a = StoryAi.read(clip(ctx), s.parts.size)
                problem = a.problem
                L.i("long", "${s.id}: pasted answer, ${a.parts.count { it.second.isNotBlank() }}/${s.parts.size} parts, ok=${a.problem == null}")
                if (a.problem == null) LongVideo.put(ctx, s.copy(scene = a.scene, step = Step.REVIEW,
                    parts = s.parts.mapIndexed { i, p -> p.copy(he = a.parts[i].first, en = a.parts[i].second) }))
            }
            if (sent) PrimaryButton("הדבקת התשובה", Modifier.fillMaxWidth(), icon = Icons.Rounded.ContentPaste) { paste() }
            else SoftButton("הדבקת התשובה", Modifier.fillMaxWidth(), icon = Icons.Rounded.ContentPaste) { paste() }
            problem?.let { Notice(it) }
        }
        Text("בלי AI, לכתוב לבד באנגלית", color = C.Sub, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.pressable { LongVideo.put(ctx, s.copy(step = Step.REVIEW)) }.padding(vertical = 6.dp))
    }
}

/** What needs attention, inverted (the app has no colours). */
@Composable
private fun Notice(text: String) = Text(text, color = C.OnPrimary, fontSize = 14.sp, lineHeight = 19.sp,
    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Text).padding(12.dp))

@Composable
private fun Numbered(n: Int, text: String, done: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(if (done) C.veil(0x22) else C.Text), contentAlignment = Alignment.Center) {
            if (done) Icon(Icons.Rounded.Check, null, tint = C.Text, modifier = Modifier.size(17.dp))
            else Text("$n", color = C.OnPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Text(text, color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp, modifier = Modifier.weight(1f))
    }
}

private fun put(ctx: Context, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Vidzy", text))
}

private fun clip(ctx: Context): String = runCatching {
    ctx.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
}.getOrNull() ?: ""

private fun send(ctx: Context, text: String) {
    runCatching {
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "לאיזה AI לשלוח?")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { L.e("ui", "send failed", it); Jobs.message = "לא הצלחתי לפתוח אפליקציה אחרת. אפשר להעתיק את ההודעה במקום." }
}

// ---- 3. check the story -------------------------------------------------------------------------

@Composable
private fun LongReview(s: Story) {
    val ctx = LocalContext.current
    val alone = rememberSaveable(s.id) { s.parts.all { it.en.isBlank() } }
    var english by rememberSaveable(s.id) { mutableStateOf(alone) }
    var edit by rememberSaveable(s.id) { mutableStateOf(-1) }
    val packs = Packs.tick.intValue
    val why = remember(packs, Jobs.active == null) { LongVideo.whyNot(ctx) }
    val past = remember(Jobs.active == null) { LongVideo.pastMs() }

    Screen("סרטון ארוך", back) {
        StepBar(3, if (alone) "לכתוב את הסיפור" else "זה הסיפור. מתאים?")
        if (english) Section(title = "מה קבוע בכל הסרטון") {
            Text("מי רואים ואיפה, באנגלית. זה מצורף לכל החלקים.", color = C.Sub, fontSize = 12.sp)
            English(s.scene, "a small red fox with a blue scarf, snowy forest, soft morning light") { LongVideo.put(ctx, s.copy(scene = it)) }
        }
        Section {
            s.parts.forEachIndexed { i, p ->
                if (i > 0) RowDivider()
                Row(verticalAlignment = Alignment.Top) {
                    PartNumber(i)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (p.he.isNotBlank()) Text(p.he, color = C.Text, fontSize = 15.sp, lineHeight = 21.sp)
                        if (english || edit == i || p.he.isBlank()) {
                            if (english || edit == i || p.en.isBlank()) English(p.en, if (i == 0) "the fox walks slowly toward the camera" else "the fox stops and looks up") { v ->
                                LongVideo.put(ctx, s.with(i, p.copy(en = v)))
                            } else Text(p.en, color = C.Sub, fontSize = 13.sp)
                        }
                    }
                    if (!english) CircleIcon(if (edit == i) Icons.Rounded.Check else Icons.Rounded.Edit, if (edit == i) "סיום" else "שינוי הטקסט", size = 34.dp) { edit = if (edit == i) -1 else i }
                }
            }
        }
        if (!alone) Text(if (english) "להסתיר את הטקסטים באנגלית" else "לראות את הטקסטים באנגלית", color = C.Sub, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.pressable { english = !english; edit = -1 })
        val missing = s.missing()
        if (why != null) Section {
            if (why == LongVideo.NO_MODEL) NavRow(Icons.Rounded.Download, "לפני הסרטון הראשון", why) { Nav.go(Tab.MODELS) }
            else Text(why, color = C.Text, fontSize = 14.sp)
        }
        PrimaryButton("ליצור את הסרטון", Modifier.fillMaxWidth(), icon = Icons.Rounded.AutoAwesome,
            enabled = missing == null && why == null && Jobs.active == null) { LongVideo.start(ctx, s.id) }
        Text(missing ?: Jobs.active?.let { "רצה עכשיו משימה אחרת: ${it.kind.he}. אפשר להתחיל כשהיא תסתיים." }
            ?: "ייקח ${Eta.he(Eta.partMs(s, past) * s.parts.size)} (הערכה). כדאי שהטלפון יהיה טעון, אבל לא מחובר למטען.", color = C.Sub, fontSize = 13.sp)
        SoftButton("לבקש סיפור אחר", Modifier.fillMaxWidth(), icon = Icons.Rounded.Refresh) { LongVideo.put(ctx, s.copy(step = Step.ASK)) }
    }
}

@Composable
private fun PartNumber(i: Int) = Box(Modifier.size(28.dp).clip(CircleShape).background(C.veil(0x22)), contentAlignment = Alignment.Center) {
    Text("${i + 1}", color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
}

/** A field for the English text the model reads. What is typed shows at once and is saved on the way. */
@Composable
private fun English(value: String, hint: String, onChange: (String) -> Unit) {
    var text by remember { mutableStateOf(value) }
    OutlinedTextField(text, { text = it.take(400); onChange(text) }, Modifier.fillMaxWidth(),
        placeholder = { Text(Fmt.ltr(hint), color = C.Faint, fontSize = 13.sp) },
        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrLtr, fontSize = 14.sp),
        colors = fieldColors(), shape = RoundedCornerShape(14.dp))
    if (Txt.hasHebrew(text)) Text("כאן צריך אנגלית. הטלפון לא מבין עברית בחלק הזה.", color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
}

// ---- making -------------------------------------------------------------------------------------

@Composable
private fun LongMaking(s: Story) {
    val ctx = LocalContext.current
    val job = Jobs.active?.takeIf { it.kind == JobKind.LONG }
    val past = remember(s.ready) { LongVideo.pastMs() }
    val now = rememberNow()
    val i = s.next ?: (s.parts.size - 1)

    Screen("יוצר את הסרטון", back) {
        Section {
            Still(s.previous(i)?.let { LongVideo.store(ctx).last(s.id, it) }, null)
            if (s.next == null) Text("מחבר את החלקים לסרטון אחד", color = C.Text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            else {
                Text("חלק ${i + 1} מתוך ${s.parts.size}", color = C.Text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                s.parts[i].he.takeIf { it.isNotBlank() }?.let { Text(it, color = C.Text, fontSize = 15.sp, lineHeight = 21.sp) }
            }
            val done = (job?.fraction ?: 0f)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlowBar(done, Modifier.weight(1f))
                Text("${(done * 100).toInt()}%", color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(job?.detail?.ifBlank { null } ?: "מתחיל", color = C.Sub, fontSize = 13.sp)
            val each = Eta.partMs(s, past)
            val spent = if (LongVideo.partSince > 0) now - LongVideo.partSince else 0L
            val left = s.parts.count { !it.made } * each - minOf(spent, (each * 0.95).toLong())
            if (s.next != null) Text("נשאר ${Eta.he(left)} (הערכה)", color = C.Sub, fontSize = 13.sp)
        }
        Strip(s, current = i)
        Text("אפשר לצאת מהאפליקציה או לכבות את המסך. כל חלק נשמר ברגע שהוא מוכן, ותגיע הודעה בסוף.", color = C.Sub, fontSize = 13.sp, lineHeight = 19.sp)
        SoftButton("לעצור ולשמור את מה שמוכן", Modifier.fillMaxWidth(), icon = Icons.Rounded.Close, enabled = job != null) { Jobs.cancel("עצרת את היצירה") }
    }
}

/** The newest finished part before [i], whose last picture is on screen while [i] is made. */
private fun Story.previous(i: Int) = (i - 1 downTo 0).firstOrNull { parts[it].made }

/** All the parts as small pictures: made, being made, waiting. */
@Composable
private fun Strip(s: Story, current: Int) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        s.parts.forEachIndexed { i, p ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.border(if (i == current) 2.dp else 1.dp, if (i == current) C.Text else C.Stroke, RoundedCornerShape(12.dp))) {
                    Still(if (p.made) LongVideo.store(ctx).last(s.id, i) else null, 84.dp)
                }
                Text(if (p.made) "מוכן" else if (i == current) "עכשיו" else "${i + 1}", color = if (i == current) C.Text else C.Sub, fontSize = 11.sp)
            }
        }
    }
}

/** A part's last picture. [width] null = the whole width. Empty frame while there is none. */
@Composable
private fun Still(f: File?, width: androidx.compose.ui.unit.Dp?) {
    val load = { f?.takeIf { it.exists() }?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() } }
    val stamp = f?.lastModified()
    val now = LocalInspectionMode.current
    val bmp by produceState<Bitmap?>(if (now) load() else null, f?.path, stamp) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { load() }
    }
    val shape = RoundedCornerShape(if (width == null) 18.dp else 12.dp)
    Box((if (width == null) Modifier.fillMaxWidth() else Modifier.width(width)).aspectRatio(512f / 320f).clip(shape).background(C.veil(0x14)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), "התמונה האחרונה", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.Movie, null, tint = C.Faint, modifier = Modifier.size(if (width == null) 40.dp else 22.dp))
    }
}

// ---- the result ---------------------------------------------------------------------------------

@Composable
private fun LongResult(s: Story) {
    val ctx = LocalContext.current
    var redo by remember(s.id) { mutableStateOf(-1) }
    val file = LongVideo.store(ctx).joined(s.id)
    val inGallery = File(com.vidzy.app.engine.VideoLibrary.dir(ctx), "${s.id}.mp4")
    val idle = Jobs.active == null
    val done = s.step == Step.DONE

    Screen(if (done) "הסרטון מוכן" else "הסרטון נעצר באמצע", back) {
        if (!done) s.note?.let { Notice(it) }
        if (s.ready > 0 && file.exists()) Section {
            // A new version of the same file needs a new player.
            key(LongVideo.version) {
                VideoPlayer(file, Modifier.fillMaxWidth().aspectRatio(512f / 320f).clip(RoundedCornerShape(18.dp)).border(1.dp, C.Stroke, RoundedCornerShape(18.dp))) { openVideo(ctx, file) }
            }
            Text("${secs(s.readySeconds)} שניות" + if (s.complete) " · נגיעה פותחת במסך מלא" else " מוכנות מתוך ${s.seconds}", color = C.Sub, fontSize = 13.sp)
            if (done) {
                var saved by remember(s.id, LongVideo.version) { mutableStateOf(false) }
                val f = if (inGallery.exists()) inGallery else file
                PrimaryButton(if (saved) "נשמר בגלריה של הטלפון" else "שמירה בגלריה של הטלפון", Modifier.fillMaxWidth(),
                    icon = if (saved) Icons.Rounded.CheckCircle else Icons.Rounded.Download, enabled = !saved) { saved = saveToGallery(ctx, f) }
                SoftButton("שיתוף", Modifier.fillMaxWidth(), icon = Icons.Rounded.Share) { shareVideo(ctx, f) }
            }
        }
        if (!s.complete) {
            val n = s.next!! + 1
            val go = if (n == 1) "להתחיל שוב" else "להמשיך מחלק $n"
            val act = { LongVideo.start(ctx, s.id) }
            if (done) SoftButton(go, Modifier.fillMaxWidth(), icon = Icons.Rounded.PlayArrow, enabled = idle, onClick = act)
            else PrimaryButton(go, Modifier.fillMaxWidth(), icon = Icons.Rounded.PlayArrow, enabled = idle, onClick = act)
            if (!done && s.ready > 0) SoftButton("לסיים כאן, זה מספיק לי", Modifier.fillMaxWidth(), icon = Icons.Rounded.Check, enabled = idle) { LongVideo.finishHere(ctx, s.id) }
        } else if (!done) PrimaryButton("לחבר שוב את החלקים", Modifier.fillMaxWidth(), icon = Icons.Rounded.PlayArrow, enabled = idle) { LongVideo.start(ctx, s.id) }

        Section(title = "החלקים") {
            if (s.ready > 0) Text("חלק לא יצא טוב? אפשר ליצור רק אותו מחדש.", color = C.Sub, fontSize = 13.sp)
            s.parts.forEachIndexed { i, p ->
                if (i > 0) RowDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Still(if (p.made) LongVideo.store(ctx).last(s.id, i) else null, 72.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("חלק ${i + 1}" + if (p.made) "" else " · עוד לא נוצר", color = C.Sub, fontSize = 12.sp)
                        Text(p.he.ifBlank { Txt.short(p.en, 60) }, color = C.Text, fontSize = 14.sp, lineHeight = 19.sp)
                    }
                    if (p.made && idle) CircleIcon(Icons.Rounded.Refresh, "ליצור שוב את חלק ${i + 1}", size = 38.dp) { redo = i }
                }
            }
        }
    }
    if (redo in s.parts.indices) RedoDialog(s, redo, { redo = -1 }) { en, onward -> val i = redo; redo = -1; LongVideo.redo(ctx, s.id, i, en, onward) }
}

@Composable
private fun RedoDialog(s: Story, i: Int, onClose: () -> Unit, onRedo: (String, Boolean) -> Unit) {
    val p = s.parts[i]
    var en by remember { mutableStateOf(p.en) }
    var change by remember { mutableStateOf(false) }
    // Later parts that already exist continue from this part's old ending.
    val after = s.parts.drop(i + 1).count { it.made }
    AlertDialog(onDismissRequest = onClose,
        title = { Text("ליצור שוב את חלק ${i + 1}?") },
        text = { RedoText(p.he, after, change, { change = true }, en) { en = it } },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val ok = en.isNotBlank() && !Txt.hasHebrew(en)
                PrimaryButton(if (after > 0) "מכאן ועד הסוף" else "ליצור שוב", Modifier.fillMaxWidth(), enabled = ok) { onRedo(en, true) }
                if (after > 0) SoftButton("רק את החלק הזה", Modifier.fillMaxWidth(), enabled = ok) { onRedo(en, false) }
                Text("ביטול", color = C.Sub, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().pressable(onClick = onClose).padding(10.dp))
            }
        },
        containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub)
}

@Composable
internal fun RedoText(he: String, after: Int, change: Boolean, onChange: () -> Unit, en: String, onText: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (he.isNotBlank() && !change) Text(he, color = C.Text, fontSize = 15.sp)
        if (after > 0) Text("החלקים שאחריו ממשיכים מהסוף הישן שלו. אם יוצרים רק אותו, יכולה להיות קפיצה במעבר לחלק הבא.", color = C.Sub, fontSize = 13.sp, lineHeight = 18.sp)
        if (change) English(en, "") { onText(it) }
        else Text("לשנות גם את הטקסט", color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.pressable(onClick = onChange))
    }
}
