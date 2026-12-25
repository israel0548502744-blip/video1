package com.vidzy.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.R
import kotlin.math.sin

/**
 * Sculpzy's design language (glass cards, pill buttons, glowing progress ring, soft drifting
 * light in the background) in black and white only: every color here is a gray level.
 * [C.dark] = white on black (the default); off = black on white.
 */
object C {
    var dark by mutableStateOf(true)
    private fun pick(d: Long, l: Long) = Color(if (dark) d else l)

    val Bg get() = pick(0xFF000000, 0xFFFFFFFF)
    val BgMid get() = pick(0xFF0D0D0D, 0xFFF7F7F7)
    val BgLow get() = pick(0xFF050505, 0xFFEFEFEF)

    val Card get() = pick(0xFF111111, 0xFFFFFFFF)
    val CardHigh get() = pick(0xFF1C1C1C, 0xFFF0F0F0)
    val Stroke get() = pick(0x29FFFFFF, 0x24000000)
    val GlassTop get() = pick(0x1AFFFFFF, 0xFFFFFFFF)
    val GlassBottom get() = pick(0x08FFFFFF, 0xF2FFFFFF)

    /** Main text, and the "accent": in black and white the strongest tone is the accent. */
    val Text get() = pick(0xFFFFFFFF, 0xFF000000)
    val Sub get() = pick(0xFFB5B5B5, 0xFF4D4D4D)
    /** Hint text. At least 4.5:1 against the background, for small text (WCAG AA). */
    val Faint get() = pick(0xFF808080, 0xFF707070)
    /** Ink on the primary (inverted) button. */
    val OnPrimary get() = pick(0xFF000000, 0xFFFFFFFF)

    fun veil(alpha: Int) = if (dark) Color(255, 255, 255, alpha) else Color(0, 0, 0, (alpha * 0.75f).toInt())
    val Sink get() = pick(0x33000000, 0x14000000)

    /** The primary action: a solid inverted pill (white on black, black on white) with a soft sheen. */
    val Primary get() = if (dark) Brush.horizontalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFDADADA), Color(0xFFFFFFFF)))
        else Brush.horizontalGradient(listOf(Color(0xFF000000), Color(0xFF2E2E2E), Color(0xFF000000)))
    val Accent get() = if (dark) Brush.linearGradient(listOf(Color(0xFF5A5A5A), Color(0xFF2A2A2A)))
        else Brush.linearGradient(listOf(Color(0xFF3A3A3A), Color(0xFF000000)))
    val Title get() = if (dark) Brush.horizontalGradient(listOf(Color(0xFFFFFFFF), Color(0xFF9A9A9A), Color(0xFFFFFFFF)))
        else Brush.horizontalGradient(listOf(Color(0xFF000000), Color(0xFF5C5C5C), Color(0xFF000000)))
    val GlassFill get() = Brush.verticalGradient(listOf(GlassTop, GlassBottom))
    val GlassEdge get() = if (dark) Brush.verticalGradient(listOf(Color(0x40FFFFFF), Color(0x0AFFFFFF)))
        else Brush.verticalGradient(listOf(Color(0x24000000), Color(0x14000000)))
}

@OptIn(ExperimentalTextApi::class)
private fun rubik(weight: Int) = Font(R.font.rubik, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

val Rubik = FontFamily(rubik(400), rubik(500), rubik(600), rubik(700), rubik(800))

/** Screenshot tests turn animations off so frames are deterministic. */
val LocalAnimations = staticCompositionLocalOf { true }

@Composable
fun VidzyTheme(dark: Boolean = true, animations: Boolean = true, content: @Composable () -> Unit) {
    C.dark = dark
    val base = TextStyle(fontFamily = Rubik, color = C.Text)
    val scheme = if (dark) darkColorScheme(
        primary = C.Text, secondary = C.Sub, tertiary = C.Sub, background = C.Bg, surface = C.Card,
        onSurface = C.Text, onBackground = C.Text, surfaceVariant = C.CardHigh, outline = C.Stroke,
        surfaceContainer = C.CardHigh, onPrimary = C.OnPrimary,
    ) else lightColorScheme(
        primary = C.Text, secondary = C.Sub, tertiary = C.Sub, background = C.Bg, surface = C.Card,
        onSurface = C.Text, onBackground = C.Text, surfaceVariant = C.CardHigh, outline = C.Stroke,
        surfaceContainer = C.CardHigh, onPrimary = C.OnPrimary,
    )
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography().let { t ->
            Typography(
                displayLarge = t.displayLarge.merge(base), headlineLarge = t.headlineLarge.merge(base),
                headlineMedium = t.headlineMedium.merge(base), titleLarge = t.titleLarge.merge(base),
                titleMedium = t.titleMedium.merge(base), bodyLarge = t.bodyLarge.merge(base),
                bodyMedium = t.bodyMedium.merge(base), bodySmall = t.bodySmall.merge(base),
                labelLarge = t.labelLarge.merge(base), labelMedium = t.labelMedium.merge(base),
                labelSmall = t.labelSmall.merge(base),
            )
        },
    ) {
        // The app is Hebrew: laid out right-to-left whatever the phone language.
        CompositionLocalProvider(
            LocalLayoutDirection provides LayoutDirection.Rtl,
            LocalAnimations provides animations,
            content = content,
        )
    }
}

