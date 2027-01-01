package com.jmcomic.android

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Bundle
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

    private val warmWebViewLifecycle = WarmWebViewHostLifecycle(
        release = { container.registry.release() },
        hasActiveRequests = { container.registry.hasActiveWebRequests() },
    )

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this, warmWebViewLifecycle::onRequestsIdle)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                warmWebViewLifecycle.onActivityCreated()
            }

            override fun onActivityDestroyed(activity: Activity) {
                warmWebViewLifecycle.onActivityDestroyed(activity.isChangingConfigurations)
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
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

/**
 * Pure JVM-testable decision for releasing warm WebViews at a controlled host
 * teardown point. A configuration change keeps the WebViews; the last real
 * Activity destruction releases them only when no fetchJson lease is active,
 * deferring to [onRequestsIdle] otherwise.
 */
internal class WarmWebViewHostLifecycle(
    private val release: () -> Unit,
    private val hasActiveRequests: () -> Boolean = { false },
) {
    private val lock = Any()
    private var liveActivities = 0
    private var teardownPending = false

    fun onActivityCreated() = synchronized(lock) {
        liveActivities++
        teardownPending = false
    }

    fun onActivityDestroyed(isChangingConfigurations: Boolean) {
        val lastRealDestroy = synchronized(lock) {
            if (liveActivities > 0) liveActivities--
            liveActivities == 0 && !isChangingConfigurations
        }
        if (lastRealDestroy) {
            synchronized(lock) { teardownPending = true }
            maybeRelease()
        }
    }

    fun onRequestsIdle() = maybeRelease()

    private fun maybeRelease() {
        val claim = synchronized(lock) {
            if (!teardownPending || liveActivities != 0 || hasActiveRequests()) false
            else {
                teardownPending = false
                true
            }
        }
        if (claim) release()
    }
}
