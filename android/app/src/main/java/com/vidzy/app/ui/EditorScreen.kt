package com.vidzy.app.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.JobKind
import com.vidzy.app.JobState
import com.vidzy.app.Jobs
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.VideoEncoder
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.log.L
import com.vidzy.app.post.AudioIn
import com.vidzy.app.post.EditSpec
import com.vidzy.app.post.Format
import com.vidzy.app.post.JoinedSource
import com.vidzy.app.post.Mix
import com.vidzy.app.post.Motion
import com.vidzy.app.post.MusicSpec
import com.vidzy.app.post.Pipeline
import com.vidzy.app.post.PostCaps
import com.vidzy.app.post.PostJobs
import com.vidzy.app.post.PostMeta
import com.vidzy.app.post.PostModels
import com.vidzy.app.post.Smooth
import com.vidzy.app.post.Src
import com.vidzy.app.post.TextLook
import com.vidzy.app.post.TextOverlay
import com.vidzy.app.post.TextPos
import com.vidzy.app.post.TextSize
import com.vidzy.app.post.TextSpec
import com.vidzy.app.post.Timeline
import com.vidzy.app.post.Upscale
import com.vidzy.app.post.VideoInfo
import com.vidzy.app.post.VideoReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Which video the editor is open on (null = the gallery list). */
object Editor { var open by mutableStateOf<VideoLibrary.Item?>(null) }

/** A picked song's length, for the "where to start" slider. */
data class Song(val spec: MusicSpec, val seconds: Float)

/** Loads the video's frames (small) and hands everything to [EditorContent]. */
@Composable
fun EditorScreen(item: VideoLibrary.Item, onBack: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = onBack)
    var error by remember(item.file.path) { mutableStateOf<String?>(null) }
    val frames = remember(item.file.path) { mutableStateListOf<ImageBitmap>() }
    val info by produceState<VideoInfo?>(null, item.file.path) {
        withContext(Dispatchers.IO) {
            runCatching {
                val i = VideoInfo.of(item.file)
                withContext(Dispatchers.Main) { value = i }
                val k = minOf(1f, PREVIEW_SIDE / maxOf(i.w, i.h).toFloat())
                VideoReader.frames(item.file, 0 until i.frames, { ensureActive() }) { _, b ->
                    val s = android.graphics.Bitmap.createScaledBitmap(b, maxOf(1, (i.w * k).toInt()), maxOf(1, (i.h * k).toInt()), true)
                    // createScaledBitmap may hand back the same bitmap, which the reader recycles.
                    frames += (if (s === b) b.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else s).asImageBitmap()
                }
            }.onFailure { if (it !is kotlinx.coroutines.CancellationException) { L.e("ui", "editor could not read ${item.file.name}", it); error = "לא הצלחתי לקרוא את הסרטון. " + Txt.whyFailed(it) } }
        }
    }
    val caps = remember(Packs.tick.intValue) { PostModels.caps(ctx) }
    val meta = remember(item.file.path) { PostMeta.read(item.file) }
    val whyNotExtend = remember(item.file.path, Packs.tick.intValue) { PostJobs.whyNotExtend(ctx, item.file) }
    var spec by remember(item.file.path) { mutableStateOf(EditSpec()) }
    var song by remember(item.file.path) { mutableStateOf<Song?>(null) }
    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val sec = AudioIn.seconds(ctx, uri)
            if (sec == null) Jobs.message = "לא הצלחתי לקרוא את השיר הזה. אפשר לנסות קובץ אחר."
            else song = Song(MusicSpec(uri.toString(), fileName(ctx, uri)), sec.toFloat())
        }
    }
    val result = PostJobs.last?.takeIf { it.exists() && PostMeta.read(it).source == item.file.name }

    Column(Modifier.fillMaxSize()) {
        TopBar("עריכה", onBack)
        val i = info
        if (i == null) { Column(Modifier.padding(16.dp)) { Section { Text(error ?: "קורא את הסרטון…", color = C.Sub, fontSize = 14.sp) } } }
        else EditorContent(i, frames, caps, meta.extensions, whyNotExtend, item.prompt, spec, { spec = it }, song, { song = it }, Jobs.active,
            pickSong = { pickSong.launch(arrayOf("audio/*")) },
            save = { PostJobs.edit(ctx, item.file, spec.copy(music = song?.spec), item.prompt, item.model) },
            extend = { p -> PostJobs.extend(ctx, item.file, p, (0L..999_999L).random(), item.model) },
            result = result?.let { r -> { ResultSection(ctx, r) } })
    }
}