/** Black ground with slowly drifting soft white light (Sculpzy's nebula, without the color). */
@Composable
fun SpaceBackground(modifier: Modifier = Modifier) {
    val animate = LocalAnimations.current
    val t = if (animate) {
        val inf = rememberInfiniteTransition(label = "space")
        inf.animateFloat(0f, 1f, infiniteRepeatable(tween(16000, easing = LinearEasing)), label = "t").value
    } else 0.3f
    Canvas(modifier.fillMaxSize()) {
        drawRect(Brush.verticalGradient(listOf(C.BgMid, C.Bg, C.BgLow)))
        val w = size.width; val h = size.height
        val phase = t * 6.2832f
        val glow = if (C.dark) 1f else 0.5f
        val tint = if (C.dark) Color.White else Color.Black
        fun light(a: Float, cx: Float, cy: Float, r: Float) {
            val c = Offset(cx, cy)
            drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = a * glow), Color.Transparent), center = c, radius = r),
                radius = r, center = c)
        }
        light(0.10f, w * (0.15f + 0.05f * sin(phase)), h * 0.12f, w * 0.9f)
        light(0.07f, w * 0.95f, h * (0.55f + 0.04f * sin(phase + 2f)), w * 0.75f)
        light(0.05f, w * 0.1f, h * 0.9f, w * 0.8f)
    }
}

/** Frosted-glass surface. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(24.dp), strong: Boolean = false): Modifier =
    this.clip(shape)
        .background(if (strong) (if (C.dark) Brush.verticalGradient(listOf(Color(0x24FFFFFF), Color(0x0FFFFFFF))) else SolidColor(Color(0xF7FFFFFF))) else C.GlassFill)
        .border(1.dp, C.GlassEdge, shape)

/** Fades and slides content in once, staggered by [index]. */
@Composable
fun Modifier.enter(index: Int = 0): Modifier {
    if (!LocalAnimations.current) return this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(60L * index)
        progress.animateTo(1f, tween(480, easing = FastOutSlowInEasing))
    }
    return this.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 28.dp.toPx()
    }
}

/** Slight shrink while pressed, for anything clickable. */
@Composable
fun Modifier.pressable(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.96f else 1f, tween(120), label = "press")
    return this.scale(s).clickable(source, indication = null, enabled = enabled, onClick = onClick)
}

@Composable
fun GradientText(text: String, size: TextUnit, modifier: Modifier = Modifier, brush: Brush = C.Title,
                 weight: FontWeight = FontWeight.ExtraBold) {
    Text(text, modifier = modifier, style = TextStyle(brush = brush, fontSize = size, fontWeight = weight,
        fontFamily = Rubik, letterSpacing = (-0.5).sp))
}

@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (onBack != null) CircleIcon(Icons.AutoMirrored.Rounded.ArrowBack, "חזרה", onClick = onBack)
        Text(title, color = C.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1)
        actions()
    }
}

@Composable
fun CircleIcon(icon: ImageVector, label: String, size: Dp = 42.dp, tint: Color = C.Text, onClick: () -> Unit) {
    // The touch area is at least 48dp even when the circle is drawn smaller.
    Box(Modifier.minimumInteractiveComponentSize().pressable(onClick = onClick).semantics { role = Role.Button },
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(size).glass(CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = tint, modifier = Modifier.size(size * 0.5f))
        }
    }
}

