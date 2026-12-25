package com.vidzy.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.BuildConfig
import com.vidzy.app.JobKind
import com.vidzy.app.Jobs
import com.vidzy.app.Prefs
import com.vidzy.app.engine.Availability
import com.vidzy.app.engine.Backend
import com.vidzy.app.engine.ModelSpec
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.QnnNative
import com.vidzy.app.log.Device
import com.vidzy.app.log.Mem

@Composable
fun ModelsScreen() {
    val ctx = LocalContext.current
    val tick = Packs.tick.intValue
    val busy = Jobs.active
    var confirmDelete by remember { mutableStateOf<ModelSpec?>(null) }

    Screen("מודלים") {
        LabEntryRow()  // LAB
        if (busy?.kind == JobKind.DOWNLOAD || busy?.kind == JobKind.IMPORT) JobCard()
        Models.all.forEachIndexed { i, spec ->
            ModelCard(spec, Modifier.enter(i), tick, busy == null) { confirmDelete = spec }
        }

        Section(Modifier.enter(Models.all.size), title = "אחסון והתקן") {
            // Files shared between models are hard links: count each once.
            val disk = remember(tick, busy) {
                // Folders too (FastWan keeps its parts in dit/, text/, tae/); a file is keyed by its
                // path inside the pack, so dit/c2/model.bin and dit/c8/model.bin both count.
                Models.all.flatMap { m -> val d = Packs.dir(ctx, m.id); d.walkBottomUp().filter { it.isFile }.map { it.relativeTo(d).path to it.length() }.toList() }
                    .distinct().sumOf { it.second }
            }
            InfoRow("בשימוש על ידי המודלים", Fmt.bytes(disk))
            InfoRow("פנוי בטלפון", Fmt.bytes(ctx.filesDir.usableSpace))
            InfoRow("זיכרון פנוי עכשיו", Fmt.mb(Mem.availMb()) + " מתוך " + Fmt.mb(Mem.totalMb()))
            InfoRow("שבב", Fmt.ltr(android.os.Build.SOC_MODEL) + if (Device.chip() == null) " (לא נתמך)" else "")
            InfoRow("ONNX Runtime / QNN", Fmt.ltr(Device.ortVersion() + " / " + BuildConfig.QNN_VERSION))
            InfoRow("stable-diffusion.cpp", BuildConfig.SDCPP_COMMIT)
        }
    }

    confirmDelete?.let { spec ->
        val disk = Packs.diskBytes(ctx, spec.id)
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("למחוק את ${Fmt.ltr(spec.title)}?") },
            text = { Text("יתפנו ${Fmt.bytes(disk)}. אפשר להוריד שוב אחר כך.") },
            confirmButton = { TextButton({ confirmDelete = null; Jobs.deleteModel(ctx, spec.id) }) { Text("מחיקה", color = C.Text) } },
            dismissButton = { TextButton({ confirmDelete = null }) { Text("ביטול", color = C.Sub) } },
            containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub,
        )
    }
}

@Composable
private fun ModelCard(spec: ModelSpec, modifier: Modifier, tick: Int, idle: Boolean, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val state = remember(tick, idle) { Packs.state(ctx, spec.id) }
    val disk = remember(tick, idle) { Packs.diskBytes(ctx, spec.id) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) Jobs.import(ctx, uri)
    }
    Section(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Rounded.Memory, inverted = state is Packs.State.Ready)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(spec.title, color = C.Text, fontSize = 18.sp)
                Text(Txt.bidi(spec.subtitle), color = C.Sub, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(spec.backend.he)
            when (state) {
                is Packs.State.Ready -> Chip("מותקן")
                is Packs.State.Partial -> Chip("הורדה חלקית", strong = true)
                is Packs.State.Missing -> Chip(spec.availability.he, strong = spec.availability != Availability.DOWNLOAD)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(Txt.bidi(spec.status), color = C.Sub, fontSize = 12.sp)
        if (spec.speed.isNotEmpty()) Text(Txt.bidi("מהירות: ${spec.speed}"), color = C.Sub, fontSize = 12.sp)
        // Downloadable models show the size on their button; a model waiting for its upload says it here.
        if (spec.totalBytes > 0 && spec.availability != Availability.DOWNLOAD && state is Packs.State.Missing) Text("גודל ההורדה: ${Fmt.bytes(spec.totalBytes)}", color = C.Sub, fontSize = 12.sp)
        Text("רישיון: ${spec.license}", color = C.Faint, fontSize = 11.sp)
        if (spec.terms.isNotEmpty()) ModelTerms(spec.terms)  // LTX, image edit (NewModelsUi.kt)

        if (state is Packs.State.Partial) {
            Spacer(Modifier.height(6.dp))
            Text("${Fmt.bytes(state.haveBytes)} מתוך ${Fmt.bytes(state.totalBytes)} · חסרים ${state.missing.size} קבצים",
                color = C.Sub, fontSize = 12.sp)
            GlowBar(state.haveBytes.toFloat() / state.totalBytes.coerceAtLeast(1), Modifier.fillMaxWidth().padding(top = 6.dp))
        }
        if (state is Packs.State.Ready) {
            Spacer(Modifier.height(6.dp))
            Text("${state.manifest.files.size} קבצים · ${Fmt.bytes(state.bytes)}", color = C.Sub, fontSize = 12.sp)
        }

        // Neodragon runs only on the Snapdragon 8 Elite: say so before an 8.6 GB download.
        val chipWhy = if (spec.backend == Backend.NPU && spec.availability == Availability.DOWNLOAD)
            QnnNative.unsupportedChip(Device.chip(), android.os.Build.SOC_MODEL) else null
        if (chipWhy != null && state !is Packs.State.Ready) {
            Spacer(Modifier.height(8.dp))
            Chip("לא נתמך בטלפון הזה", strong = true)
            Text(Txt.bidi(chipWhy), color = C.Sub, fontSize = 12.sp)
        }
        // Models with fixed file addresses (Wan, Neodragon): one button.
        if (spec.availability == Availability.DOWNLOAD && state !is Packs.State.Ready) {
            Spacer(Modifier.height(10.dp))
            PrimaryButton(if (state is Packs.State.Partial || disk > 0) "המשך הורדה" else "הורדה (${Fmt.bytes(spec.totalBytes)})",
                Modifier.fillMaxWidth(), icon = Icons.Rounded.CloudDownload, enabled = idle && chipWhy == null) { Jobs.downloadModel(ctx, spec) }
            Spacer(Modifier.height(4.dp))
            Text("כדאי Wi-Fi. הורדה שנקטעה ממשיכה מאותה נקודה, וכל קובץ נבדק אחרי ההורדה. אפשר לצאת מהאפליקציה בזמן ההורדה.",
                color = C.Faint, fontSize = 11.sp)
            DownloadHints((spec.totalBytes - disk).coerceAtLeast(0))
        }
        // Neodragon: a converted pack already on the phone (a folder with manifest.json) can be imported.
        if (spec.id == Packs.NEODRAGON && state !is Packs.State.Ready) {
            Spacer(Modifier.height(8.dp))
            SoftButton("ייבוא חבילה מתיקייה בטלפון", Modifier.fillMaxWidth(), icon = Icons.Rounded.FolderOpen, enabled = idle) { importer.launch(null) }
        }
        if (disk > 0) {
            Spacer(Modifier.height(10.dp))
            SoftButton("מחיקה (${Fmt.bytes(disk)})", Modifier.fillMaxWidth(), icon = Icons.Rounded.Delete, enabled = idle) { onDelete() }
        }
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = C.Sub, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = C.Text, fontSize = 13.sp)
    }
}
