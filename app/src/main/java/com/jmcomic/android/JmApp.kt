package com.jmcomic.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatDelegate
import com.jmcomic.android.core.GlobalTagTranslator
import com.jmcomic.android.core.Logx
import com.jmcomic.android.download.DownloadService

class JmApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        applyTheme(container.settings.themeMode)
        createNotificationChannel()
        Logx.i("App", "started; ${container.registry.sites().size} sites")
        // Full 18-host JM domain probing on startup used to occupy the shared
        // rate gate for >10s and delay the first JM list request. Domain
        // selection is now learned lazily from the first successful API call;
        // users can still run a full test in Settings -> JM domain test.
        Thread {
            runCatching { GlobalTagTranslator.init(this) }
            runCatching { com.jmcomic.android.ui.eh.EhTagTranslator.preload(this) }
        }.start()
        // Disk trimming walks the whole thumbnail cache; defer it so it never
        // competes with first-screen thumbnail reads and JSON decoding.
        Handler(Looper.getMainLooper()).postDelayed({
            Thread { runCatching { container.images.trimDisk() } }.start()
        }, 5_000)
    }

    override fun onTerminate() {
        runCatching { container.registry.release() }
        super.onTerminate()
    }

    fun applyTheme(mode: String) {
        val night = when (mode) {
            "dark" -> AppCompatDelegate.MODE_NIGHT_YES
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(night)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(DownloadService.CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            DownloadService.CHANNEL_ID,
            getString(R.string.download_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "图集与视频下载进度"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
