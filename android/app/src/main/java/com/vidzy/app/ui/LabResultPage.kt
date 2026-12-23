package com.vidzy.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.Jobs
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.lab.Comparison
import com.vidzy.app.lab.Lab
import com.vidzy.app.lab.LabForm
import com.vidzy.app.lab.LabItem
import com.vidzy.app.lab.LabNav
import com.vidzy.app.lab.LabStatus
import com.vidzy.app.lab.LabSummary
import com.vidzy.app.lab.Verdict
import com.vidzy.app.log.Sensors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One comparison: the results side by side, their figures, and the user's verdict on each model. */
@Composable
internal fun LabResultPage(id: String) {
    val ctx = LocalContext.current
    val c = Lab.byId(id)
    var forget by remember { mutableStateOf(false) }
    Screen("השוואה", onBack = { LabNav.back() }) {
        if (c == null) { Text("ההשוואה הזו כבר לא שמורה.", color = C.Sub, fontSize = 14.sp); return@Screen }
        val secret = c.blind && c.winner == null
        val items = LabSummary.order(c)
        fun name(i: LabItem) = if (secret) LabSummary.blindName(items.indexOf(i)) else labName(i.key)
        val live = Lab.running?.id == c.id

        Section(Modifier.enter(0)) {
            Text(c.prompt, color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(if (c.fast) "מהיר" else "איכותי"); Chip("מספר התחלה ${Fmt.ltr(c.seed.toString())}")
                if (c.image != null) Chip("עם תמונה")
            }
            Text(Fmt.date(c.created), color = C.Faint, fontSize = 11.sp)
        }
        if (live) RunningCard(c, link = false)
        if (secret) Section {
            Text("מבחן עיוור", color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text("מסתכלים על התוצאות ובוחרים מי הכי טוב, ואז השמות מתגלים.", color = C.Sub, fontSize = 13.sp)
        }

        // Two in a row, so results are really next to each other on a phone.
        Section(title = if (c.items.count { it.file != null } > 1) "זה ליד זה" else "התוצאות") {
            items.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { i -> Tile(i, name(i), i.key == c.winner, Modifier.weight(1f)) }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            val ready = items.filter { it.status == LabStatus.OK }
            if (ready.size > 1 || (secret && ready.isNotEmpty())) {
                RowDivider()
                Text(if (c.winner == null) "מי הכי טוב?" else "בחרת: ${labName(c.winner)}", color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                // In a blind comparison the choice is final: the names are out.
                if (c.winner == null || !c.blind) PillRow(ready, { name(it) }, { it.key == c.winner }) { i ->
                    Lab.pickWinner(ctx, c, if (i.key == c.winner) null else i.key)
                }
            }
        }

        val ready = items.filter { it.status == LabStatus.OK }
        if (!secret && ready.size > 1) Section(title = "במספרים") {
            Bars("זמן", ready, { it.ms.toFloat() }, { Fmt.ms(it.ms) }, ::name)
            if (ready.any { it.peakMb > 0 }) { RowDivider(); Bars("שיא זיכרון", ready, { it.peakMb.toFloat() }, { Fmt.mb(it.peakMb) }, ::name) }
            Text("קצר יותר זה טוב יותר. בריצה הראשונה של מודל נוסף גם זמן של טעינה ובדיקה.", color = C.Faint, fontSize = 11.sp)
        }

        if (secret && c.done) SoftButton("לגלות את השמות בלי לבחור", Modifier.fillMaxWidth(), icon = Icons.Rounded.Visibility) { Lab.reveal(ctx, c) }
        if (!secret) items.forEach { i -> ItemCard(i, name(i)) }

        if (!live) {
            if (c.items.any { it.status.retry }) PrimaryButton("להריץ את מה שלא הסתיים", Modifier.fillMaxWidth(), icon = Icons.Rounded.Refresh,
                enabled = Jobs.active == null && Lab.running == null) { Lab.retry(ctx, c) }
            SoftButton("עוד סיבוב עם אותו רעיון", Modifier.fillMaxWidth(), icon = Icons.Rounded.Replay) {
                LabForm.prompt = c.prompt; LabForm.seed = (0L..999_999L).random(); LabForm.fast = c.fast; LabForm.blind = c.blind
                LabNav.open()
            }
            if (!secret) SoftButton("העתקת התוצאות", Modifier.fillMaxWidth(), icon = Icons.Rounded.ContentCopy) {
                copyText(ctx, "comparison", LabSummary.text(c, ::labName))
            }
            SoftButton("מחיקת ההשוואה", Modifier.fillMaxWidth(), icon = Icons.Rounded.Delete) { forget = true }
        }
    }
    if (forget && c != null) AlertDialog(
        onDismissRequest = { forget = false },
        title = { Text("למחוק את ההשוואה?") },
        text = { Text("הסרטונים והתמונות עצמם נשארים בגלריה של האפליקציה, וגם הציונים שנתת למודלים.") },
        confirmButton = { TextButton({ forget = false; Lab.forget(ctx, c); LabNav.back() }) { Text("מחיקה", color = C.Text) } },
        dismissButton = { TextButton({ forget = false }) { Text("ביטול", color = C.Sub) } },
        containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub,
    )
}

/** A result in the grid: the video plays in place, a tap opens it large. */
@Composable
private fun Tile(i: LabItem, name: String, best: Boolean, modifier: Modifier) {
    val ctx = LocalContext.current
    val file = Lab.resultFile(ctx, i)
    val shape = RoundedCornerShape(16.dp)
    val ratio = if (i.width > 0 && i.height > 0) (i.width.toFloat() / i.height).coerceIn(0.56f, 1.8f) else 1f
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().aspectRatio(ratio).clip(shape).background(C.veil(0x12))
            .border(if (best) 3.dp else 1.dp, if (best) C.Text else C.Stroke, shape), contentAlignment = Alignment.Center) {
            when {
                file == null -> Text(if (i.status == LabStatus.OK) "הקובץ נמחק" else i.status.he, color = C.Sub, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(8.dp))
                VideoLibrary.isImage(file) -> LabImage(file, Modifier.fillMaxSize().pressable { openVideo(ctx, file) })
                else -> VideoPlayer(file, Modifier.fillMaxSize()) { openVideo(ctx, file) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text((if (best) "★ " else "") + name, color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LabImage(file: java.io.File, modifier: Modifier) {
    val bmp by produceState<android.graphics.Bitmap?>(null, file.path) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 2 }) }
    }
    bmp?.let { Image(it.asImageBitmap(), "התמונה שנוצרה. נגיעה פותחת אותה", modifier, contentScale = ContentScale.Crop) }
}

/** One figure for every model, as bars with the same scale. */
@Composable
private fun Bars(title: String, items: List<LabItem>, value: (LabItem) -> Float, text: (LabItem) -> String, name: (LabItem) -> String) {
    val max = items.maxOf(value).coerceAtLeast(1f)
    Text(title, color = C.Sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    for (i in items.sortedBy(value)) Column {
        Row {
            Text(name(i), color = C.Text, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(text(i), color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(4.dp))
        GlowBar(value(i) / max, Modifier.fillMaxWidth())
    }
}

/** What a model did here, and what the user says about it. */
@Composable
private fun ItemCard(i: LabItem, name: String) {
    val ctx = LocalContext.current
    Section(title = name) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(i.status.he, strong = i.status.retry)
            if (i.width > 0) Chip(Fmt.ltr("${i.width}×${i.height}"))
            if (i.frames > 1) Chip("${i.frames} פריימים")
        }
        i.note?.let { Text(it, color = C.Sub, fontSize = 13.sp) }
        if (i.ms > 0) Column {
            InfoRow("זמן", Fmt.ms(i.ms))
            if (i.coolMs >= 1000) InfoRow("מתוכו המתנה לקירור", Fmt.ms(i.coolMs))
            if (i.peakMb > 0) InfoRow("שיא זיכרון", Fmt.mb(i.peakMb))
            if (i.heat >= 0) InfoRow("הכי חם בזמן הריצה", Sensors.thermalName(i.heat) + if (i.batteryC.isNaN()) "" else " · סוללה ${Math.round(i.batteryC)}°")
        }
        if (i.status == LabStatus.OK) {
            RowDivider()
            RatingEditor(i.key)
        }
        Lab.resultFile(ctx, i)?.let { f ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftButton("לגלריה", Modifier.weight(1f), icon = Icons.Rounded.Download) { saveToGallery(ctx, f) }
                SoftButton("שיתוף", Modifier.weight(1f), icon = Icons.Rounded.Share) { shareVideo(ctx, f) }
            }
        }
    }
}

/** Keep, unsure or not good, with a note. It belongs to the model, not to one result. */
@Composable
internal fun RatingEditor(key: String) {
    val ctx = LocalContext.current
    val r = Lab.notes.ratings[key]
    var note by remember(key) { mutableStateOf(r?.note ?: "") }
    Text("מה דעתך על המודל?", color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Segmented<Verdict?>(Verdict.entries, r?.verdict, { it?.he ?: "" }) { v -> Lab.rate(ctx, key, if (v == r?.verdict) null else v, note) }
    OutlinedTextField(note, { note = it.take(300); Lab.rate(ctx, key, Lab.notes.ratings[key]?.verdict, note) }, Modifier.fillMaxWidth(),
        placeholder = { Text("הערה: מה טוב, מה לא", color = C.Faint, fontSize = 14.sp) }, colors = fieldColors(), shape = RoundedCornerShape(16.dp), maxLines = 3)
}
