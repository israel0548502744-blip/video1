package com.vidzy.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import com.vidzy.app.log.L

/**
 * Keeps the app in the foreground while a job runs, with a progress notification, so Android
 * doesn't stop a generation halfway. Generation and benchmarks use the "media processing" type
 * (Android 15: up to 6 hours per day); downloads use "data sync".
 */
class WorkService : Service() {
    companion object {
        private const val CHANNEL = "work"
        private const val ID = 1
        /** Android drops notification updates sent faster than about 10 a second; one a second is plenty. */
        private const val NOTIFY_EVERY_MS = 1000L
        @Volatile private var instance: WorkService? = null
        @Volatile private var kind: JobKind = JobKind.GENERATE
        private val lock = Any()
        private var lastToken = 0
        /** The job the service is running for; 0 = none (it should stop as soon as it has started). */
        private var wanted = 0

        private var startedAt = 0L

        /** Starts the service for a job; give the returned token to [stop] when the job ends. */
        fun start(ctx: Context, k: JobKind): Int = synchronized(lock) {
            kind = k
            // LAB: between two models of a comparison the service stays up. Android refuses to start
            // it again once the app is in the background, so the running one is used for the next model.
            if (held && instance != null && wanted != 0) return@synchronized wanted
            wanted = ++lastToken
            startedAt = System.currentTimeMillis()
            runCatching { ctx.startForegroundService(Intent(ctx, WorkService::class.java)) }
                .onFailure { L.w("service", "could not start foreground service: ${it.message}") }
            wanted
        }

        /**
         * Stops the service of the job with [token]. A job that fails at once can end before Android
         * has created the service; stopping it then, before it calls startForeground, makes Android
         * kill the app. So in that case the service stops itself right after starting.
         */
        fun stop(ctx: Context, token: Int) = synchronized(lock) {
            if (token != wanted) return@synchronized  // a newer job owns the service now
            if (held) return@synchronized  // LAB: the comparison goes on; release() stops the service
            wanted = 0
            runCatching { notifyDone(ctx) }.onFailure { L.w("service", "done notification failed: ${it.message}") }
            if (instance != null) runCatching { ctx.stopService(Intent(ctx, WorkService::class.java)) }
        }

        /** LAB: one service for a whole comparison, from the first model's start until [release]. */
        @Volatile private var held = false
        fun hold() = synchronized(lock) { held = true }
        fun release(ctx: Context) = synchronized(lock) {
            held = false
            wanted = 0
            if (instance != null) runCatching { ctx.stopService(Intent(ctx, WorkService::class.java)) }
            Unit
        }

        /** Set by MainActivity: while the app is on screen the banner says it, so no notification. */
        @Volatile var appVisible = false
        internal const val DONE_CHANNEL = "done"
        internal const val DONE_ID = 2

        /**
         * A generation or a download can take many minutes, and people put the phone down meanwhile.
         * When it ends while the app is in the background, say so with a notification that opens the app.
         */
        private fun notifyDone(ctx: Context) {
            if (appVisible || kind == JobKind.BENCHMARK) return
            val ok = if (kind == JobKind.GENERATE) Jobs.lastRun?.let { it.status == com.vidzy.app.log.Status.OK && it.start >= startedAt } == true
                else if (kind == JobKind.EDIT) com.vidzy.app.post.PostJobs.last?.let { it.lastModified() >= startedAt } == true  // post-export
                else if (kind == JobKind.LONG) long()?.step == com.vidzy.app.longvideo.Step.DONE  // long video
                else Jobs.message?.startsWith("המודל הותקן") == true
            val title = when (kind) {
                JobKind.GENERATE -> if (ok) "הסרטון מוכן" else "היצירה לא הסתיימה"
                JobKind.EDIT -> if (ok) "הסרטון הערוך מוכן" else "העריכה לא הסתיימה"  // post-export
                JobKind.LONG -> if (ok) "הסרטון הארוך מוכן" else "הסרטון הארוך נעצר באמצע"  // long video
                else -> if (ok) "המודל מוכן" else "ההורדה לא הסתיימה"
            }
            val image = ok && kind == JobKind.GENERATE && Jobs.lastImage != null && Jobs.lastVideo == null
            val text = if (kind == JobKind.LONG && !ok) (long()?.note ?: "מה שכבר מוכן נשמר.") + " נגיעה פותחת את האפליקציה."
                else if (ok && (kind == JobKind.GENERATE || kind == JobKind.LONG)) "נגיעה פותחת את האפליקציה, ו${if (image) "התמונה מחכה" else "הסרטון מחכה"} שם."
                else Jobs.message ?: "הפרטים במסך דוחות."
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (!nm.areNotificationsEnabled()) { L.i("service", "job ended; notifications are off, nothing shown"); return }
            nm.createNotificationChannel(NotificationChannel(DONE_CHANNEL, "סיום משימה", NotificationManager.IMPORTANCE_DEFAULT))
            // Opens the screen where the new result is shown.
            val open = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, when (kind) {
                    JobKind.GENERATE -> Tab.CREATE; JobKind.LONG -> Tab.LONG; JobKind.EDIT -> Tab.VIDEOS; else -> Tab.MODELS
                }.name),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val thumb = if (ok && kind == JobKind.GENERATE) runCatching { resultThumb() }
                .onFailure { L.w("service", "no thumbnail for the done notification: ${it.message}") }.getOrNull() else null
            val b = Notification.Builder(ctx, DONE_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(if (image) "התמונה מוכנה" else title).setContentText(text)
                .setAutoCancel(true).setContentIntent(open)
            if (thumb != null) b.setLargeIcon(thumb).setStyle(Notification.BigPictureStyle().bigPicture(thumb)
                .bigLargeIcon(null as android.graphics.drawable.Icon?).setSummaryText(text))
            else b.setStyle(Notification.BigTextStyle().bigText(text))
            nm.notify(DONE_ID, b.build())
        }

        /** The long video this job worked on: the page it was started from. */
        private fun long() = com.vidzy.app.longvideo.LongVideo.run { byId(lastMade) }
        /** The new image, or the video's first frame, at most 720 px on its longer side. */
        private fun resultThumb(): android.graphics.Bitmap? {
            val bmp = Jobs.lastImage?.takeIf { Jobs.lastVideo == null }?.bitmap
                ?: Jobs.lastVideo?.video?.let { f ->
                    android.media.MediaMetadataRetriever().use { r -> r.setDataSource(f.path); r.getFrameAtTime(0) }
                } ?: return null
            val k = 720f / maxOf(bmp.width, bmp.height)
            return if (k >= 1f) bmp else android.graphics.Bitmap.createScaledBitmap(bmp,
                maxOf(1, (bmp.width * k).toInt()), maxOf(1, (bmp.height * k).toInt()), true)
        }

        /** Notification text while a generation runs: the heat pause in plain words, else the step. */
        internal fun progressText(s: JobState): String = if (s.cooling) com.vidzy.app.ui.COOLING_TEXT else s.detail.ifBlank { s.step }

        /** The app is open again: the "done" notification has nothing more to say. */
        fun clearDone(ctx: Context) { runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(DONE_ID) } }