private const val PREVIEW_SIDE = 320

private fun fileName(ctx: Context, uri: Uri): String = runCatching {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull() ?: "שיר"

/** One tap for the common things. */
private enum class Quick(val he: String, val set: (EditSpec) -> EditSpec) {
    TALL("לטיקטוק ורילס", { it.copy(format = Format.TALL_BLUR, gif = false) }),
    BOOMERANG("בומרנג", { it.copy(motion = Motion.BOOMERANG, repeat = 2) }),
    LOOP("לולאה בלי סוף", { it.copy(motion = Motion.LOOP, repeat = 3) }),
    GIF("GIF לוואטסאפ", { it.copy(gif = true, motion = Motion.LOOP, repeat = 1, format = Format.ORIGINAL) }),
    RESET("להתחיל מחדש", { EditSpec() }),
}

/** The whole editor. Only plain values come in, so a test can draw it without Android's codecs. */
@Composable
fun EditorContent(
    info: VideoInfo, frames: List<ImageBitmap>, caps: PostCaps, extensions: Int, whyNotExtend: String?, prompt: String?,
    spec: EditSpec, onSpec: (EditSpec) -> Unit, song: Song?, onSong: (Song?) -> Unit, running: JobState?,
    pickSong: () -> Unit, save: () -> Unit, extend: (String) -> Unit, result: (@Composable () -> Unit)? = null,
) {
    val full = spec.copy(music = song?.spec)
    val plan = remember(spec, info) { Timeline.plan(info.frames, info.fps, spec) }
    val out = Pipeline.outSize(info.w, info.h, spec)
    Column(Modifier.fillMaxSize().verticalScrollable().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (running?.kind == JobKind.EDIT) JobCard()
        result?.invoke()

        Preview(info, frames, spec)
        Text(buildString {
            append(Fmt.ltr("%.1f".format(java.util.Locale.US, plan.seconds))); append(" שנ׳ · "); append(Fmt.ltr("${out.w}×${out.h}")); append(" · "); append(Fmt.ltr("${plan.fps} fps"))
            if (!spec.gif) { append(" · בערך "); append(Fmt.ltr("%.1f MB".format(java.util.Locale.US, VideoEncoder.bitRate(out.w, out.h, plan.fps) * plan.seconds / 8 / 1e6))) }
        }, color = C.Sub, fontSize = 12.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        ChoiceChips(Quick.entries, null, { it?.he ?: "" }) { q -> q?.let { onSpec(it.set(spec)); if (it == Quick.RESET) onSong(null) } }

        Section(title = "חיתוך") { Trim(info, frames, spec, onSpec) }

        Section(title = "תנועה") {
            Segmented(Motion.entries, spec.motion, { it.he }) { onSpec(spec.copy(motion = it)) }
            Hint(when (spec.motion) {
                Motion.FORWARD -> "הסרטון רץ כמו שהוא."
                Motion.REVERSE -> "הסרטון רץ מהסוף להתחלה."
                Motion.BOOMERANG -> "קדימה ואחורה, בלי קפיצה."
                Motion.LOOP -> "הסוף נמס לתוך ההתחלה, אז אפשר לנגן שוב ושוב בלי לראות חיתוך."
            })
            Label("מהירות")
            Segmented(EditSpec.SPEEDS, spec.speed, { Fmt.ltr("×" + EditSpec.speedText(it)) }) { onSpec(spec.copy(speed = it)) }
            Label("כמה פעמים")
            Segmented(EditSpec.REPEATS, spec.repeat, { it.toString() }) { onSpec(spec.copy(repeat = it)) }
        }

        Section(title = "צורה") {
            ChoiceChips(Format.entries, spec.format, { it.he }) { onSpec(spec.copy(format = it)) }
            Hint(when (spec.format) {
                Format.ORIGINAL -> "אותו גודל ואותה צורה כמו המקור."
                Format.TALL_BLUR -> "מסך מלא לאורך, ${Fmt.ltr("1080×1920")}: הגודל שטיקטוק, רילס ושורטס מבקשים. הסרטון באמצע, ומאחוריו עותק מטושטש שלו."
                Format.TALL_FILL -> "מסך מלא לאורך, ${Fmt.ltr("1080×1920")}. הסרטון ממלא הכול, והצדדים שלו נחתכים."
            })
            Label("סוג הקובץ")
            Segmented(listOf(false, true), spec.gif, { if (it) "GIF" else "סרטון" }) { onSpec(spec.copy(gif = it)) }
            if (spec.gif) Hint("GIF מתנגן לבד בכל מקום, אבל בלי צליל, קטן יותר ועם פחות צבעים.")
        }

        if (caps.any(info.w, info.h) && !spec.gif) Section(title = "שיפור התמונה") { Enhance(info, caps, spec, onSpec) }

        Section(title = "טקסט על הסרטון") { TextOptions(spec, onSpec) }

        if (!spec.gif) Section(title = "צליל") {
            if (info.sound) VolumeRow("הצליל של הסרטון", spec.sound) { onSpec(spec.copy(sound = it)) }
            if (song == null) {
                SoftButton("להוסיף שיר מהטלפון", Modifier.fillMaxWidth(), icon = Icons.Rounded.MusicNote, onClick = pickSong)
                Hint("רשתות חברתיות עלולות להשתיק סרטון עם שיר מוגן בזכויות יוצרים.")
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(song.spec.name, color = C.Text, fontSize = 14.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    CircleIcon(Icons.Rounded.Close, "הסרת השיר", size = 36.dp) { onSong(null) }
                }
                VolumeRow("עוצמת השיר", song.spec.volume) { onSong(song.copy(spec = song.spec.copy(volume = it))) }
                val max = song.seconds - plan.seconds.toFloat()
                if (max > 1f) {
                    Label("מאיפה השיר מתחיל: " + Fmt.ltr("%d:%02d".format(java.util.Locale.US, song.spec.startSec.toInt() / 60, song.spec.startSec.toInt() % 60)))
                    Slider(song.spec.startSec.coerceIn(0f, max), { onSong(song.copy(spec = song.spec.copy(startSec = it))) }, valueRange = 0f..max, colors = sliderColors())
                }
            }
        }

        val plain = full.isPlain(info.frames)
        PrimaryButton(if (spec.gif) "לשמור GIF" else "לשמור עותק ערוך", Modifier.fillMaxWidth(), icon = Icons.Rounded.Save,
            enabled = !plain && running == null, onClick = save)
        Hint(when {
            running != null -> "רצה עכשיו משימה אחרת: ${running.kind.he}. אפשר לשמור כשהיא תסתיים."
            plain -> "עוד לא שינית כלום."
            else -> "המקור נשאר בגלריה כמו שהוא."
        })

        Extend(info, extensions, whyNotExtend, prompt, running, extend)
        Spacer(Modifier.height(16.dp))
    }
}

@Composable private fun Hint(text: String) = Text(text, color = C.Sub, fontSize = 12.sp)
@Composable private fun Label(text: String) = Text(text, color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium)

@Composable
private fun sliderColors() = SliderDefaults.colors(thumbColor = C.Text, activeTrackColor = C.Text, inactiveTrackColor = C.veil(0x33),
    activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent)

@Composable
private fun VolumeRow(title: String, v: Float, onChange: (Float) -> Unit) {
    Label("$title: " + if (v < 0.005f) "כבוי" else Fmt.ltr("${(v * 100).roundToInt()}%"))
    Slider(v, onChange, colors = sliderColors())
}

/** Plays the edit from the small frames: cuts, order, speed, shape and text, without sound. */
@Composable
private fun Preview(info: VideoInfo, frames: List<ImageBitmap>, spec: EditSpec) {
    // In-between frames are not made for the preview, so it shows the same pace without them.
    val plan = remember(spec, info) {
        Timeline.plan(info.frames, info.fps, spec.copy(smooth = Smooth.OFF, speed = spec.speed * if (spec.smooth == Smooth.SLOW) 0.5f else 1f))
    }
    var k by remember(plan) { mutableIntStateOf(0) }
    if (LocalAnimations.current) LaunchedEffect(plan) {
        val t0 = withFrameMillis { it }
        while (true) withFrameMillis { t -> k = ((t - t0) * plan.fps / 1000 % plan.shots.size).toInt() }
    }
    val ratio = if (spec.tall) 9f / 16 else info.w / info.h.toFloat()
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.heightIn(max = 340.dp).aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1.05f).clip(RoundedCornerShape(18.dp))
            .background(Color.Black).border(1.dp, C.Stroke, RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
            val shot = plan.shots.getOrElse(k) { plan.shots[0] }
            val a = when (shot) { is Src -> shot.i; is Mix -> shot.a; else -> 0 }
            val base = frames.getOrNull(a); val over = (shot as? Mix)?.let { frames.getOrNull(it.b) }
            if (base != null) {
                if (spec.format == Format.TALL_BLUR) Image(base, null, Modifier.fillMaxSize().blur(24.dp).alpha(0.6f), contentScale = ContentScale.Crop)
                val scale = if (spec.format == Format.TALL_FILL) ContentScale.Crop else ContentScale.Fit
                Image(base, "תצוגה מקדימה", Modifier.fillMaxSize(), contentScale = scale)
                if (over != null) Image(over, null, Modifier.fillMaxSize().alpha((shot as Mix).w), contentScale = scale)
            } else Text("קורא את הסרטון…", color = Color(0xFFB5B5B5), fontSize = 13.sp)
            spec.text?.takeIf { it.text.isNotBlank() }?.let { PreviewText(it, maxWidth.value, maxHeight.value, spec.tall) }
        }
    }
}

