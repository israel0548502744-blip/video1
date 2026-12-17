package com.vidzy.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.BenchTarget
import com.vidzy.app.JobKind
import com.vidzy.app.Jobs
import com.vidzy.app.Nav
import com.vidzy.app.Tab
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.Quality
import com.vidzy.app.log.Bench
import com.vidzy.app.log.Export
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Runs
import com.vidzy.app.log.Sensors
import com.vidzy.app.log.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun BenchScreen() {
    val ctx = LocalContext.current
    var target by rememberSaveable { mutableStateOf(BenchTarget.CANARY) }
    var count by rememberSaveable { mutableIntStateOf(3) }
    var cooldown by rememberSaveable { mutableIntStateOf(30) }
    var quality by rememberSaveable { mutableStateOf(Quality.DRAFT) }
    val tick = Runs.tick.intValue
    val runs by produceState(emptyList<RunRec>(), tick) { value = withContext(Dispatchers.IO) { Runs.all() } }
    val packReady = remember(Packs.tick.intValue, target) {
        when (target) {
            BenchTarget.CANARY -> true
            BenchTarget.NEODRAGON -> Packs.state(ctx, Packs.NEODRAGON) is Packs.State.Ready
            BenchTarget.WAN21 -> Packs.state(ctx, com.vidzy.app.engine.Models.WAN21.id) is Packs.State.Ready
        }
    }
    val busy = Jobs.active

    Screen("מדידת מהירות") {
        LiveStatus(Modifier.enter(0))

        if (busy?.kind == JobKind.BENCHMARK) JobCard()
        else {
            Section(Modifier.enter(1), title = "מה למדוד") {
                Segmented(BenchTarget.entries, target, { it.he }) { target = it }
                Spacer(Modifier.height(6.dp))
                Text(Txt.bidi(target.detail), color = C.Sub, fontSize = 12.sp)
                if (target != BenchTarget.CANARY) {
                    Spacer(Modifier.height(10.dp))
                    Segmented(Quality.entries, quality, { it.he }) { quality = it }
                    Spacer(Modifier.height(4.dp))
                    if (target == BenchTarget.WAN21) com.vidzy.app.engine.Models.WAN21.presets
                        .firstOrNull { it.id == if (quality == Quality.DRAFT) "draft" else "normal" }
                        ?.let { Text(Txt.bidi(it.detail), color = C.Sub, fontSize = 12.sp); Spacer(Modifier.height(4.dp)) }
                    Text("תיאור קבוע בכל ריצה: " + Fmt.ltr("\"${Jobs.BENCH_PROMPT}\", seed ${Jobs.BENCH_SEED}"), color = C.Faint, fontSize = 11.sp)
                    if (!packReady) {
                        Spacer(Modifier.height(8.dp))
                        NavRow(Icons.Rounded.Download, "המודל עוד לא מותקן", "הורדה במסך המודלים. את בדיקת ה-NPU אפשר למדוד כבר עכשיו.") { Nav.go(Tab.MODELS) }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("מספר ריצות", color = C.Sub, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChips(listOf(1, 3, 5), count, { "$it" }) { count = it }
                Spacer(Modifier.height(10.dp))
                Text("הפסקה בין ריצות", color = C.Sub, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChips(listOf(0, 30, 60, 120), cooldown, { if (it == 0) "בלי" else "$it ש'" }) { cooldown = it }
                Spacer(Modifier.height(6.dp))
                Text("הריצה הראשונה נמדדת \"קרה\" (טעינת המודל מאפס), השאר \"חמות\".", color = C.Faint, fontSize = 11.sp)
            }
            PrimaryButton("התחלת מדידה", Modifier.fillMaxWidth(), icon = Icons.Rounded.PlayArrow,
                enabled = busy == null && packReady) {
                Jobs.benchmark(ctx, target, count, quality, cooldown)
            }
            Text(when {
                busy != null -> "רצה עכשיו משימה אחרת: ${busy.kind.he}. אפשר למדוד כשהיא תסתיים."
                !packReady -> "קודם צריך להוריד את המודל, במסך המודלים."
                else -> "המסך יישאר דלוק עד סוף המדידה. יציאה מהאפליקציה או נגיעה במסך עוצרות אותה."
            }, color = C.Faint, fontSize = 11.sp)
        }

        val model = when (target) { BenchTarget.CANARY -> "canary"; BenchTarget.NEODRAGON -> "neodragon"; BenchTarget.WAN21 -> com.vidzy.app.engine.Models.WAN21.id }
        val mine = runs.filter { it.kind == "benchmark" && it.model == model }.sortedByDescending { it.start }
        if (mine.isEmpty()) Section(title = "תוצאות") { Text("עוד אין מדידות של ${target.he}.", color = C.Sub, fontSize = 13.sp) }
        else {
            Summary(mine)
            StageTable(mine.filter { it.status == Status.OK }.take(10))
            Section(title = "ריצות אחרונות") {
                mine.take(15).forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    RunLine(r) { Nav.go(Tab.REPORTS); Nav.openRun = r.id }
                }
            }
        }
        SoftButton("ייצוא כל המדידות ל-CSV", Modifier.fillMaxWidth(), icon = Icons.Rounded.TableChart, enabled = runs.isNotEmpty()) {
            runCatching { Export.share(ctx, Export.benchmarkCsv(ctx), "text/csv") }
                .onFailure { L.e("ui", "csv export failed", it); Jobs.message = "הייצוא נכשל. " + Txt.whyFailed(it) }
        }
    }
}

/** Heat, battery and free memory right now, refreshed every 2 seconds. */
@Composable
fun LiveStatus(modifier: Modifier = Modifier) {
    rememberNow(2000)
    val b = Sensors.battery()
    val th = Sensors.thermal()
    Section(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip("חום: " + Sensors.thermalName(th), strong = th >= 3)
            if (b.percent >= 0) Chip(Fmt.battery(b.percent, b.tempC, b.charging),
                strong = b.tempC >= com.vidzy.app.engine.ThermalGuard.PAUSE_BATTERY_CHARGING_C)
            Chip("פנוי ${Fmt.mb(Mem.availMb())}")
        }
        if (b.charging) {
            Spacer(Modifier.height(6.dp))
            Text(if (com.vidzy.app.engine.ThermalGuard.chargingWarning(b.tempC, true)) "הסוללה חמה בזמן טעינה. כדאי לנתק את המטען לפני מדידה."
                else "בזמן טעינה הטלפון חם יותר, והמדידה פחות מייצגת.", color = C.Faint, fontSize = 11.sp)
        }
    }
}

@Composable
private fun Summary(runs: List<RunRec>) {
    val ok = runs.filter { it.status == Status.OK }
    val cold = ok.filter { it.params["cold"] == true }.map { it.totalMs }
    val warm = ok.filter { it.params["cold"] != true }.map { it.totalMs }
    Section(title = "סיכום") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("חמה (חציון)", if (warm.isEmpty()) "—" else Fmt.ms(Bench.median(warm)), Modifier.weight(1f))
            Stat("קרה (חציון)", if (cold.isEmpty()) "—" else Fmt.ms(Bench.median(cold)), Modifier.weight(1f))
            Stat("הצליחו", "${ok.size}/${runs.size}", Modifier.weight(1f))
        }
        if (ok.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            InfoRow("שיא זיכרון (הגבוה ביותר)", Fmt.mb(ok.maxOf { it.peakRss }))
            InfoRow("הכי מהירה / הכי איטית", Fmt.ms(ok.minOf { it.totalMs }) + " / " + Fmt.ms(ok.maxOf { it.totalMs }))
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier.glass().padding(horizontal = 6.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = C.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        Text(label, color = C.Sub, fontSize = 11.sp, maxLines = 1)
    }
}

/** Median time of each stage over the successful runs, in pipeline order. */
@Composable
private fun StageTable(ok: List<RunRec>) {
    if (ok.isEmpty()) return
    val names = LinkedHashSet<String>().apply { ok.sortedBy { it.start }.forEach { r -> r.stages.forEach { add(it.name) } } }
    val total = ok.map { it.totalMs }.let(Bench::median).coerceAtLeast(1)
    Section(title = "זמן לפי שלב (חציון, ${ok.size} ריצות)") {
        for (n in names) {
            val xs = ok.mapNotNull { r -> r.stages.filter { it.name == n }.takeIf { it.isNotEmpty() }?.sumOf { it.ms } }
            val m = Bench.median(xs)
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(n, color = C.Sub, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
                Text(Fmt.ms(m), color = C.Text, fontSize = 12.sp)
            }
            GlowBar(m.toFloat() / total, Modifier.fillMaxWidth())
        }
    }
}

/** One run in a list: status, total time, heat and battery change. */
@Composable
fun RunLine(r: RunRec, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().pressable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(Fmt.date(r.start), color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                if (r.params["cold"] == true) Chip("קרה")
                r.params["series_index"]?.let { Text("#$it", color = C.Faint, fontSize = 11.sp) }
            }
            Text("${modelName(r.model)} · חום ${Fmt.range(r.thermalStart, r.thermalEnd)} · סוללה ${Fmt.range(r.batteryStart, r.batteryEnd, "%")} · ${Fmt.mb(r.peakRss)}",
                color = C.Sub, fontSize = 11.sp, maxLines = 1)
            if (r.status != Status.OK && r.error != null) Text(r.error, color = C.Sub, fontSize = 11.sp, maxLines = 2)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(Fmt.ms(r.totalMs), color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Chip(r.status.he, strong = r.status != Status.OK)
        }
    }
}
