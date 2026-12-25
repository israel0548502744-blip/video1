package com.vidzy.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.Jobs
import com.vidzy.app.Nav
import com.vidzy.app.Tab
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.log.Runs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every video and image the app made (files/videos): open, save to the gallery, share, delete. */
@Composable
fun VideosScreen() {
    val ctx = LocalContext.current
    Editor.open?.let { v -> EditorScreen(v) { Editor.open = null }; return }  // post-export: the editor covers the list
    var tick by remember { mutableIntStateOf(0) }
    val still = LocalInspectionMode.current  // screenshots: one frame, so the list has to be there at once
    val items by produceState<List<VideoLibrary.Item>?>(if (still) VideoLibrary.list(ctx, Runs.all()) else null, tick, Runs.tick.intValue, Jobs.active == null) {
        value = withContext(Dispatchers.IO) { VideoLibrary.list(ctx, Runs.all()) }
    }
    var confirm by remember { mutableStateOf<VideoLibrary.Item?>(null) }

    Column(Modifier.fillMaxSize()) {
        TopBar("הסרטונים והתמונות שלי")
        val list = items
        when {
            list == null -> {}
            list.isEmpty() -> Column(Modifier.padding(16.dp)) {
                Section {
                    Text("עדיין אין סרטונים או תמונות", color = C.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text("כל סרטון ותמונה שתיצור יופיעו כאן, וגם סרטונים שנוצרו במדידה.", color = C.Sub, fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton("ליצירת סרטון") { Nav.go(Tab.CREATE) }
                }
            }
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    val bytes = list.sumOf { it.bytes }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val images = list.count { it.isImage }
                        if (list.size - images > 0) Chip("${list.size - images} סרטונים")
                        if (images > 0) Chip("$images תמונות")
                        Chip(Fmt.bytes(bytes))
                    }
                }
                items(list, key = { it.file.path }) { v -> VideoCard(v) { confirm = v } }
            }
        }
    }

    confirm?.let { v ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("למחוק את ${what(v.file)}?") },
            text = { Text("הקובץ יימחק מהאפליקציה. עותק ששמרת בגלריה נשאר שם.") },
            confirmButton = { TextButton({ confirm = null; VideoLibrary.delete(v.file); tick++ }) { Text("מחיקה", color = C.Text) } },
            dismissButton = { TextButton({ confirm = null }) { Text("ביטול", color = C.Sub) } },
            containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoCard(v: VideoLibrary.Item, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val duration by produceState<Long?>(null, v.file.path) {
        value = if (v.isImage) null else withContext(Dispatchers.IO) { VideoLibrary.durationMs(v.file) }
    }
    val edit = remember(v.file.path) { com.vidzy.app.post.PostMeta.read(v.file).edit }  // post-export: what was done to it
    Section {
        Row(Modifier.fillMaxWidth().pressable { openVideo(ctx, v.file) }, verticalAlignment = Alignment.CenterVertically) {
            Thumb(v.file, 84.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(v.prompt?.let { Txt.short(it, 80) } ?: if (v.bench) "סרטון מדידה" else if (v.isImage) "תמונה בלי תיאור" else "סרטון בלי תיאור",
                    color = if (v.prompt != null) C.Text else C.Sub, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 4)
                Spacer(Modifier.height(4.dp))
                Text(Fmt.date(v.created) + (edit?.let { " · $it" } ?: ""), color = C.Sub, fontSize = 12.sp, maxLines = 2)
            }
        }
        // What it was made with: enough to make it again (the "שוב" button below).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (v.isImage) Chip(if (VideoLibrary.isGif(v.file)) "GIF" else "תמונה")
            edit?.let { Chip("ערוך") }  // post-export
            v.model?.let { Chip(modelName(it)) }
            settingLabel(v.model, v.setting)?.let { Chip(it) }
            if (v.mode == "image") Chip("מתמונה")
            duration?.let { Chip(Fmt.ltr("%.1f".format(it / 1000.0)) + " שנ׳") }
            v.seed?.let { Chip(Fmt.ltr("seed $it")) }
            v.totalMs?.let { Chip("נוצר ב-" + Fmt.ms(it)) }
            Chip(Fmt.bytes(v.bytes))
            if (v.bench) Chip("מדידה")
        }
        val again = remember(v) { recipeOf(v, null) }
        val canVary = v.prompt != null && v.model != null
        if (again != null || canVary) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SoftButton("שוב", Modifier.weight(1f), icon = Icons.Rounded.Replay, enabled = again != null) {
                again?.let { CreateDraft.open(it) }
            }
            SoftButton("וריאציה", Modifier.weight(1f), icon = Icons.Rounded.Shuffle) {
                recipeOf(v, (0..999_999).random().toLong())?.let { CreateDraft.open(it) }
            }
        }
        RowDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Action(if (v.isImage) Icons.Rounded.Image else Icons.Rounded.PlayArrow, if (v.isImage) "פתיחה" else "ניגון") { openVideo(ctx, v.file) }
            if (!v.isImage) Action(Icons.Rounded.Edit, "עריכה") { Editor.open = v }  // post-export
            Action(Icons.Rounded.Download, "לגלריה") { saveToGallery(ctx, v.file) }
            Action(Icons.Rounded.Share, "שיתוף") { shareVideo(ctx, v.file) }
            Action(Icons.Rounded.Delete, "מחיקה") { onDelete() }
        }
    }
}

@Composable
private fun Action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CircleIcon(icon, label, size = 40.dp, onClick = onClick)
        Text(label, color = C.Sub, fontSize = 11.sp)
    }
}
