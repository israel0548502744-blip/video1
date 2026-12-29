package com.vidzy.app.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.vidzy.app.JobKind
import com.vidzy.app.Jobs
import com.vidzy.app.Nav
import com.vidzy.app.Tab
import com.vidzy.app.engine.Backend
import com.vidzy.app.engine.Neodragon
import com.vidzy.app.engine.QnnNative
import com.vidzy.app.log.Device
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.Quality
import com.vidzy.app.engine.FastWanEngine
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.EditMath
import com.vidzy.app.engine.NewModels
import com.vidzy.app.engine.WanEngine
import com.vidzy.app.log.L
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Runs
import com.vidzy.app.engine.VideoLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the gallery's "שוב" and "וריאציה" buttons hand to the create screen: the same prompt and
 * settings, with the saved seed or a new one. [fromPicture]: the result started from a picture,
 * which is not kept, so the user has to pick it again.
 */
data class Recipe(val prompt: String, val seed: Long, val model: String, val setting: String?, val image: Boolean,
                  val fromPicture: Boolean)

/** A [Recipe] waiting for the create screen to fill itself in (it never starts a run by itself). */
object CreateDraft {
    var pending by mutableStateOf<Recipe?>(null)

    /** Fills the create screen from a gallery item and switches to it. */
    fun open(r: Recipe) { pending = r; L.i("ui", "create screen filled from the gallery (model ${r.model})"); Nav.go(Tab.CREATE) }
}

/** [newSeed] null: the saved seed ("שוב"; null when it was not saved); otherwise a variation. */
internal fun recipeOf(item: VideoLibrary.Item, newSeed: Long?): Recipe? {
    val prompt = item.prompt ?: return null
    val model = item.model ?: return null
    val seed = newSeed ?: item.seed ?: return null
    return Recipe(prompt, seed, model, item.setting, item.isImage, item.mode == "image")
}

/** The [TimeEstimate] key of what the create screen is set to make. */
internal fun createKey(model: String, setting: String, image: Boolean) = TimeEstimate.key(model, setting, image)