        fun progress(s: JobState) {
            val svc = instance ?: return
            val now = android.os.SystemClock.uptimeMillis()
            if (now - svc.lastNotify < NOTIFY_EVERY_MS) return
            svc.lastNotify = now
            runCatching { svc.getSystemService(NotificationManager::class.java)?.notify(ID, svc.build(s)) }
        }
    }

    private var wake: PowerManager.WakeLock? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "עבודה ברקע", NotificationManager.IMPORTANCE_LOW))
        val type = if (kind == JobKind.DOWNLOAD || kind == JobKind.IMPORT) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else if (android.os.Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC  // Android 13/14 don't know the media type
        try {
            startForeground(ID, build(Jobs.active ?: JobState(kind)), type)
        } catch (e: Exception) {
            L.e("service", "startForeground failed", e)
        }
        if (wake == null) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vidzy:work").apply { acquire(6 * 60 * 60 * 1000L) }
        L.d("service", "foreground ${kind.name}")
        synchronized(lock) {
            instance = this
            if (wanted == 0) { L.d("service", "job already ended, stopping"); stopSelf() }
        }
        return START_NOT_STICKY
    }

    /** Called by Android after 6 hours of media processing in a day: stop the job cleanly. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        L.w("service", "foreground time limit reached, stopping the job")
        com.vidzy.app.lab.Lab.stop()  // LAB: no further models either
        Jobs.cancel("אנדרואיד הגביל את זמן העבודה ברקע (עד 6 שעות ביום)")
        stopSelf()
    }

    override fun onDestroy() {
        synchronized(lock) { if (instance === this) instance = null }
        runCatching { wake?.release() }
        wake = null
        super.onDestroy()
    }

    internal fun build(s: JobState): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pct = (s.fraction * 100).toInt().coerceIn(0, 100)
        val cancel = PendingIntent.getBroadcast(this, 2, Intent(this, CancelReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val left = if (s.kind == JobKind.GENERATE)
            com.vidzy.app.ui.TimeEstimate.remainingMs(s, System.currentTimeMillis(), Jobs.expectMs) else null
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(com.vidzy.app.lab.Lab.notificationTitle()
                ?: (s.kind.he + (if (s.count > 1) " (${s.index + 1}/${s.count})" else "") + " · $pct%"))
            .setContentText(if (com.vidzy.app.engine.LivePreview.noise) "נראה שיוצא רעש. אפשר לעצור מתוך האפליקציה" else progressText(s))
            .apply { if (left != null && left >= 5_000) setSubText("נשארו בערך " + com.vidzy.app.ui.TimeEstimate.he(left)) }
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "ביטול", cancel).build())
            .build()
    }
}

/** The notification's "ביטול" button: stops the running job like the button in the app. */
class CancelReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        L.i("service", "cancel from the notification")
        // In a model comparison this stops all of it, also between two models (when no job runs).
        if (com.vidzy.app.lab.Lab.running != null) com.vidzy.app.lab.Lab.stop("בוטל מההתראה") else Jobs.cancel("בוטל מההתראה")
    }
}