@Composable
private fun BoxScope.PreviewText(t: TextSpec, w: Float, h: Float, tall: Boolean) {
    val size = with(LocalDensity.current) { (minOf(w, h) * t.size.share).dp.toSp() }
    val fill = if (t.look == TextLook.BLACK) Color.Black else Color.White
    val base = TextStyle(fontFamily = Rubik, fontWeight = FontWeight.Bold, fontSize = size, lineHeight = size * 1.2f, textAlign = TextAlign.Center, textDirection = TextDirection.ContentOrRtl)
    // The same edges the saved file uses.
    val pad = when (t.pos) {
        TextPos.TOP -> PaddingValues(top = TextOverlay.top(1000, 0, t.pos, tall).let { (it / 1000f * h).dp })
        TextPos.BOTTOM -> PaddingValues(bottom = (h - TextOverlay.top(1000, 0, t.pos, tall) / 1000f * h).dp)
        TextPos.MIDDLE -> PaddingValues(0.dp)
    }
    Box(Modifier.align(when (t.pos) { TextPos.TOP -> Alignment.TopCenter; TextPos.MIDDLE -> Alignment.Center; TextPos.BOTTOM -> Alignment.BottomCenter })
        .padding(pad).widthIn(max = (w * 0.86f).dp), contentAlignment = Alignment.Center) {
        if (t.look == TextLook.BOX) Text(t.text, style = base.copy(color = fill), modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xBE000000)).padding(horizontal = 6.dp))
        else {
            val px = with(LocalDensity.current) { size.toPx() * 0.14f }
            Text(t.text, style = base.copy(color = if (t.look == TextLook.WHITE) Color.Black else Color.White, drawStyle = Stroke(px, join = StrokeJoin.Round)))
            Text(t.text, style = base.copy(color = fill))
        }
    }
}