@Composable
fun CreateScreen() {
    val ctx = LocalContext.current
    var prompt by rememberSaveable { mutableStateOf("") }
    var seedText by rememberSaveable { mutableStateOf("42") }
    var quality by rememberSaveable { mutableStateOf(Quality.DRAFT) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var modelId by rememberSaveable { mutableStateOf(Models.WAN21.id) }
    var presetId by rememberSaveable { mutableStateOf("draft") }
    var makeImage by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    // LAB: models hidden in the lab are not offered; if the chosen one is hidden, the first one left is used.
    val offered = com.vidzy.app.lab.Lab.visible(ctx, Models.creatable)
    // "שוב" / "וריאציה" from the gallery: fill everything in, start nothing.
    val draft = CreateDraft.pending
    LaunchedEffect(draft) {
        val r = draft ?: return@LaunchedEffect
        CreateDraft.pending = null
        prompt = r.prompt; seedText = r.seed.toString()
        offered.firstOrNull { it.id == r.model }?.let { m ->
            modelId = m.id
            presetId = r.setting?.takeIf { st -> m.presets.any { it.id == st } } ?: m.presets.firstOrNull()?.id ?: "draft"
        }
        Quality.entries.firstOrNull { it.name == r.setting }?.let { quality = it }
        makeImage = r.image
        image = null
        if (r.fromPicture) Jobs.message = "הסרטון הזה התחיל מתמונה, והתמונה לא נשמרת. כדי לקבל אותו סרטון צריך לבחור אותה שוב."
    }
    val spec = offered.firstOrNull { it.id == modelId } ?: offered.first()
    LaunchedEffect(spec.id) { modelId = spec.id }
    val isWan = spec.presets.isNotEmpty()
    /** FastWan on the NPU: image to video only, one fixed size. */
    val isFastWan = spec.id == Models.FASTWAN.id
    /** LTX-Video and image edit have their own sections (NewModelsUi.kt). */
    val isNew = NewModels.all.any { it.id == spec.id }
    val isEdit = spec.id == NewModels.EDIT.id
    var keepPicture by rememberSaveable { mutableStateOf(EditMath.IMAGE_GUIDANCE) }
    /** Neodragon only: an image from its first stage (SSD-1B) instead of a video. */
    val imageMode = makeImage && !isWan && !isFastWan && !isNew
    val preset = spec.presets.firstOrNull { it.id == presetId } ?: spec.presets.firstOrNull()
    val packTick = Packs.tick.intValue
    val ready = remember(packTick, Jobs.active, modelId) { Packs.state(ctx, spec.id) is Packs.State.Ready }
    // Neodragon runs only on the Snapdragon 8 Elite's NPU: say so instead of failing after the tap.
    val npuWhy = remember(modelId) {
        if (spec.backend == Backend.NPU) QnnNative.unsupportedChip(Device.chip(), android.os.Build.SOC_MODEL) else null
    }

    // Prewarm: with Neodragon chosen, its pack ready and nothing running, load the first-frame
    // graphs in the background while the prompt is typed; choosing another model lets them go.
    val isNeodragon = spec.id == Packs.NEODRAGON
    val warm = com.vidzy.app.engine.Prewarm.graphs(isNeodragon, ready, Jobs.active != null, npuWhy == null, image != null && !imageMode)
    LaunchedEffect(warm, isNeodragon) {
        if (warm.isNotEmpty()) Jobs.startPrewarm(ctx.applicationContext, warm)
        else if (!isNeodragon) Jobs.dropPrewarm("model ${spec.id} chosen")
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) image = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                // A 200 MP photo decoded at full size takes about 800 MB: scale it down while decoding.
                val big = maxOf(info.size.width, info.size.height)
                if (big > MAX_IMAGE_SIDE) {
                    val k = MAX_IMAGE_SIDE.toFloat() / big
                    d.setTargetSize(maxOf(1, (info.size.width * k).toInt()), maxOf(1, (info.size.height * k).toInt()))
                }
            }
        }.onFailure { L.e("ui", "could not read picked image", it) }.getOrNull()
    }

    val runs by produceState(emptyList<RunRec>(), Runs.tick.intValue) { value = withContext(Dispatchers.IO) { Runs.all() } }
    val estimateKey = when {
        imageMode -> createKey(spec.id, quality.name, true)
        isFastWan || isNew -> createKey(spec.id, "", false)
        isWan -> createKey(spec.id, preset?.id ?: "", false)
        else -> createKey(spec.id, quality.name, false)
    }
    val typical = remember(runs, estimateKey) { TimeEstimate.typicalMs(runs, estimateKey) }

    Screen(if (isEdit) "עריכת תמונה" else if (imageMode) "יצירת תמונה" else "יצירת סרטון", actions = { if (Jobs.active?.kind != JobKind.GENERATE) HeatChip() }) {
        GradientText("וידאו מטקסט, בלי אינטרנט", 22.sp, Modifier.enter(0))
        Section(Modifier.enter(1), title = "מודל") {
            Segmented(offered, spec, { it.short }, perRow = 2) { modelId = it.id; presetId = it.presets.firstOrNull()?.id ?: "draft" }
            Spacer(Modifier.height(6.dp))
            Text(when {
                isNew -> newModelHint(spec)
                isFastWan -> "רץ על ה-NPU של Snapdragon 8 Elite. מתמונה לסרטון בלבד: 480×480, 49 פריימים (2 שניות), 3 צעדים."
                isWan -> "רץ על המעבד הראשי של הטלפון. סרטון קצר לוקח כמה דקות או יותר."
                imageMode -> "רץ על ה-NPU של הטלפון: רק השלב הראשון של Neodragon (SSD-1B) מצייר תמונה אחת, בכמה שניות."
                else -> "רץ על ה-NPU של הטלפון: 49 פריימים, 2 שניות."
            }, color = C.Sub, fontSize = 12.sp)
            if (isNeodragon && Jobs.active == null) when (Jobs.prewarm) {
                com.vidzy.app.engine.Prewarm.State.LOADING -> Text("טוען את המודל מראש ברקע, כדי שהיצירה תתחיל מהר יותר.", color = C.Faint, fontSize = 11.sp)
                com.vidzy.app.engine.Prewarm.State.READY -> Text("המודל טעון ומוכן: היצירה תתחיל מיד.", color = C.Faint, fontSize = 11.sp)
                else -> {}
            }
            if (!isWan && !isFastWan && !isNew) {
                Spacer(Modifier.height(10.dp))
                Segmented(listOf(false, true), makeImage, { if (it) "תמונה" else "סרטון" }) { makeImage = it }
            }
        }

        if (!ready) Section(Modifier.enter(1)) {
            NavRow(Icons.Rounded.Download, "המודל עוד לא מותקן", "${Fmt.ltr(spec.title)}: הורדה במסך המודלים") { Nav.go(Tab.MODELS) }
        }

        // LAB: out of the way while a video is made, so its progress and live preview are on screen.
        if (Jobs.active?.kind != JobKind.GENERATE || com.vidzy.app.lab.Lab.running != null) LabEntryRow()
        ChargingWarning()

        val running = Jobs.active
        Jobs.pending?.let { cp ->
            if (running == null) Section(Modifier.enter(1), title = "יצירה שנקטעה") {
                Text("נעצרה אחרי ${cp.nextUnit} מתוך ${cp.numUnits} יחידות (${Fmt.date(cp.time)}). אפשר להמשיך מאותה נקודה.",
                    color = C.Sub, fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("להמשיך", Modifier.weight(1f), icon = Icons.Rounded.PlayArrow,
                        enabled = Packs.state(ctx, Packs.NEODRAGON) is Packs.State.Ready) { Jobs.resume(ctx) }
                    SoftButton("למחוק", Modifier.weight(1f), icon = Icons.Rounded.Close) { Jobs.dropPending(ctx) }
                }
            }
        }
        if (running?.kind == JobKind.GENERATE) {
            GenerateProgress()
        } else {
            Section(Modifier.enter(2), title = if (isEdit) "מה לשנות בתמונה" else if (imageMode) "מה יהיה בתמונה" else "מה יקרה בסרטון") {
                // English is typed here, so the field reads left to right while the screen stays RTL.
                OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth().heightIn(min = 110.dp),
                    placeholder = { Text("למשל: " + Fmt.ltr(if (isEdit) "make it a snowy winter day" else "a red fox running through fresh snow"), color = C.Faint) },
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrLtr),
                    colors = fieldColors(), shape = RoundedCornerShape(16.dp))
                Spacer(Modifier.height(4.dp))
                if (Txt.hasHebrew(prompt)) Text("יש בטקסט עברית, והמודל מבין רק אנגלית. כדאי לכתוב את התיאור באנגלית.",
                    color = C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                else Text("המודל מבין אנגלית בלבד. תיאור קצר וברור עובד הכי טוב: מי, מה עושה, איפה.", color = C.Faint, fontSize = 12.sp)
            }
            if (isEdit) EditStrength(Modifier.enter(3), keepPicture) { keepPicture = it }
            if (!isFastWan && !isNew) Section(Modifier.enter(3), title = "איכות") {
                if (isWan && preset != null) {
                    Segmented(spec.presets, preset, { it.he }) { presetId = it.id }
                    Spacer(Modifier.height(6.dp))
                    Text(Txt.bidi(preset.detail), color = C.Sub, fontSize = 12.sp)
                } else {
                    Segmented(Quality.entries, quality, { it.he }) { quality = it }
                    Spacer(Modifier.height(6.dp))
                    Text(Txt.bidi(if (imageMode) imageDetail(quality) else quality.detail), color = C.Sub, fontSize = 12.sp)
                }
            }
            if (!isWan && !imageMode) Section(Modifier.enter(4), title = if (isEdit) "התמונה לעריכה" else if (isFastWan) "תמונה (חובה)" else "תמונת פתיחה (לא חובה)") {
                if (isFastWan) {
                    Text("המודל הזה הופך תמונה לסרטון בלבד. התמונה תיחתך לריבוע מהמרכז.", color = C.Sub, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                }
                val img = image
                if (img == null) SoftButton("בחירת תמונה", Modifier.fillMaxWidth(), icon = Icons.Rounded.Image) {
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(img.asImageBitmap(), null, Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
                    Spacer(Modifier.width(12.dp))
                    Text(if (isEdit) "התמונה הזו תשתנה לפי ההוראה. המקור נשאר כמו שהוא" else "הסרטון יתחיל מהתמונה הזו", color = C.Sub, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    CircleIcon(Icons.Rounded.Close, "הסרה") { image = null }
                }
            }
            Section(Modifier.enter(5)) {
                Row(Modifier.fillMaxWidth().pressable { advanced = !advanced }, verticalAlignment = Alignment.CenterVertically) {
                    Text("מתקדם", color = C.Text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    if (!advanced) Text(Fmt.ltr("Seed $seedText"), color = C.Sub, fontSize = 13.sp)
                    Spacer(Modifier.width(6.dp))
                    Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        if (advanced) "סגירת ההגדרות המתקדמות" else "פתיחת ההגדרות המתקדמות", tint = C.Sub, modifier = Modifier.size(22.dp))
                }
                if (advanced) {
                    Text("Seed (מספר התחלה)", color = C.Sub, fontSize = 13.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(seedText, { s -> seedText = s.filter { it.isDigit() }.take(10) }, Modifier.weight(1f),
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                            colors = fieldColors(), shape = RoundedCornerShape(16.dp))
                        Spacer(Modifier.width(10.dp))
                        CircleIcon(Icons.Rounded.Casino, "מספר התחלה אקראי") { seedText = (0..999_999).random().toString() }
                    }
                    Text(if (imageMode) "אותו תיאור ואותו מספר נותנים אותה תמונה. מספר אחר נותן גרסה אחרת."
                        else "אותו תיאור ואותו מספר נותנים אותו סרטון. מספר אחר נותן גרסה אחרת.", color = C.Faint, fontSize = 11.sp)
                }
            }
            // The typical time of this model and setting on this phone; nothing before the first run.
            val verb = if (isEdit) "עריכה" else "יצירה"
            PrimaryButton(if (typical != null) "$verb · בערך ${TimeEstimate.he(typical)}" else verb, Modifier.fillMaxWidth(), icon = Icons.Rounded.AutoAwesome,
                enabled = ready && npuWhy == null && prompt.isNotBlank() && running == null && ((!isFastWan && !isEdit) || image != null)) {
                val seed = seedText.toLongOrNull() ?: 42L
                val img = image
                if (isEdit) { if (img != null) Jobs.editImage(ctx, prompt.trim(), seed, img, keepPicture) }
                else if (isNew) Jobs.generateLtx(ctx, spec, prompt.trim(), seed, img)
                else if (imageMode) Jobs.generateImage(ctx, prompt.trim(), seed, quality)
                else if (isFastWan && img != null) Jobs.generateFastWan(ctx, prompt.trim(), seed, img)
                else if (isWan && preset != null) Jobs.generateWan(ctx, spec, prompt.trim(), seed, preset)
                else Jobs.generate(ctx, prompt.trim(), seed, quality, image)
            }
            // Say why the button is grey, instead of leaving it silently disabled.
            when {
                npuWhy != null -> Text(npuWhy, color = C.Sub, fontSize = 12.sp)
                running != null -> Text("רצה עכשיו משימה אחרת: ${running.kind.he}. אפשר ליצור כשהיא תסתיים.", color = C.Sub, fontSize = 12.sp)
                !ready -> Text("קודם צריך להוריד את המודל, במסך המודלים.", color = C.Sub, fontSize = 12.sp)
                prompt.isBlank() -> Text(if (isEdit) "צריך קודם לכתוב מה לשנות בתמונה." else if (imageMode) "צריך קודם לכתוב מה יהיה בתמונה." else "צריך קודם לכתוב מה יקרה בסרטון.", color = C.Sub, fontSize = 12.sp)
                isEdit && image == null -> Text("צריך לבחור תמונה לעריכה.", color = C.Sub, fontSize = 12.sp)
                isFastWan && image == null -> Text("צריך לבחור תמונה: המודל הזה הופך תמונה לסרטון.", color = C.Sub, fontSize = 12.sp)
            }
        }

        Jobs.lastImage?.let { im ->
            Section(title = "התמונה האחרונה") {
                Image(im.bitmap.asImageBitmap(), "התמונה שנוצרה. נגיעה פותחת אותה",
                    Modifier.fillMaxWidth().aspectRatio(im.width.toFloat() / im.height).clip(RoundedCornerShape(18.dp))
                        .border(1.dp, C.Stroke, RoundedCornerShape(18.dp)).pressable { openVideo(ctx, im.file) },
                    contentScale = ContentScale.Fit)
                Spacer(Modifier.height(8.dp))
                Text("${Fmt.ltr("${im.width}×${im.height}")} · ${Fmt.ltr("PNG")} · נגיעה בתמונה פותחת אותה", color = C.Sub, fontSize = 12.sp)
                Jobs.lastRun?.let { r -> Text("זמן כולל: ${Fmt.ms(r.totalMs)} · שיא זיכרון ${Fmt.mb(r.peakRss)}", color = C.Sub, fontSize = 12.sp) }
                Spacer(Modifier.height(10.dp))
                var saved by remember(im.file.path) { mutableStateOf(false) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftButton(if (saved) "נשמרה בגלריה" else "שמירה בגלריה", Modifier.weight(1f),
                        icon = if (saved) Icons.Rounded.CheckCircle else Icons.Rounded.Download, enabled = !saved) {
                        saved = saveToGallery(ctx, im.file)
                    }
                    SoftButton("שיתוף", Modifier.weight(1f), icon = Icons.Rounded.Share) { shareVideo(ctx, im.file) }
                }
            }
        }
        Jobs.lastVideo?.let { v ->
            Section(title = "הסרטון האחרון") {
                VideoPlayer(v.video, Modifier.fillMaxWidth().aspectRatio(if (v.width > 0 && v.height > 0) v.width.toFloat() / v.height else 1f)
                    .clip(RoundedCornerShape(18.dp)).border(1.dp, C.Stroke, RoundedCornerShape(18.dp))) { openVideo(ctx, v.video) }
                Spacer(Modifier.height(8.dp))
                Text("${v.frames} פריימים · ${Fmt.ltr("${v.width}×${v.height}")} · ${Fmt.ltr("${v.fps} fps")} · נגיעה בסרטון פותחת אותו בנגן",
                    color = C.Sub, fontSize = 12.sp)
                Jobs.lastRun?.let { r -> Text("זמן כולל: ${Fmt.ms(r.totalMs)} · שיא זיכרון ${Fmt.mb(r.peakRss)}", color = C.Sub, fontSize = 12.sp) }
                Spacer(Modifier.height(10.dp))
                var saved by remember(v.video.path) { mutableStateOf(false) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftButton(if (saved) "נשמר בגלריה" else "שמירה בגלריה", Modifier.weight(1f),
                        icon = if (saved) Icons.Rounded.CheckCircle else Icons.Rounded.Download, enabled = !saved) {
                        saved = saveToGallery(ctx, v.video)
                    }
                    SoftButton("שיתוף", Modifier.weight(1f), icon = Icons.Rounded.Share) { shareVideo(ctx, v.video) }
                }
            }
        }
        if (running?.kind != JobKind.GENERATE) VideoShelf(skip = Jobs.lastVideo?.video ?: Jobs.lastImage?.file)
    }
}

@Composable
private fun GenerateProgress() {
    val s = Jobs.active ?: return
    Section(title = if (s.model == NewModels.EDIT.id) "עורך תמונה" else if (s.model == Jobs.IMAGE_MODEL) "יוצר תמונה" else "יוצר סרטון") {
        PreviewOrRing(s) { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ProgressRing(s.fraction, Modifier.size(150.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${(s.fraction * 100).toInt()}%", color = C.Text, fontSize = 30.sp)
                    ElapsedText(s.startedAt)
                }
            }
        } }
        NoiseWarning()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { RemainingText(s) }
            HeatChip()
        }
        if (s.cooling) CoolingNote()
        Spacer(Modifier.height(12.dp))
        val steps = when (s.model) {
            Packs.NEODRAGON -> Neodragon.STEPS
            Jobs.IMAGE_MODEL -> Neodragon.IMAGE_STEPS
            Models.FASTWAN.id -> FastWanEngine.STEPS
            in NewModels.all.map { it.id } -> newModelSteps(s.model)
            else -> WanEngine.STEPS
        }
        val idx = steps.indexOfFirst { it.first == s.step }
        steps.forEachIndexed { i, (_, label) ->
            StepRow(label, when { idx < 0 -> StepState.PENDING; i < idx -> StepState.DONE; i == idx -> StepState.ACTIVE; else -> StepState.PENDING },
                if (i == idx) s.detail.ifBlank { null } else null)
        }
        Spacer(Modifier.height(10.dp))
        SoftButton("ביטול", Modifier.fillMaxWidth(), icon = Icons.Rounded.Close) { Jobs.cancel() }
    }
}

