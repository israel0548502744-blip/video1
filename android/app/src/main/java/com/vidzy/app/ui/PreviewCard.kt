package com.vidzy.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.JobState
import com.vidzy.app.Jobs
import com.vidzy.app.engine.LivePreview
import kotlinx.coroutines.delay

/** The top of the progress card: the live preview once there is one, else [ring] (the progress ring). */
@Composable
fun PreviewOrRing(s: JobState, ring: @Composable () -> Unit) {
    val clip = LivePreview.clip
    if (clip == null || clip.frames.isEmpty()) { ring(); return }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val animate = LocalAnimations.current && clip.frames.size > 1
        var at by remember(clip) { mutableIntStateOf(0) }
        if (animate) LaunchedEffect(clip) { while (true) { delay(FRAME_MS); at = (at + 1) % clip.frames.size } }
        val f = clip.frames[at.coerceIn(clip.frames.indices)]
        val shape = RoundedCornerShape(18.dp)
        // Fixed height, width from the picture: a tall video does not push the steps off the screen.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Image(f.asImageBitmap(), "תצוגה חיה של מה שנוצר עכשיו",
                Modifier.height(210.dp).aspectRatio(f.width.toFloat() / f.height, matchHeightConstraintsFirst = true)
                    .clip(shape).border(1.dp, C.Stroke, shape), contentScale = ContentScale.Fit)
        }
        Text(Txt.bidi(clip.caption), color = C.Sub, fontSize = 12.sp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${(s.fraction * 100).toInt()}%", color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            GlowBar(s.fraction, Modifier.weight(1f))
            ElapsedText(s.startedAt)
        }
    }
}

/** Asks whether to stop a run whose previews look like noise. Nothing stops without a tap. */
@Composable
fun NoiseWarning() {
    if (!LivePreview.noise) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Text).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("נראה שיוצא רעש ולא סרטון", color = C.OnPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text("בשתי התצוגות האחרונות אין תמונה ברורה. אפשר לעצור עכשיו ולחסוך זמן וסוללה, או לתת לזה להמשיך.",
            color = C.OnPrimary, fontSize = 13.sp)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SoftButton("לעצור", Modifier.weight(1f), icon = Icons.Rounded.Close) { Jobs.cancel("נעצר אחרי שהתצוגה החיה הראתה רעש") }
        SoftButton("להמשיך", Modifier.weight(1f), icon = Icons.Rounded.PlayArrow) { LivePreview.goOn() }
    }
}

/** About 8 pictures a second: slow enough to look at, fast enough to see the movement. */
private const val FRAME_MS = 125L
