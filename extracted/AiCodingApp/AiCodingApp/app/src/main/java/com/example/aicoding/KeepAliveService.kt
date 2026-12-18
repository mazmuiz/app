package com.example.aicoding

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/** Menjaga proses tetap hidup selama AI mengerjakan tugas, walau aplikasi di latar belakang atau ditutup. */
class KeepAliveService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannels(this)
        val notif = Notification.Builder(this, Notifier.CH_WORK)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AI sedang mengerjakan tugasmu")
            .setContentText("Tetap berjalan di latar belakang sampai selesai")
            .setOngoing(true)
            .setContentIntent(Notifier.openApp(this))
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(Notifier.ID_WORK, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(Notifier.ID_WORK, notif)
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aicoding:stream").apply {
            setReferenceCounted(false)
            acquire(30 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}

object Notifier {
    const val CH_WORK = "work"
    const val CH_DONE = "done"
    const val ID_WORK = 1001
    const val ID_DONE = 1002

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_WORK, "Tugas AI berjalan", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Jawaban selesai", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun openApp(ctx: Context): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun done(ctx: Context, title: String, ok: Boolean) {
        ensureChannels(ctx)
        val notif = Notification.Builder(ctx, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(if (ok) "Jawaban AI sudah selesai" else "AI gagal menyelesaikan tugas")
            .setContentText(title)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID_DONE, notif)
    }
}
