package com.jmcomic.android.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.ui.downloads.DownloadsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground (dataSync) service that keeps downloads alive in the background
 * and mirrors aggregate progress into the notification shade.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        enterForeground()
        observer = scope.launch {
            val container = (application as JmApp).container
            container.downloads.jobs.collect { jobs ->
                val pending = jobs.filter { !it.status.isTerminal }
                val running = jobs.firstOrNull { it.status == DownloadStatus.RUNNING }
                val text = when {
                    running != null -> "${running.title.take(40)} · ${running.sizeText}"
                    pending.isNotEmpty() -> "排队中 ${pending.size} 项"
                    else -> "全部完成"
                }
                val notification = buildNotification(
                    title = if (pending.isEmpty()) "下载完成" else "正在下载 ${pending.size} 项",
                    text = text,
                    progress = running?.progress ?: -1,
                )
                notify(notification)
                if (jobs.isNotEmpty() && pending.isEmpty()) {
                    delay(1200)
                    // The collector was suspended during the delay, so a newly
                    // enqueued job has not been observed yet. Re-check live state.
                    val downloads = (application as JmApp).container.downloads
                    val latestPending = downloads.jobs.value.count { !it.status.isTerminal }
                    if (DownloadServicePolicy.shouldStopAfterIdleDelay(
                            downloads.active.value,
                            latestPending,
                        )
                    ) {
                        stopSelf()
                    }
                }
            }
        }
        // A service can be started with an empty queue during a race; stop soon.
        scope.launch {
            delay(1500)
            val downloads = (application as JmApp).container.downloads
            val latestPending = downloads.jobs.value.count { !it.status.isTerminal }
            if (DownloadServicePolicy.shouldStopAfterIdleDelay(
                    downloads.active.value,
                    latestPending,
                )
            ) {
                stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // onCreate normally promotes immediately, but some OEM/OS races deliver
        // onStartCommand without the system observing startForeground yet.
        enterForeground()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observer?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun startAsForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun enterForeground() {
        runCatching {
            startAsForeground(idleNotification())
        }
            .onFailure { error ->
                com.jmcomic.android.core.Logx.w("Download", "startForeground failed: ${error.message}")
                stopSelf()
            }
    }

    private fun buildNotification(title: String, text: String, progress: Int): Notification {
        val intent = Intent(this, DownloadsActivity::class.java)
        val pending = android.app.PendingIntent.getActivity(
            this,
            0,
            intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(progress >= 0)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (progress >= 0) {
            builder.setProgress(100, progress, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun idleNotification(): Notification = buildNotification("下载任务", "准备中…", -1)

    private fun notify(notification: Notification) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.download_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "图集与视频下载进度"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "jm_downloads"
        const val NOTIFICATION_ID = 0x4A4D

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, DownloadService::class.java),
                )
            }
        }

        fun stopIfIdle(context: Context) {
            val jobs = (context.applicationContext as? JmApp)?.container?.downloads?.jobs?.value
            if (jobs != null && jobs.none { !it.status.isTerminal }) {
                runCatching { context.stopService(Intent(context, DownloadService::class.java)) }
            }
        }
    }
}
