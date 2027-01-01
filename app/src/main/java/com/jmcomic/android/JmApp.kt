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
import com.jmcomic.android.net.HandlerMainQueue
import com.jmcomic.android.net.MainQueue

class JmApp : Application() {

    lateinit var container: AppContainer
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainQueue: MainQueue = HandlerMainQueue(mainHandler)
    private val warmWebViewLifecycle = WarmWebViewHostLifecycle(
        release = { container.registry.release() },
        hasActiveRequests = { container.registry.hasActiveWebRequests() },
        mainQueue = mainQueue,
        isOnMainThread = { Looper.myLooper() == Looper.getMainLooper() },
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
 * teardown point. A configuration change keeps the WebViews and schedules a
 * short delayed recheck so a config-change+finish cannot leave them alive until
 * process reclamation; the last real Activity destruction releases them only
 * when no fetchJson lease is active, deferring to [onRequestsIdle] otherwise.
 *
 * Atomicity: [onActivityDestroyed] computes `lastRealDestroy` and sets
 * `teardownPending` in one lock; [onActivityCreated] cancels any pending
 * teardown and invalidates outstanding claims under the same lock. After
 * [maybeRelease] takes a claim, [releaseIfCurrent] re-checks the claim token,
 * `liveActivities == 0` and `!hasActiveRequests()` atomically on the main
 * thread immediately before [release]. If a new request appeared after the
 * claim, `teardownPending` is restored under the same lock so [onRequestsIdle]
 * resumes the release; if a new Activity took over, no flag is restored.
 * Lock order is
 * `lifecycle.lock → pool.lock` (via `hasActiveRequests`/`release`);
 * `pool.lock` never calls into `lifecycle.lock` because `onIdle` runs outside it.
 */
internal class WarmWebViewHostLifecycle(
    private val release: () -> Unit,
    private val hasActiveRequests: () -> Boolean = { false },
    private val mainQueue: MainQueue? = null,
    private val isOnMainThread: () -> Boolean = { true },
) {
    private val lock = Any()
    private var liveActivities = 0
    private var teardownPending = false
    private var generation = 0L
    private var pendingConfigCheck: Runnable? = null

    fun onActivityCreated() = synchronized(lock) {
        liveActivities++
        teardownPending = false
        generation++
        cancelConfigCheckLocked()
    }

    fun onActivityDestroyed(isChangingConfigurations: Boolean) {
        var realTeardown = false
        var configToken: Long? = null
        synchronized(lock) {
            if (liveActivities > 0) liveActivities--
            if (liveActivities == 0) {
                cancelConfigCheckLocked()
                if (isChangingConfigurations) {
                    configToken = generation
                } else {
                    teardownPending = true
                    realTeardown = true
                }
            }
        }
        if (realTeardown) maybeRelease()
        configToken?.let(::scheduleConfigRecheck)
    }

    fun onRequestsIdle() = maybeRelease()

    private fun scheduleConfigRecheck(token: Long) {
        val action = Runnable { onConfigChangeRecheck(token) }
        val scheduled = synchronized(lock) {
            if (generation == token && liveActivities == 0 && pendingConfigCheck == null) {
                pendingConfigCheck = action
                true
            } else false
        }
        if (scheduled) mainQueue?.postDelayed(CONFIG_RECHECK_DELAY_MS, action)
    }

    private fun onConfigChangeRecheck(token: Long) {
        val shouldTryRelease = synchronized(lock) {
            if (pendingConfigCheck == null) false else {
                pendingConfigCheck = null
                if (generation == token && liveActivities == 0) {
                    teardownPending = true
                    !hasActiveRequests()
                } else false
            }
        }
        if (shouldTryRelease) maybeRelease()
    }

    private fun cancelConfigCheckLocked() {
        pendingConfigCheck?.let { mainQueue?.remove(it) }
        pendingConfigCheck = null
    }

    private fun maybeRelease() {
        val claim = synchronized(lock) {
            if (!teardownPending || liveActivities != 0 || hasActiveRequests()) null
            else {
                teardownPending = false
                generation
            }
        } ?: return
        if (isOnMainThread() || mainQueue == null) {
            releaseIfCurrent(claim)
        } else {
            mainQueue.postDelayed(0L, Runnable { releaseIfCurrent(claim) })
        }
    }

    private fun releaseIfCurrent(claim: Long) = synchronized(lock) {
        // Second atomic check on the main thread: a new Activity or a newly
        // active request appearing after the claim abandons it without release.
        if (claim != generation || liveActivities != 0) {
            // A replacement Activity took over; its lifecycle owns teardown.
            return@synchronized
        }
        if (!hasActiveRequests()) {
            release()
        } else {
            // TD-20 (CR-7-01): maybeRelease cleared teardownPending when taking
            // the claim. A fetchJson lease acquired in the claim-to-main window
            // abandons the release, so restore the flag under the same lock to
            // let onRequestsIdle resume teardown when in-flight requests end.
            teardownPending = true
        }
    }

    companion object {
        /**
         * Delay before verifying no replacement Activity appeared after a config
         * change. TD-22: 3s shrinks the config-change+finish blind spot while
         * leaving a generous rotation gap so an active WebView is not destroyed
         * during normal recreation.
         */
        internal const val CONFIG_RECHECK_DELAY_MS = 3_000L
    }
}