/** What a quality level means for an image (SSD-1B's own size; NORMAL adds the 2x upscaler). */
internal fun imageDetail(q: Quality) = if (q.upscale) "גודל SSD-1B, עם הגדלה פי 2 (אם הגודל מתאים למגדיל)" else "הגודל של SSD-1B, בלי הגדלה"

/** Longest side of a picked start image after decoding. */
private const val MAX_IMAGE_SIDE = 1280

/**
 * Looping silent player. Released when it leaves the screen, so no player is kept alive in the background.
 * [onClick]: a tap (the full-screen player, from the create screen).
 */
@Composable
fun VideoPlayer(file: java.io.File, modifier: Modifier, onClick: (() -> Unit)? = null) {
    val click = rememberUpdatedState(onClick)
    AndroidView({ c ->
        VideoView(c).apply {
            setOnPreparedListener { it.isLooping = true; it.setVolume(0f, 0f); start() }
            // Without this Android shows its own "Can't play this video" dialog (e.g. the file was deleted).
            setOnErrorListener { _, what, extra -> L.w("ui", "player error $what/$extra for $tag"); true }
            contentDescription = "הסרטון שנוצר. נגיעה פותחת אותו בנגן"
            setOnClickListener { click.value?.invoke() }
        }
    }, modifier, update = { v ->
        if (v.tag != file.path) { v.tag = file.path; v.setVideoPath(file.path) }
    }, onRelease = { v -> v.stopPlayback(); v.setOnPreparedListener(null); v.tag = null })
}

/** Heavy work while charging heats the battery: suggest unplugging. */
@Composable
fun ChargingWarning() {
    rememberNow(5000)
    val b = com.vidzy.app.log.Sensors.battery()
    if (com.vidzy.app.engine.ThermalGuard.chargingWarning(b.tempC, b.charging)) Section {
        Text("הטלפון בטעינה והסוללה ב-${Math.round(b.tempC)} מעלות. טעינה בזמן יצירה מחממת עוד יותר, אז כדאי לנתק את המטען.",
            color = C.Text, fontSize = 13.sp)
    }
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = C.Text, unfocusedTextColor = C.Text, cursorColor = C.Text,
    focusedBorderColor = C.Text, unfocusedBorderColor = C.Stroke,
    focusedContainerColor = C.Sink, unfocusedContainerColor = C.Sink,
)
