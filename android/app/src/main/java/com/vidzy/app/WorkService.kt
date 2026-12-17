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
        private var instance: WorkService? = null
        private var kind: JobKind = JobKind.GENERATE

        fun start(ctx: Context, k: JobKind) {
            kind = k
            runCatching { ctx.startForegroundService(Intent(ctx, WorkService::class.java)) }
                .onFailure { L.w("service", "could not start foreground service: ${it.message}") }
        }

        fun stop(ctx: Context) { runCatching { ctx.stopService(Intent(ctx, WorkService::class.java)) } }

        fun progress(s: JobState) {
            val svc = instance ?: return
            svc.getSystemService(NotificationManager::class.java).notify(ID, svc.build(s))
        }
    }

    private var wake: PowerManager.WakeLock? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "עבודה ברקע", NotificationManager.IMPORTANCE_LOW))
        val type = if (kind == JobKind.DOWNLOAD || kind == JobKind.IMPORT) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        try {
            startForeground(ID, build(Jobs.active ?: JobState(kind)), type)
        } catch (e: Exception) {
            L.e("service", "startForeground failed", e)
        }
        if (wake == null) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vidzy:work").apply { acquire(6 * 60 * 60 * 1000L) }
        L.d("service", "foreground ${kind.name}")
        return START_NOT_STICKY
    }

    /** Called by Android after 6 hours of media processing in a day: stop the job cleanly. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        L.w("service", "foreground time limit reached, stopping the job")
        Jobs.cancel("אנדרואיד הגביל את זמן העבודה ברקע (עד 6 שעות ביום)")
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        runCatching { wake?.release() }
        wake = null
        super.onDestroy()
    }

    internal fun build(s: JobState): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pct = (s.fraction * 100).toInt().coerceIn(0, 100)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(s.kind.he + if (s.count > 1) " (${s.index + 1}/${s.count})" else "")
            .setContentText(s.detail.ifBlank { s.step })
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }
}
