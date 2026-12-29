package com.jmcomic.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.Settings
import com.jmcomic.android.download.DownloadService
import com.jmcomic.android.site.adapters.JmDomainManager
import kotlinx.coroutines.runBlocking

class JmApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        applyTheme(container.settings.themeMode)
        createNotificationChannel()
        Logx.i("App", "started; ${container.registry.sites().size} sites")
        Thread {
            runCatching { container.images.trimDisk() }
            if (container.settings.jmDomainsTestedAt == 0L) {
                runCatching {
                    runBlocking { JmDomainManager.testAll(container.http, container.settings) }
                }.onFailure { Logx.w("JM", "auto domain test failed", it) }
            }
        }.start()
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