@Composable
fun Section(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().glass().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (title != null) Text(title, color = C.Text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        content()
    }
}

/** Pill-shaped primary action: inverted (white pill, black text) with a glow and a light sweep. */
@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val animate = LocalAnimations.current && enabled
    val sweep = if (animate) {
        val inf = rememberInfiniteTransition(label = "sweep")
        inf.animateFloat(-0.4f, 1.4f, infiniteRepeatable(tween(2600, delayMillis = 900, easing = LinearEasing)), label = "x").value
    } else -1f
    Box(
        modifier.height(58.dp)
            .shadow(if (enabled) 18.dp else 0.dp, CircleShape, ambientColor = C.Text, spotColor = C.Text)
            .clip(CircleShape).background(C.Primary)
            .drawWithContent {
                drawContent()
                if (sweep > -0.5f) {
                    val x = size.width * sweep
                    val sheen = if (C.dark) Color(0x33000000) else Color(0x44FFFFFF)
                    drawRect(Brush.linearGradient(listOf(Color.Transparent, sheen, Color.Transparent),
                        start = Offset(x - 120f, 0f), end = Offset(x + 120f, size.height)))
                }
            }
            .alpha(if (enabled) 1f else 0.4f)
            .pressable(enabled, onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 22.dp)) {
            if (icon != null) { Icon(icon, null, tint = C.OnPrimary, modifier = Modifier.size(21.dp)); Spacer(Modifier.width(8.dp)) }
            Text(text, color = C.OnPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1)
        }
    }
}

/** Secondary glass pill button. */
@Composable
fun SoftButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier.height(52.dp).glass(CircleShape, strong = true).alpha(if (enabled) 1f else 0.4f)
            .pressable(enabled, onClick).padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = C.Text, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, color = C.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1)
    }
}

/** One capsule of choices; with more than [perRow] options they wrap into several capsules, so labels stay readable. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, perRow: Int = options.size.coerceAtLeast(1), onSelect: (T) -> Unit) {
    if (options.size > perRow) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in options.chunked(perRow)) Segmented(row, selected, label, row.size, onSelect)
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().clip(CircleShape).background(C.Sink).border(1.dp, C.Stroke, CircleShape).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Four or more: smaller letters, and a long name ("Neodragon") gets more room than a short one.
        val many = options.size > 3
        for (o in options) {
            val sel = o == selected
            val textColor by animateColorAsState(if (sel) C.OnPrimary else C.Sub, label = "seg")
            Box(
                Modifier.weight(if (many) label(o).length.coerceIn(6, 12).toFloat() else 1f).height(40.dp).clip(CircleShape)
                    .then(if (sel) Modifier.background(C.Text) else Modifier)
                    .selectable(sel, role = Role.Tab) { onSelect(o) },
                contentAlignment = Alignment.Center,
            ) {
                Text(label(o), color = textColor, fontSize = if (many) 12.sp else 13.sp,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = if (many) 2.dp else 4.dp))
            }
        }
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    // The whole row toggles (a bigger target, and TalkBack reads the title with the switch).
    Row(Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) Text(subtitle, color = C.Sub, fontSize = 12.sp)
        }
        Switch(
            checked = checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(checkedTrackColor = C.Text, checkedThumbColor = C.Bg,
                checkedBorderColor = C.Text, uncheckedTrackColor = C.veil(0x22),
                uncheckedThumbColor = C.Sub, uncheckedBorderColor = C.Stroke),
        )
    }
}

enum class StepState { DONE, ACTIVE, PENDING }

@Composable
fun StepRow(label: String, state: StepState, extra: String? = null) {
    val pulse = if (state == StepState.ACTIVE && LocalAnimations.current) {
        rememberInfiniteTransition(label = "pulse").animateFloat(0.5f, 1f,
            infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "p").value
    } else 1f
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        when (state) {
            StepState.DONE -> Icon(Icons.Rounded.CheckCircle, null, tint = C.Text, modifier = Modifier.size(20.dp))
            StepState.ACTIVE -> Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(18.dp).alpha(0.3f * pulse).clip(CircleShape).background(C.Text))
                Box(Modifier.size(9.dp).clip(CircleShape).background(C.Text))
            }
            StepState.PENDING -> Icon(Icons.Rounded.RadioButtonUnchecked, null, tint = C.Faint, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        // The detail (step counter, a heat pause message) goes on its own line under the name, so a
        // long message never squeezes the step name into a narrow wrapped column.
        Column(Modifier.weight(1f)) {
            Text(label, color = when (state) { StepState.DONE -> C.Sub; StepState.ACTIVE -> C.Text; else -> C.Faint },
                fontSize = 14.sp, fontWeight = if (state == StepState.ACTIVE) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
            if (extra != null) Text(extra, color = C.Sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Progress ring with a soft glow underneath, in white-to-gray. */