/** A strip of the video with two handles. Time runs left to right, as in every video app. */
@Composable
private fun Trim(info: VideoInfo, frames: List<ImageBitmap>, spec: EditSpec, onSpec: (EditSpec) -> Unit) {
    val last = info.frames - 1
    val r = Timeline.range(info.frames, spec)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(44.dp).clip(RoundedCornerShape(10.dp)).background(C.Sink)) {
                for (n in 0 until STRIP) {
                    val i = if (STRIP == 1) 0 else n * last / (STRIP - 1)
                    val f = frames.getOrNull(i)
                    if (f == null) Spacer(Modifier.weight(1f))
                    else Image(f, null, Modifier.weight(1f).fillMaxHeight().alpha(if (i in r) 1f else 0.25f), contentScale = ContentScale.Crop)
                }
            }
            if (last > 0) RangeSlider(r.first.toFloat()..r.last.toFloat(), { v ->
                val a = v.start.roundToInt(); val b = v.endInclusive.roundToInt()
                // At least a quarter of a second stays.
                val min = minOf(last, info.fps / 4)
                if (b - a >= min) onSpec(spec.copy(start = a, end = if (b == last) Int.MAX_VALUE else b))
            }, valueRange = 0f..last.toFloat(), colors = sliderColors())
        }
    }
    fun s(i: Int) = "%.1f".format(java.util.Locale.US, i / info.fps.toDouble())
    Hint(if (r.first == 0 && r.last == last) "כל הסרטון. גוררים את הקצוות כדי לקצר." else "נשאר מ-${Fmt.ltr(s(r.first))} עד ${Fmt.ltr(s(r.last + 1))} שניות.")
}

private const val STRIP = 8

