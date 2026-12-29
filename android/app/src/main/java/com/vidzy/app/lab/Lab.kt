package com.vidzy.app.lab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.system.Os
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.Jobs
import com.vidzy.app.MainActivity
import com.vidzy.app.WorkService
import com.vidzy.app.engine.Backend
import com.vidzy.app.engine.ModelSpec
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.QnnNative
import com.vidzy.app.engine.ThermalGuard
import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.log.Device
import com.vidzy.app.log.L
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Sensors
import com.vidzy.app.log.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** Which lab page is open over the tabs; null = the lab is closed. */
object LabNav {
    sealed class Page {
        data object Home : Page()
        data object Models : Page()
        data class Result(val id: String) : Page()
    }
    var page by mutableStateOf<Page?>(null)
    fun open(p: Page = Page.Home) { L.i("ui", "lab ${p.javaClass.simpleName}"); page = p }
    fun close() { page = null }
    fun back() { page = if (page is Page.Home || page == null) null else Page.Home }
}

/** What is being filled in on the lab's first page. Kept here so moving between pages loses nothing. */
object LabForm {
    var prompt by mutableStateOf("")
    var seed by mutableStateOf(42L)
    var fast by mutableStateOf(true)
    var blind by mutableStateOf(false)
    var image by mutableStateOf<Bitmap?>(null)
    /** Models the user switched off for the next comparison; everything installed starts switched on. */
    var off by mutableStateOf(emptySet<String>())
}

/**
 * The model lab: one idea through several models, results side by side, the user's verdict on each
 * model. Runs go through the ordinary Jobs functions, so reports, heat guard, memory handling and
 * the Wan self-test are the same as from the create screen. All its state lives on the main thread.
 */
object Lab {
    var running by mutableStateOf<Comparison?>(null); internal set
    /** Said between two models, when no job is running ("cooling"). */
    var pause by mutableStateOf<String?>(null); private set
    var comparisons by mutableStateOf(emptyList<Comparison>()); internal set
    var notes by mutableStateOf(LabStore.ModelNotes()); internal set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val disk = Executors.newSingleThreadExecutor { Thread(it, "vidzy-lab").apply { isDaemon = true } }
    private var store: LabStore? = null
    private var queue: LabQueue? = null
    /** True only while the lab itself starts a job (see [refuse]). */
    private var starting = false

    fun load(ctx: Context): LabStore = store ?: LabStore(File(ctx.applicationContext.filesDir, "lab")).also {
        store = it
        comparisons = it.loadComparisons()
        notes = it.loadModels()
    }

    // ---- hooks for the rest of the app (each is one marked line there) ---------------------

    /** Jobs.launch and Jobs.deleteModel: nothing else may start between two models of a comparison. */
    fun refuse(): String? = if (running != null && !starting) "רצה עכשיו השוואה במעבדת המודלים. אפשר לעצור אותה שם או לחכות שתסתיים" else null

    /** CreateScreen: the models the user did not hide. Never empty, so the screen always has a model. */
    fun visible(ctx: Context, all: List<ModelSpec>): List<ModelSpec> {
        load(ctx)
        return all.filter { it.id !in notes.hidden }.ifEmpty { all }
    }

    /** WorkService: the notification's title while a comparison runs. */
    fun notificationTitle(): String? = running?.let { "השוואת מודלים (${(it.finished + 1).coerceAtMost(it.items.size)}/${it.items.size})" }

    // ---- models ----------------------------------------------------------------------------

    /** Why [e] can't run now, in Hebrew; null = it can. */
    fun whyNot(ctx: Context, e: LabEntry, hasImage: Boolean): String? = when {
        e.spec.backend == Backend.NPU && QnnNative.unsupportedChip(Device.chip(), android.os.Build.SOC_MODEL) != null -> "לא נתמך בטלפון הזה"
        Packs.state(ctx, e.spec.id) !is Packs.State.Ready -> "לא מותקן"
        e.runner.image == ImageUse.REQUIRED && !hasImage -> "צריך תמונה"
        else -> null
    }

    fun rate(ctx: Context, key: String, verdict: Verdict?, note: String) {
        val s = load(ctx)
        val r = Rating(verdict, note, System.currentTimeMillis())
        saveNotes(s, notes.copy(ratings = if (verdict == null && note.isBlank()) notes.ratings - key else notes.ratings + (key to r)))
    }

    fun setHidden(ctx: Context, id: String, hide: Boolean) {
        val s = load(ctx)
        saveNotes(s, notes.copy(hidden = if (hide) notes.hidden + id else notes.hidden - id))
        L.i("lab", "model $id ${if (hide) "hidden from" else "back on"} the create screen")
    }

    private fun saveNotes(s: LabStore, n: LabStore.ModelNotes) { notes = n; disk.execute { s.saveModels(n) } }