@Composable
fun ProgressRing(progress: Float, modifier: Modifier = Modifier, stroke: Dp = 10.dp, content: @Composable () -> Unit) {
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), tween(500), label = "ring")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val sw = stroke.toPx()
            val d = size.minDimension - sw * 2
            val tl = Offset((size.width - d) / 2, (size.height - d) / 2)
            val ring = Brush.sweepGradient(listOf(C.Faint, C.Text, C.Sub, C.Text, C.Faint))
            drawArc(C.veil(0x1F), 0f, 360f, false, tl, Size(d, d), style = Stroke(sw))
            drawArc(ring, -90f, 360f * p, false, tl, Size(d, d), alpha = 0.2f, style = Stroke(sw * 2.6f, cap = StrokeCap.Round))
            drawArc(ring, -90f, 360f * p, false, tl, Size(d, d), style = Stroke(sw, cap = StrokeCap.Round))
        }
        content()
    }
}

/** Small pill label. [strong] inverts it (used for errors and "active" marks, instead of color). */
@Composable
fun Chip(text: String, strong: Boolean = false) {
    Text(text, color = if (strong) C.OnPrimary else C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.clip(CircleShape).background(if (strong) C.Text else C.veil(0x1A))
            .border(1.dp, C.Stroke, CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp))
}

/** Rounded square with an icon (feature/menu tiles). */
@Composable
fun IconTile(icon: ImageVector, size: Dp = 48.dp, inverted: Boolean = false) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 3.2f))
        .background(if (inverted) SolidColor(C.Text) else C.Accent).border(1.dp, C.Stroke, RoundedCornerShape(size / 3.2f)),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (inverted) C.OnPrimary else Color.White, modifier = Modifier.size(size * 0.5f))
    }
}

/** Thin progress bar. */
@Composable
fun GlowBar(progress: Float, modifier: Modifier = Modifier) {
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), tween(400), label = "bar")
    Box(modifier.height(6.dp).clip(CircleShape).background(C.veil(0x22))) {
        Box(Modifier.fillMaxWidth(p).height(6.dp).clip(CircleShape).background(C.Text))
    }
}

/** Scrollable row of pills for quick choices. */
@Composable
fun <T> ChoiceChips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (o in options) {
            val on = o == selected
            Text(label(o), color = if (on) C.OnPrimary else C.Sub, fontSize = 14.sp,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                modifier = Modifier.clip(CircleShape)
                    .background(if (on) SolidColor(C.Text) else SolidColor(C.veil(0x14)))
                    .border(1.dp, if (on) SolidColor(C.Text) else C.GlassEdge, CircleShape)
                    .pressable { onSelect(o) }
                    .semantics { this.selected = on; role = Role.RadioButton }
                    .padding(horizontal = 14.dp, vertical = 9.dp))
        }
    }
}

/** One row of a settings-style list: icon tile, title, optional detail and badge, chevron. */
@Composable
fun NavRow(icon: ImageVector, title: String, detail: String? = null, badge: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).pressable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(icon, 38.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (detail != null) Text(detail, color = C.Sub, fontSize = 12.sp, maxLines = 2)
        }
        if (badge != null) { Chip(badge, strong = true); Spacer(Modifier.width(6.dp)) }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = C.Faint, modifier = Modifier.size(22.dp))
    }
}

/** Thin divider between rows inside a [Section]. */
@Composable
fun RowDivider() = Box(Modifier.fillMaxWidth().height(1.dp).background(C.veil(0x12)))

/** Left-to-right monospace block for logs and numbers inside the right-to-left UI. */
@Composable
fun MonoBlock(text: String, modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(text, color = C.Sub, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 14.sp,
                modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Sink).padding(10.dp))
        }
    }
}
