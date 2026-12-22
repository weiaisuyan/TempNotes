package com.weiai.suiji

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

/**
 * 附件下载前台服务：只负责「让进程别被系统冻住/杀掉」和通知栏进度。
 * 真正的下载、重试、断点都在 DownloadCenter；队列清空后自动退场。
 */
class DownloadService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            if (!DownloadCenter.hasPersistentWork()) {
                stopEverything()
                return
            }
            pushNotification()
            handler.postDelayed(this, 500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE_ALL) {
            DownloadCenter.pauseAll()
        }
        if (!DownloadCenter.hasPersistentWork()) {
            stopEverything()
            return START_NOT_STICKY
        }
        startInForeground(buildNotification())
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ dataSync 前台服务 24 小时累计 6 小时上限；到点先退场，
        // 队列还在，下次回到 App 会自动接着下。
        android.util.Log.w("SuijiDl", "前台服务达到系统时限，暂停保活（队列保留）")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    private fun startInForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun stopEverything() {
        handler.removeCallbacks(ticker)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun pushNotification() {
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val st = DownloadCenter.notice()
        val count = st?.count ?: 0
        val title = if (count > 1) "随记 · 正在下载 $count 个附件" else "随记 · 正在下载附件"
        val pct: Int? = st?.let { s ->
            if (s.total > 0L) ((s.done * 100L) / s.total).toInt().coerceIn(0, 100) else null
        }
        val text = if (st == null) "准备下载…" else {
            val size = if (st.total > 0L) "（${formatSize(st.done)} / ${formatSize(st.total)}）" else ""
            val base = "「${st.name}」" + (pct?.let { " $it%" } ?: "") + size
            if (st.waiting) "$base · 网络中断，正在自动续传…" else base
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pause = PendingIntent.getService(
            this, 1,
            Intent(this, DownloadService::class.java).setAction(ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(0, "全部暂停", pause)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (pct != null) b.setProgress(100, pct, false) else b.setProgress(0, 0, true)
        return b.build()
    }

    private fun formatSize(bytes: Long): String =
        if (bytes >= 1024L * 1024L) String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        else "${bytes / 1024} KB"

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "附件下载", NotificationManager.IMPORTANCE_LOW).apply {
            description = "后台下载附件时显示进度和暂停按钮"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(ch)
    }

    companion object {
        const val ACTION_PAUSE_ALL = "com.weiai.suiji.action.PAUSE_ALL_DOWNLOADS"
        private const val CHANNEL_ID = "suiji_downloads"
        private const val NOTIF_ID = 4101
    }
}