package com.vidzy.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.JobKind
import com.vidzy.app.Jobs
import com.vidzy.app.Nav
import com.vidzy.app.Tab

private val tabIcons: Map<Tab, ImageVector> = mapOf(
    Tab.CREATE to Icons.Rounded.Movie, Tab.LONG to Icons.Rounded.AutoStories, Tab.VIDEOS to Icons.Rounded.VideoLibrary, Tab.MODELS to Icons.Rounded.Memory,
    Tab.TOOLS to Icons.Rounded.Handyman, Tab.BENCH to Icons.Rounded.Speed, Tab.REPORTS to Icons.Rounded.BugReport,
)

/** Background, the current tab, a message banner and the bottom bar. */
@Composable
fun AppRoot() {
    Box(Modifier.fillMaxSize().background(C.Bg)) {
        SpaceBackground(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            // In its own row above the screen (not drawn over it), so it never covers a title.
            Jobs.message?.let { MessageBanner(it, Modifier) }
            Box(Modifier.weight(1f)) {
                // LAB: the model lab covers the tab it was opened from; the bottom bar closes it.
                if (com.vidzy.app.lab.LabNav.page != null) LabScreen()
                else AnimatedContent(Nav.tab, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "tab") { t ->
                    when (t) {
                        Tab.CREATE -> CreateScreen()
                        Tab.LONG -> LongScreen()
                        Tab.VIDEOS -> VideosScreen()
                        Tab.MODELS -> ModelsScreen()
                        Tab.TOOLS -> ToolsScreen()
                        Tab.BENCH -> BenchScreen()
                        Tab.REPORTS -> ReportsScreen()
                    }
                }
            }
            BottomBar()
        }
        if (Jobs.active?.kind == JobKind.BENCHMARK) BenchStopOverlay()
        KeepScreenOn(Jobs.active?.kind == JobKind.BENCHMARK || Jobs.active?.kind == JobKind.GENERATE || Jobs.active?.kind == JobKind.LONG)
    }
}

/**
 * While a benchmark runs, the whole screen is a stop button: a touch anywhere, Back, or leaving
 * the app (MainActivity.onStop) stops it. The measurement must never trap the user.
 */
@Composable
private fun BenchStopOverlay() {
    val s = Jobs.active ?: return
    androidx.activity.compose.BackHandler { Jobs.cancel("עצרת את המדידה (חזרה)") }
    Box(Modifier.fillMaxSize().background(C.veil(0)).pressable { Jobs.cancel("עצרת את המדידה בנגיעה במסך") }, contentAlignment = Alignment.BottomCenter) {
        Row(Modifier.padding(16.dp).padding(bottom = 80.dp).fillMaxWidth().clip(CircleShape).background(C.Text)
            .padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("מדידה רצה (${s.index + 1}/${s.count}) · נגיעה בכל מקום עוצרת", color = C.OnPrimary, fontSize = 14.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.Close, null, tint = C.OnPrimary, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun MessageBanner(text: String, modifier: Modifier) {
    Row(modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().glass(RoundedCornerShape(18.dp), strong = true).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = C.Text, fontSize = 14.sp, modifier = Modifier.weight(1f).heightIn(max = 160.dp).verticalScroll(rememberScrollState()))
        Icon(Icons.Rounded.Close, "סגירה", tint = C.Sub, modifier = Modifier.size(22.dp).pressable { Jobs.message = null })
    }
}

@Composable
private fun BottomBar() {
    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth().height(64.dp)
        .glass(CircleShape, strong = true).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (t in Tab.BAR) {
            val on = t == Nav.tab.barTab
            Column(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                .background(if (on) C.Text else C.veil(0))
                .pressable { Nav.go(t) }
                .semantics { role = Role.Tab; selected = on },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(tabIcons.getValue(t), null, tint = if (on) C.OnPrimary else C.Sub, modifier = Modifier.size(22.dp))
                Text(t.he, color = if (on) C.OnPrimary else C.Sub, fontSize = 11.sp,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

/** Shared progress card for whatever job is running, shown on the screen that started it. */
@Composable
fun JobCard(modifier: Modifier = Modifier) {
    val s = Jobs.active ?: return
    Section(modifier, title = s.kind.he) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProgressRing(s.fraction, Modifier.size(64.dp), stroke = 6.dp) {
                Text("${(s.fraction * 100).toInt()}%", color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                if (s.count > 1) Text("ריצה ${s.index + 1} מתוך ${s.count}", color = C.Sub, fontSize = 12.sp)
                Text(s.detail.ifBlank { s.step }, color = C.Text, fontSize = 14.sp, maxLines = 2)
                ElapsedText(s.startedAt)
                if (s.kind == JobKind.DOWNLOAD || s.kind == JobKind.IMPORT) EtaText(s)
                if (s.kind == JobKind.GENERATE) RemainingText(s)
            }
        }
        if (s.kind == JobKind.GENERATE || s.kind == JobKind.BENCHMARK) {
            if (s.cooling) CoolingNote()
            HeatChip()
        }
        Spacer(Modifier.height(10.dp))
        SoftButton("ביטול", Modifier.fillMaxWidth(), icon = Icons.Rounded.Close) { Jobs.cancel() }
    }
}

@Composable
fun ElapsedText(since: Long) {
    val now = rememberNow()
    Text("זמן: " + Fmt.ms((now - since).coerceAtLeast(0)), color = C.Faint, fontSize = 12.sp)
}

@Composable
fun rememberNow(periodMs: Long = 1000): Long {
    val state = androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) { kotlinx.coroutines.delay(periodMs); value = System.currentTimeMillis() }
    }
    return state.value
}

/** Standard screen frame: title, then scrolling content with room for the bottom bar. */
@Composable
fun Screen(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {},
           content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopBar(title, onBack, actions)
        Column(Modifier.fillMaxSize().verticalScrollable().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            content()
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun Modifier.verticalScrollable(): Modifier =
    this.verticalScroll(androidx.compose.foundation.rememberScrollState())
