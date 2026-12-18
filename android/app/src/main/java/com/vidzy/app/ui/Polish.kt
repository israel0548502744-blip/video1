package com.vidzy.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.vidzy.app.JobState
import com.vidzy.app.Jobs
import com.vidzy.app.engine.Gallery
import com.vidzy.app.engine.Models
import com.vidzy.app.log.Export
import com.vidzy.app.log.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keeps the screen on while [on]. Needed for benchmarks (leaving the app stops one, and the screen
 * going dark counts as leaving) and handy while watching a generation. The power button still works.
 */
@Composable
fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/** "נשאר בערך 4:10 דק'" under a download or import, from the speed seen so far. */
@Composable
fun EtaText(s: JobState) {
    val now = rememberNow()
    val first = remember(s.kind) { System.currentTimeMillis() to s.fraction }
    val eta = Txt.etaMs(first.first, first.second, now, s.fraction)
    Text(if (eta == null) "מחשב כמה זמן נשאר…" else "נשאר בערך " + Fmt.ms(eta), color = C.Sub, fontSize = 12.sp)
}

/** Friendly model name for a run record ("wan21_1_3b" → "Wan 2.1"). */
fun modelName(id: String): String = when (id) {
    "canary" -> "בדיקת NPU"
    else -> Models.byId(id)?.short ?: id
}

/** True when the phone is on a metered network (mobile data or a hotspot). */
fun onMeteredNetwork(ctx: Context): Boolean = runCatching {
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}.getOrDefault(false)

/** Before a big download: a word on mobile data, and on free space when it looks short. */
@Composable
fun DownloadHints(needBytes: Long) {
    val ctx = LocalContext.current
    rememberNow(5000)
    val free = ctx.filesDir.usableSpace
    if (needBytes > 0 && free < needBytes) Text(
        "ייתכן שאין מספיק מקום: ההורדה צריכה עד ${Fmt.bytes(needBytes)} ופנויים ${Fmt.bytes(free)}. כדאי לפנות מקום לפני שמתחילים.",
        color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    if (onMeteredNetwork(ctx)) Text(
        "הטלפון מחובר עכשיו לגלישה סלולרית. ההורדה גדולה, אז כדאי לעבור ל-Wi-Fi.",
        color = C.Text, fontSize = 12.sp)
}

/** Opens the video in the phone's own player (full screen, with seek and pause). */
fun openVideo(ctx: Context, file: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { L.e("ui", "open video failed", it); Jobs.message = "לא הצלחתי לפתוח את הסרטון. " + Txt.whyFailed(it) }
}

fun shareVideo(ctx: Context, file: File) {
    runCatching { Export.share(ctx, file, "video/mp4") }
        .onFailure { L.e("ui", "share failed", it); Jobs.message = "השיתוף נכשל. " + Txt.whyFailed(it) }
}

fun saveToGallery(ctx: Context, file: File): Boolean = runCatching { Gallery.save(ctx, file) }
    .onSuccess { Jobs.message = "הסרטון נשמר בגלריה, בתיקייה ${Fmt.ltr("Movies/Vidzy")}" }
    .onFailure { L.e("ui", "gallery save failed", it); Jobs.message = "השמירה בגלריה נכשלה. " + Txt.whyFailed(it) }
    .isSuccess

private fun videosDir(ctx: Context) = File(ctx.filesDir, "videos")

/**
 * Earlier videos kept on the phone (files/videos), newest first, without the one shown above.
 * Each opens in the phone's player, and can be shared, saved to the gallery or deleted.
 */
@Composable
fun VideoShelf(skip: File?) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val files by produceState(emptyList<File>(), tick, skip, Jobs.active == null) {
        value = withContext(Dispatchers.IO) {
            videosDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".mp4") && f.length() > 0 }.orEmpty()
                .filter { it.path != skip?.path }.sortedByDescending { it.lastModified() }
        }
    }
    var confirm by remember { mutableStateOf<File?>(null) }
    if (files.isEmpty()) return
    Section(title = "סרטונים קודמים (${files.size})") {
        files.take(20).forEachIndexed { i, f ->
            if (i > 0) RowDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f).pressable { openVideo(ctx, f) }, verticalAlignment = Alignment.CenterVertically) {
                    Thumb(f)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(Fmt.date(f.lastModified()), color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(Fmt.bytes(f.length()) + " · נגיעה מנגנת", color = C.Sub, fontSize = 11.sp)
                    }
                }
                CircleIcon(Icons.Rounded.Share, "שיתוף", size = 36.dp) { shareVideo(ctx, f) }
                CircleIcon(Icons.Rounded.Download, "שמירה בגלריה", size = 36.dp) { saveToGallery(ctx, f) }
                CircleIcon(Icons.Rounded.Delete, "מחיקה", size = 36.dp) { confirm = f }
            }
        }
    }
    confirm?.let { f ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("למחוק את הסרטון?") },
            text = { Text("הוא יימחק מהאפליקציה. עותק ששמרת בגלריה נשאר שם.") },
            confirmButton = { TextButton({ confirm = null; com.vidzy.app.engine.VideoLibrary.delete(f); tick++ }) { Text("מחיקה", color = C.Text) } },
            dismissButton = { TextButton({ confirm = null }) { Text("ביטול", color = C.Sub) } },
            containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub,
        )
    }
}

@Composable
fun Thumb(f: File, size: androidx.compose.ui.unit.Dp = 56.dp) {
    val bmp by produceState<Bitmap?>(null, f.path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().use { r -> r.setDataSource(f.path); r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160) }
            }.getOrNull()
        }
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(C.veil(0x14)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.Movie, null, tint = C.Faint, modifier = Modifier.size(24.dp))
    }
}
