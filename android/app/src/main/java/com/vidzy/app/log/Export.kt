package com.vidzy.app.log

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Packs the logs and phone details into a zip and opens Android's share menu. Nothing is sent by itself. */
object Export {
    /** Old exports are removed each time, so the cache doesn't fill up with 50 MB zips. */
    private fun shareDir(ctx: Context) = File(ctx.cacheDir, "share").apply {
        mkdirs()
        val old = System.currentTimeMillis() - 60 * 60_000L
        listFiles()?.filter { it.isFile && it.lastModified() < old }?.forEach { it.delete() }
    }

    /**
     * Builds the file with [make] away from the main thread (zipping up to 50 MB of logs there
     * freezes the screen, and Android may offer to close the app), then opens the share menu.
     * [onError] gets a Hebrew message on the main thread.
     */
    fun shareLater(ctx: Context, mime: String, onError: (String) -> Unit, make: (Context) -> File) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            val r = runCatching { make(app) }
            main.post {
                r.onSuccess { f -> runCatching { share(ctx, f, mime) }.onFailure { L.e("export", "share failed", it); onError("השיתוף נכשל: ${it.message}") } }
                    .onFailure { L.e("export", "export failed", it); onError("הייצוא נכשל: ${it.message}") }
            }
        }, "vidzy-export").start()
    }

    fun reportZip(ctx: Context): File {
        L.i("export", "building report zip")
        L.flush()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(shareDir(ctx), "vidzy-report-$stamp.zip")
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            fun put(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
            put("device.txt", Device.text(ctx).toByteArray())
            // Streamed file by file: reading a 10 MB log into one array at a time is not needed.
            fun putFile(name: String, f: File) { z.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            for (f in L.files()) putFile("logs/${f.name}", f)
            Runs.file().takeIf { it.exists() }?.let { putFile("runs.jsonl", it) }
            Crashes.file().takeIf { it.exists() }?.let { putFile("crashes.jsonl", it) }
            put("benchmark.csv", Bench.csv(Runs.all()).toByteArray())
            // Saved Wan latents (test mode only; decode with convert/decode_latent.py).
            for (f in com.vidzy.app.engine.Latents.files(ctx)) putFile("latents/${f.name}", f)
        }
        return out
    }

    fun benchmarkCsv(ctx: Context): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return File(shareDir(ctx), "vidzy-benchmark-$stamp.csv").apply { writeText(Bench.csv(Runs.all())) }
    }

    fun share(ctx: Context, f: File, mime: String) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        L.i("export", "share ${f.name} (${f.length() shr 10} KB)")
    }
}

/** Benchmark figures derived from the same run records the reports screen shows (one source of truth). */
object Bench {
    /** One row per run and stage: easy to pivot in a spreadsheet. */
    fun csv(runs: List<RunRec>): String = buildString {
        append("run,start,kind,model,mode,status,total_ms,stage,stage_ms,rss_start_mb,rss_end_mb,avail_end_mb,thermal,peak_rss_mb,thermal_start,thermal_end,battery_start,battery_end,charging,cold\n")
        for (r in runs) {
            val head = listOf(r.id, L.iso(r.start), r.kind, r.model, r.params["mode"] ?: "", r.status.name, r.totalMs)
            val tail = listOf(r.peakRss, r.thermalStart, r.thermalEnd, r.batteryStart, r.batteryEnd, r.charging, r.params["cold"] ?: "")
            if (r.stages.isEmpty()) append((head + listOf("", "", "", "", "", "") + tail).joinToString(",") { esc(it) }).append('\n')
            for (s in r.stages) append((head + listOf(s.name, s.ms, s.rssStart, s.rssEnd, s.availEnd, s.thermal) + tail)
                .joinToString(",") { esc(it) }).append('\n')
        }
    }

    private fun esc(v: Any?): String {
        val s = v?.toString() ?: ""
        return if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    /** Median of a list of durations (ms). */
    fun median(xs: List<Long>): Long = if (xs.isEmpty()) 0 else xs.sorted().let { s ->
        if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}