    /** What deleting the model's files frees, without the files another installed model still uses. */
    fun freed(ctx: Context, id: String): LabSummary.Freed = LabSummary.freed(
        Packs.dir(ctx, id).walkBottomUp().filter { it.isFile }
            .map { f -> f.length() to runCatching { Os.stat(f.path).st_nlink }.getOrDefault(1L) }.toList())

    // ---- comparisons -----------------------------------------------------------------------

    fun resultFile(ctx: Context, i: LabItem): File? = i.file?.let { File(VideoLibrary.dir(ctx), it) }?.takeIf { it.exists() }
    fun imageFile(ctx: Context, c: Comparison): File? = c.image?.let { load(ctx).file(it) }?.takeIf { it.exists() }
    fun byId(id: String): Comparison? = running?.takeIf { it.id == id } ?: comparisons.firstOrNull { it.id == id }

    fun start(ctx: Context, entries: List<LabEntry>, f: LabForm = LabForm): Comparison? {
        val s = load(ctx)
        val now = System.currentTimeMillis()
        val id = "c" + java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.US).format(java.util.Date(now))
        val image = f.image?.let { bmp ->
            // Kept as a file, so "run what didn't finish" works after the app was closed.
            runCatching { "$id.jpg".also { n -> s.file(n).apply { parentFile?.mkdirs() }.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) } } }
                .onFailure { L.e("lab", "could not keep the start image", it) }.getOrNull()
        }
        val c = Comparison(id, now, f.prompt.trim(), f.seed, f.fast, entries.map { LabItem(it.key) }, image, f.blind)
        return if (launch(ctx, c)) c else null
    }

    fun retry(ctx: Context, c: Comparison) { launch(ctx, c.retry()) }

    fun stop(reason: String = "ההשוואה נעצרה") {
        val q = queue ?: return
        q.stop()
        Jobs.cancel(reason)
    }

    fun skip() {
        val q = queue ?: return
        q.skip()
        Jobs.cancel("דילגת על המודל הזה")
    }

    fun pickWinner(ctx: Context, c: Comparison, key: String?) = replace(ctx, c.copy(winner = key))

    /** Ends the blind test without a winner. */
    fun reveal(ctx: Context, c: Comparison) = replace(ctx, c.copy(blind = false))

    /** Removes the comparison from the list. The videos and images stay in the app's gallery. */
    fun forget(ctx: Context, c: Comparison) {
        val s = load(ctx)
        c.image?.let { s.file(it).delete() }
        comparisons = comparisons.filter { it.id != c.id }
        save(s)
    }

    private fun replace(ctx: Context, c: Comparison) {
        val s = load(ctx)
        if (running?.id == c.id) running = c
        comparisons = if (comparisons.any { it.id == c.id }) comparisons.map { if (it.id == c.id) c else it } else listOf(c) + comparisons
        save(s)
    }

    private fun save(s: LabStore) {
        // Comparisons pushed off the end of the list take their start image with them.
        comparisons.drop(LabStore.KEEP).forEach { old -> old.image?.let { s.file(it).delete() } }
        comparisons = comparisons.take(LabStore.KEEP)
        val list = comparisons
        disk.execute { s.saveComparisons(list) }
    }

    private fun launch(ctx0: Context, c: Comparison): Boolean {
        val ctx = ctx0.applicationContext
        if (running != null || Jobs.busy) { Jobs.message = refuse() ?: "כבר רצה משימה אחרת. אפשר להתחיל השוואה כשהיא תסתיים"; return false }
        L.i("lab", "comparison ${c.id} start: ${c.items.filter { it.status == LabStatus.WAITING }.joinToString { it.key }}")
        running = c
        replace(ctx, c)
        // The user can pick a winner while the next model runs: keep that when the queue reports.
        val q = LabQueue(Host(ctx)) { n -> replace(ctx, byId(n.id)?.let { n.copy(winner = it.winner, blind = it.blind) } ?: n) }
        queue = q
        WorkService.hold()
        scope.launch {
            try { q.run(c) }
            catch (e: Throwable) { L.e("lab", "comparison ${c.id} broke off", e); Jobs.message = "ההשוואה נעצרה בגלל תקלה. הפרטים במסך דוחות" }
            finally {
                val end = byId(c.id) ?: c
                running = null; queue = null; pause = null
                WorkService.release(ctx)
                L.i("lab", "comparison ${c.id} end: ${end.items.joinToString { "${it.key}=${it.status.name}" }}")
                if (!WorkService.appVisible) notifyDone(ctx, end)
            }
        }
        return true
    }

    private class Host(private val ctx: Context) : LabHost {
        /** Every engine is closed when this returns, so the next model never starts while the last one is still being freed. */
        override suspend fun freeModels() = withContext(Dispatchers.Default) { Jobs.stopPrewarm("model comparison"); Jobs.closeIdle() }

        override suspend fun coolDown(giveUp: () -> Boolean): Boolean {
            var r = Sensors.reading()
            if (ThermalGuard.decide(r, paused = false) == ThermalGuard.Action.RUN) return true
            val t0 = System.currentTimeMillis()
            L.i("lab", "cooling before the next model: ${ThermalGuard.reason(r)}")
            try {
                while (!giveUp()) {
                    pause = "מחכים שהטלפון יתקרר, כדי שההשוואה תהיה הוגנת (${ThermalGuard.reason(r)})" + if (r.charging) ". כדאי לנתק את המטען" else ""
                    delay(3000)
                    r = Sensors.reading()
                    when (ThermalGuard.whileWaiting(r, ThermalGuard.DEFAULT, System.currentTimeMillis() - t0, MAX_COOL_MS, slowOnTimeout = true)) {
                        ThermalGuard.Wait.KEEP_WAITING -> {}
                        ThermalGuard.Wait.STOP_HOT -> return false
                        // Not cool yet but not dangerous: the engine's own heat guard takes it from here.
                        else -> return true
                    }
                }
            } finally { pause = null }
            return true
        }

        override suspend fun run(c: Comparison, item: LabItem): LabItem {
            fun failed(why: String?) = item.copy(status = LabStatus.FAILED, note = why ?: "לא הצליח להתחיל")
            val e = LabModels.entry(item.key) ?: return failed("המודל כבר לא קיים בגרסה הזאת")
            val image = withContext(Dispatchers.IO) { imageFile(ctx, c)?.let { BitmapFactory.decodeFile(it.path) } }
            whyNot(ctx, e, image != null)?.let { return failed(it) }
            val before = Jobs.lastRun?.id
            Jobs.message = null
            starting = true
            try { e.runner.start(ctx, e.spec, LabInput(c.prompt, c.seed, c.fast, image)) } finally { starting = false }
            var battery = Sensors.battery().tempC
            var tick = 0
            while (Jobs.busy) {
                delay(250)
                if (++tick % 20 == 0) battery = maxOf(battery, Sensors.battery().tempC)
            }
            val note = Jobs.message.also { Jobs.message = null }  // shown on the result, not as a banner
            val rec = Jobs.lastRun?.takeIf { it.id != before } ?: return failed(note)
            return finished(item, rec, note, battery)
        }

        private fun finished(item: LabItem, rec: RunRec, note: String?, battery: Float): LabItem {
            val file = listOf("mp4", "png").map { File(VideoLibrary.dir(ctx), "${rec.id}.$it") }.firstOrNull { it.length() > 0 }
            val video = Jobs.lastVideo?.takeIf { it.video == file }
            val image = Jobs.lastImage?.takeIf { it.file == file }
            return item.copy(
                status = when (rec.status) {
                    Status.OK -> if (file != null) LabStatus.OK else LabStatus.FAILED
                    Status.THERMAL -> LabStatus.THERMAL
                    Status.CANCELLED -> LabStatus.CANCELLED
                    else -> LabStatus.FAILED
                },
                runId = rec.id, file = file?.name, ms = rec.totalMs,
                coolMs = rec.stages.filter { "קירור" in it.name }.sumOf { it.ms },
                width = video?.width ?: image?.width ?: 0, height = video?.height ?: image?.height ?: 0,
                frames = video?.frames ?: if (image != null) 1 else 0,
                peakMb = rec.peakRss, heat = (rec.stages.map { it.thermal } + rec.thermalStart + rec.thermalEnd).max(),
                batteryC = battery.takeIf { it > 0 } ?: Float.NaN,
                note = note.takeIf { rec.status != Status.CANCELLED })
        }
    }

    private const val MAX_COOL_MS = 8 * 60_000L

    private fun notifyDone(ctx: Context, c: Comparison) = runCatching {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(WorkService.DONE_CHANNEL, "סיום משימה", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val ok = c.items.count { it.status == LabStatus.OK }
        nm.notify(WorkService.DONE_ID, Notification.Builder(ctx, WorkService.DONE_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("ההשוואה הסתיימה").setContentText("$ok מתוך ${c.items.size} מודלים יצרו תוצאה. נגיעה פותחת את האפליקציה.")
            .setAutoCancel(true).setContentIntent(open).build())
    }.onFailure { L.w("lab", "done notification failed: ${it.message}") }

    // ---- start image -----------------------------------------------------------------------

    /** Reads a picked photo, scaled down while decoding: a 200 MP photo at full size takes about 800 MB. */
    fun readImage(ctx: Context, uri: Uri): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val k = MAX_SIDE.toFloat() / maxOf(info.size.width, info.size.height)
            if (k < 1f) d.setTargetSize(maxOf(1, (info.size.width * k).toInt()), maxOf(1, (info.size.height * k).toInt()))
        }
    }.onFailure { L.e("lab", "could not read the picked image", it) }.getOrNull()

    private const val MAX_SIDE = 1280
}