@Composable
private fun Enhance(info: VideoInfo, caps: PostCaps, spec: EditSpec, onSpec: (EditSpec) -> Unit) {
    if (caps.canSmooth(info.w, info.h)) {
        Label("תנועה חלקה")
        ChoiceChips(Smooth.entries, spec.smooth, { it.he }) { onSpec(spec.copy(smooth = it)) }
        Hint(when (spec.smooth) {
            Smooth.OFF -> "המודל יכול לצייר פריימים חדשים בין הקיימים."
            Smooth.DOUBLE -> "פי 2 פריימים, ${Fmt.ltr("${info.fps * 2} fps")}: אותו אורך, תנועה חלקה יותר."
            Smooth.SLOW -> "הסרטון ארוך פי 2 ואיטי, בלי קפיצות. בתנועה מהירה מאוד יכולים להופיע מריחות."
        })
    }
    val factors = listOf(1) + caps.upscale.sorted().filter { Upscale.allowed(info.w, info.h, it) }
    if (factors.size > 1) {
        Label("הגדלה וחידוד")
        Segmented(factors, spec.upscale, { if (it == 1) "בלי" else Fmt.ltr("×$it") }) { onSpec(spec.copy(upscale = it)) }
        if (spec.upscale > 1) {
            Label("עוצמת החידוד: " + Fmt.ltr("${(spec.strength * 100).roundToInt()}%"))
            Slider(spec.strength, { onSpec(spec.copy(strength = it)) }, valueRange = 0.2f..1f, colors = sliderColors())
            Hint("חזק מדי יכול להבהב ולתת מראה פלסטי. ${Fmt.ltr("70%")} זו נקודת התחלה טובה.")
        }
    } else if (caps.upscale.isNotEmpty()) Hint("הסרטון הזה כבר גדול, אז אין צורך להגדיל אותו.")
}

@Composable
private fun TextOptions(spec: EditSpec, onSpec: (EditSpec) -> Unit) {
    val t = spec.text ?: TextSpec("")
    fun set(n: TextSpec) = onSpec(spec.copy(text = if (n.text.isEmpty()) null else n))
    OutlinedTextField(t.text, { set(t.copy(text = it.take(120))) }, Modifier.fillMaxWidth(), maxLines = 3,
        placeholder = { Text("מה לכתוב?", color = C.Faint) }, textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
        colors = fieldColors(), shape = RoundedCornerShape(16.dp))
    if (t.text.isNotEmpty()) {
        Label("איפה"); Segmented(TextPos.entries, t.pos, { it.he }) { set(t.copy(pos = it)) }
        Label("גודל"); Segmented(TextSize.entries, t.size, { it.he }) { set(t.copy(size = it)) }
        Label("סגנון"); Segmented(TextLook.entries, t.look, { it.he }) { set(t.copy(look = it)) }
    }
}

/** Two more seconds, made from the video's last picture. */
@Composable
private fun Extend(info: VideoInfo, extensions: Int, whyNot: String?, prompt: String?, running: JobState?, extend: (String) -> Unit) {
    var text by remember(prompt) { mutableStateOf(prompt ?: "") }
    Section(title = "להמשיך את הסרטון") {
        if (whyNot != null) { Hint(whyNot); return@Section }
        Hint("המודל ממשיך מהתמונה האחרונה עוד 2 שניות, ושני החלקים מתחברים לסרטון אחד. המשך ${extensions + 1} מתוך ${JoinedSource.MAX_EXTENSIONS}." +
            if (info.w != info.h) " התוצאה תהיה ריבועית, כי זו הצורה היחידה שהמודל יודע לעשות." else "")
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("מה קורה עכשיו? (באנגלית)", color = C.Faint) },
            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrLtr), colors = fieldColors(), shape = RoundedCornerShape(16.dp))
        if (Txt.hasHebrew(text)) Hint("יש בטקסט עברית, והמודל מבין רק אנגלית.")
        SoftButton("ליצור המשך", Modifier.fillMaxWidth(), icon = Icons.Rounded.AutoAwesome, enabled = running == null && text.isNotBlank()) { extend(text.trim()) }
    }
}

@Composable
private fun ResultSection(ctx: Context, f: File) {
    Section(title = "העותק הערוך מוכן") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.pressable { openVideo(ctx, f) }) { Thumb(f, 64.dp) }
            Spacer(Modifier.weight(1f))
            CircleIcon(Icons.Rounded.PlayArrow, "ניגון") { openVideo(ctx, f) }
            CircleIcon(Icons.Rounded.Download, "שמירה בגלריה של הטלפון") { saveToGallery(ctx, f) }
            CircleIcon(Icons.Rounded.Share, "שיתוף") { shareVideo(ctx, f) }
            if (!VideoLibrary.isImage(f)) CircleIcon(Icons.Rounded.Edit, "להמשיך לערוך את העותק") {
                val m = VideoLibrary.readMeta(f)
                Editor.open = VideoLibrary.Item(f, m?.prompt, m?.model, false, f.lastModified(), f.length())
            }
        }
    }
}
