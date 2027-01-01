package com.jmcomic.android.net

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.jmcomic.android.core.Logx
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONTokener
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** Main-thread scheduling seam so cancellation cleanup can be tested on a JVM. */
internal interface MainQueue {
    fun postDelayed(delayMs: Long, action: Runnable): Runnable
    fun remove(action: Runnable)
}

internal class HandlerMainQueue(private val handler: Handler) : MainQueue {
    override fun postDelayed(delayMs: Long, action: Runnable): Runnable {
        handler.postDelayed(action, delayMs)
        return action
    }

    override fun remove(action: Runnable) = handler.removeCallbacks(action)
}

/**
 * Always posts to [queue] instead of running inline: a Runnable arriving on the
 * main thread (e.g. from Activity.onDestroy) is deferred to the next message so
 * `stopLoading()`/`destroy()` cannot synchronously block lifecycle callbacks.
 */
internal class MainThreadDispatcher(private val queue: MainQueue) {
    fun post(action: () -> Unit) {
        queue.postDelayed(0L, Runnable(action))
    }
}

/**
 * Thread-safe set of callbacks owned by one fetch, cancellable in one step.
 *
 * Registration and [MainQueue.postDelayed] share one lock so [cancelAll] can
 * never interleave between adding to [scheduled] and scheduling the runnable.
 * The same lock makes a synchronous [MainQueue] safe: the runnable removes
 * itself reentrantly before [post] returns, leaving no stale set entry.
 */
internal class TrackedCallbacks(private val queue: MainQueue) {
    private val lock = Any()
    private val scheduled = LinkedHashSet<Runnable>()
    private var generation = 0

    fun post(delayMs: Long, action: () -> Unit) {
        synchronized(lock) {
            val postedGeneration = generation
            lateinit var runnable: Runnable
            runnable = Runnable {
                synchronized(lock) {
                    // A callback that raced with cancelAll must not execute even if
                    // the queue could not remove it in time.
                    if (postedGeneration != generation) return@Runnable
                    scheduled.remove(runnable)
                }
                action()
            }
            scheduled.add(runnable)
            queue.postDelayed(delayMs, runnable)
        }
    }

    fun cancelAll() {
        synchronized(lock) {
            generation++
            scheduled.toList().forEach(queue::remove)
            scheduled.clear()
        }
    }

    fun activeCount(): Int = synchronized(lock) { scheduled.size }
}

/**
 * Bounded access-order (LRU) cache of warm per-origin resources with eviction cleanup.
 *
 * An in-flight [acquire] holds a lease on its origin under the same [lock] used by
 * eviction and [clear]. Leased entries are skipped by LRU/clear; a [clear] requested
 * while leases exist is completed when the last lease is released. [onIdle] runs
 * outside [lock] so it can safely re-enter [clear] without a lock cycle.
 * Concurrent distinct leased origins are capped by [maxActiveOrigins], bounding
 * `entries.size` even during in-flight bursts. [acquire] rejects overflow with
 * a hard cap exception, while [withAcquireGate] lets coroutines queue fairly in
 * arrival order with timeout/cancellation safety (TD-21).
 */
internal class WarmOriginPool<T>(
    private val maxEntries: Int,
    private val onIdle: (() -> Unit)? = null,
    private val maxActiveOrigins: Int = maxEntries * 2,
    private val onEvict: (String, T) -> Unit,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxActiveOrigins >= maxEntries) { "maxActiveOrigins must be >= maxEntries" }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, T>(maxEntries, 0.75f, true)
    private val activeLeases = HashMap<String, Int>()
    private var pendingClear = false

    /** FIFO gate for [withAcquireGate]: Kotlin Mutex serves contenders in arrival order. */
    private val acquireGate = Mutex()
    private val gateContenders = AtomicInteger(0)
    private val slotWaiters = ArrayList<CancellableContinuation<Unit>>()

    /** Create or reuse [origin] and pin it until the matching [releaseLease]. */
    fun acquire(origin: String, create: () -> T): T {
        val waitersToWake = ArrayList<CancellableContinuation<Unit>>()
        val created = try {
            synchronized(lock) {
                tryAcquireLocked(origin, create) ?: throw IllegalStateException(
                    "warm origin lease cap reached ($maxActiveOrigins active origins; maxEntries=$maxEntries)",
                )
            }
        } catch (error: Throwable) {
            synchronized(lock) { waitersToWake.addAll(takeSlotWaitersLocked()) }
            waitersToWake.forEach { if (it.isActive) it.resume(Unit) }
            throw error
        }
        return created
    }

    /**
     * TD-21: run [block] under the FIFO [acquireGate] once a free active-origin
     * slot is available for [origin]. Returns null on wait timeout (controlled
     * failure); parent cancellation still propagates. Cancellation before a slot
     * frees unregisters the waiter without taking or leaking a lease.
     */
    suspend fun <R> withAcquireGate(
        origin: String,
        waitTimeoutMs: Long = DEFAULT_LEASE_WAIT_TIMEOUT_MS,
        block: () -> R,
    ): R? = try {
        withGate(waitTimeoutMs) {
            awaitAvailableSlot(origin)
            block()
        }
    } catch (_: TimeoutCancellationException) {
        null
    }

    /** Number of queued FIFO contenders (for deterministic concurrency tests). */
    fun waitingCount(): Int = gateContenders.get()

    private suspend fun <R> withGate(waitTimeoutMs: Long, block: suspend () -> R): R =
        withTimeout(waitTimeoutMs) {
            gateContenders.incrementAndGet()
            try {
                acquireGate.withLock { block() }
            } finally {
                gateContenders.decrementAndGet()
            }
        }

    private suspend fun awaitAvailableSlot(origin: String) {
        while (true) {
            val ready = synchronized(lock) { canAcquireLocked(origin) }
            if (ready) return
            suspendCancellableCoroutine<Unit> { cont ->
                val readyNow = synchronized(lock) {
                    if (canAcquireLocked(origin)) true
                    else {
                        slotWaiters.add(cont)
                        false
                    }
                }
                if (readyNow) cont.resume(Unit)
                cont.invokeOnCancellation { synchronized(lock) { slotWaiters.remove(cont) } }
            }
        }
    }

    fun releaseLease(origin: String) {
        val (idle, waiters) = synchronized(lock) {
            decrementLeaseLocked(origin)
            val nowIdle = activeLeases.isEmpty()
            if (nowIdle && pendingClear) {
                pendingClear = false
                clearIdleLocked()
            }
            nowIdle to takeSlotWaitersLocked()
        }
        if (idle) onIdle?.invoke()
        waiters.forEach { if (it.isActive) it.resume(Unit) }
    }

    fun touch(origin: String) {
        synchronized(lock) { entries[origin]?.let { entries[origin] = it } }
    }

    fun contains(origin: String): Boolean = synchronized(lock) { entries.containsKey(origin) }

    fun size(): Int = synchronized(lock) { entries.size }

    fun activeLeaseCount(): Int = synchronized(lock) { activeLeases.values.sum() }

    /** Destroy all currently idle entries; leased entries are deferred until release. */
    fun clear() {
        synchronized(lock) {
            pendingClear = activeLeases.isNotEmpty()
            clearIdleLocked()
        }
    }

    private fun decrementLeaseLocked(origin: String) {
        val count = activeLeases[origin] ?: return
        if (count <= 1) activeLeases.remove(origin) else activeLeases[origin] = count - 1
    }

    private fun canAcquireLocked(origin: String): Boolean =
        activeLeases.containsKey(origin) || activeLeases.size < maxActiveOrigins

    private fun tryAcquireLocked(origin: String, create: () -> T): T? {
        if (!canAcquireLocked(origin)) return null
        activeLeases[origin] = (activeLeases[origin] ?: 0) + 1
        try {
            val created = entries[origin] ?: create().also { entries[origin] = it }
            evictIdleOverflowLocked()
            return created
        } catch (error: Throwable) {
            decrementLeaseLocked(origin)
            throw error
        }
    }

    /** Wake queued waiters only when a distinct-origin slot is actually free. */
    private fun takeSlotWaitersLocked(): List<CancellableContinuation<Unit>> {
        if (activeLeases.size >= maxActiveOrigins) return emptyList()
        return slotWaiters.toList().also { slotWaiters.clear() }
    }

    private fun evictIdleOverflowLocked() {
        while (entries.size > maxEntries) {
            val victim = entries.entries.firstOrNull { !activeLeases.containsKey(it.key) } ?: return
            entries.remove(victim.key)
            runCatching { onEvict(victim.key, victim.value) }
        }
    }

    private fun clearIdleLocked() {
        val snapshot = entries.toList().filter { !activeLeases.containsKey(it.first) }
        snapshot.forEach { (origin, _) -> entries.remove(origin) }
        snapshot.forEach { (origin, value) -> runCatching { onEvict(origin, value) } }
    }

    companion object {
        /** Default upper bound for waiting on a busy active-origin slot. */
        internal const val DEFAULT_LEASE_WAIT_TIMEOUT_MS = 10_000L
    }
}

/** Per-origin mutexes: same origin serializes on its warm WebView, others don't block. */
internal class OriginLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withLock(origin: String, block: suspend () -> T): T {
        val mutex = locks.computeIfAbsent(origin) { Mutex() }
        return mutex.withLock { block() }
    }
}

/** RFC 6454 origin key: scheme + host + non-default port (default ports omitted). */
internal fun originOf(url: String): String? = runCatching {
    val uri = java.net.URI(url)
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT)
    if (scheme != null && host != null) {
        val defaultPort = when (scheme) {
            "http" -> 80
            "https" -> 443
            else -> -1
        }
        val port = uri.port
        val portPart = if (port > 0 && port != defaultPort) ":$port" else ""
        "$scheme://$host$portPart/"
    } else {
        null
    }
}.getOrNull()

/**
 * Last-resort HTML fetcher for Cloudflare-gated server-rendered sites.
 *
 * Some sites accept the WebView's TLS/browser fingerprint but reject OkHttp with
 * a managed challenge even when the clearance cookie is present. Rendering the
 * page in an offscreen WebView and returning its DOM lets those adapters keep
 * working after the user has completed verification.
 */
class WebHtmlFetcher internal constructor(
    private val context: Context,
    private val mainQueue: MainQueue,
    onInFlightIdle: (() -> Unit)? = null,
) {

    constructor(context: Context) : this(
        context,
        HandlerMainQueue(Handler(Looper.getMainLooper())),
        null,
    )

    internal constructor(context: Context, onInFlightIdle: (() -> Unit)?) : this(
        context,
        HandlerMainQueue(Handler(Looper.getMainLooper())),
        onInFlightIdle,
    )

    private val mainDispatcher = MainThreadDispatcher(mainQueue)

    /** Bounded LRU of reused browser contexts per origin for JSON API fallbacks. */
    private val apiReadyByOrigin = ConcurrentHashMap<String, Boolean>()
    private val apiWebViews = WarmOriginPool<WebView>(
        maxEntries = MAX_WARM_WEBVIEWS,
        maxActiveOrigins = MAX_ACTIVE_WARM_ORIGINS,
        onEvict = { origin, web ->
            // Remove readiness synchronously under eviction so a recreated WebView
            // never inherits a stale ready flag; only the old instance is destroyed
            // asynchronously on the main queue.
            apiReadyByOrigin.remove(origin)
            mainDispatcher.post {
                runCatching { web.stopLoading() }
                    .onFailure { logCleanupFailure("stopLoading", it) }
                runCatching { web.destroy() }
                    .onFailure { logCleanupFailure("destroy", it) }
            }
        },
        onIdle = onInFlightIdle,
    )
    private val originLocks = OriginLocks()

    /** True while at least one fetchJson holds a warm WebView lease. */
    internal fun hasActiveRequests(): Boolean = apiWebViews.activeLeaseCount() > 0

    /** Destroy warm WebViews when the hosting component is torn down. */
    fun release() {
        apiWebViews.clear()
    }

    private fun logCleanupFailure(operation: String, error: Throwable) {
        runCatching { Logx.w("WebHtmlFetcher", "webview $operation failed: ${error.message}", error) }
            .onFailure { System.err.println("JM/WebHtmlFetcher webview $operation failed: $error") }
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetch(
        siteId: String,
        url: String,
        timeoutMs: Long = 25_000,
        textOnly: Boolean = false,
    ): String? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            val finished = AtomicBoolean(false)
            var web: WebView? = null
            val scheduled = TrackedCallbacks(mainQueue)

            fun finish(html: String?) {
                if (!finished.compareAndSet(false, true)) return
                // Cleanup, WebView teardown and resume all run on the main thread,
                // even when invokeOnCancellation fires on an IO/cancellation thread.
                mainDispatcher.post {
                    // The shared handler also serves fetchJson(); only cancel the
                    // callbacks scheduled by this fetch so no pending evaluate or
                    // timeout runnable outlives the destroyed WebView.
                    scheduled.cancelAll()
                    runCatching { web?.stopLoading() }
                        .onFailure { logCleanupFailure("stopLoading", it) }
                    runCatching { web?.destroy() }
                        .onFailure { logCleanupFailure("destroy", it) }
                    web = null
                    if (continuation.isActive) continuation.resume(html)
                }
            }

            val view = WebView(context)
            web = view
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                loadsImagesAutomatically = false
                blockNetworkImage = true
                useWideViewPort = true
                loadWithOverviewMode = true
            }

            var attempts = 0
            fun evaluate() {
                if (finished.get()) return
                val expression = if (textOnly) {
                    "(document.body ? document.body.innerText : '')"
                } else {
                    "(document.documentElement ? document.documentElement.outerHTML : '')"
                }
                view.evaluateJavascript(expression) { raw ->
                    val html = runCatching {
                        JSONTokener(raw ?: "").nextValue() as? String
                    }.getOrNull().orEmpty()
                    if (html.isBlank()) {
                        if (attempts++ < 15) scheduled.post(1200) { evaluate() } else finish(null)
                    } else if (looksChallenged(html) && attempts++ < 15) {
                        scheduled.post(1200) { evaluate() }
                    } else {
                        finish(html)
                    }
                }
            }

            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    // Give the Cloudflare JS one tick after onPageFinished.
                    scheduled.post(800) { evaluate() }
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (request.isForMainFrame) {
                        if (attempts++ < 3) scheduled.post(1200) { evaluate() } else finish(null)
                    }
                }
            }

            scheduled.post(timeoutMs) { finish(null) }
            continuation.invokeOnCancellation { finish(null) }
            view.loadUrl(url)
        }
    }

    /** Read rendered page text (e.g. WebView's raw JSON viewer) instead of HTML. */
    suspend fun fetchText(
        siteId: String,
        url: String,
        timeoutMs: Long = 25_000,
    ): String? = fetch(siteId, url, timeoutMs, textOnly = true)

    /**
     * Fetch a JSON API response from inside the WebView's browser context.
     *
     * Loading a `.json` URL directly makes Chrome/Android WebView render its
     * built-in JSON viewer (toolbar, line numbers, syntax-highlighted spans),
     * so `document.body.innerText` is not valid JSON. Instead, open the site
     * origin to satisfy any Cloudflare managed challenge, then perform a
     * same-origin `fetch()` with credentials and return the untouched response
     * body. Requests are serialized per origin so one stalled site cannot block
     * JSON fallbacks for other sites.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchJson(
        siteId: String,
        url: String,
        timeoutMs: Long = 25_000,
    ): String? {
        val origin = originOf(url) ?: return null
        return originLocks.withLock(origin) {
            // TD-21: wait FIFO (with timeout) for a free active-origin slot and
            // degrade to null on timeout instead of interrupting the caller with
            // IllegalStateException. The lease is created before try/finally so a
            // timeout/cancellation can never release another caller's lease.
            val view = withContext(Dispatchers.Main) {
                apiWebViews.withAcquireGate(
                    origin = origin,
                    waitTimeoutMs = minOf(timeoutMs, LEASE_WAIT_TIMEOUT_MS),
                ) {
                    apiWebViews.acquire(origin) {
                        apiReadyByOrigin[origin] = false
                        createApiWebView()
                    }
                }
            } ?: return@withLock null
            try {
                withContext(Dispatchers.Main) {
                    // Hold an origin lease for the whole request so LRU eviction or
                    // release() cannot destroy a WebView with in-flight callbacks.
                    suspendCancellableCoroutine { continuation ->
                        val finished = AtomicBoolean(false)
                        var reloadedOnce = false
                        val scheduled = TrackedCallbacks(mainQueue)

                        fun finish(value: String?) {
                            if (!finished.compareAndSet(false, true)) return
                            mainDispatcher.post {
                                scheduled.cancelAll()
                                if (continuation.isActive) continuation.resume(value)
                            }
                        }
                        val apiReady = apiReadyByOrigin[origin] == true

                        val quotedUrl = org.json.JSONObject.quote(url)
                        val script = "(function(){return fetch($quotedUrl, {credentials:'include', " +
                            "headers:{'Accept':'application/json'}}).then(function(r){return r.text();})" +
                            ".catch(function(){return '';});})()"

                        fun evaluate() {
                            if (finished.get()) return
                            view.evaluateJavascript(script) { raw ->
                                val body = runCatching {
                                    JSONTokener(raw ?: "").nextValue() as? String
                                }.getOrNull().orEmpty().trim()
                                when (FetchJsonState.action(body, reloadedOnce)) {
                                    FetchJsonState.Action.FINISH -> {
                                        apiReadyByOrigin[origin] = true
                                        // Successful completion is the latest real use of this origin.
                                        apiWebViews.touch(origin)
                                        finish(body)
                                    }
                                    // Clearance may have expired; reload origin once and retry.
                                    FetchJsonState.Action.RELOAD_ORIGIN -> {
                                        reloadedOnce = true
                                        apiReadyByOrigin[origin] = false
                                        view.loadUrl(origin)
                                    }
                                    FetchJsonState.Action.FAIL -> {
                                        apiReadyByOrigin[origin] = false
                                        finish(null)
                                    }
                                }
                            }
                        }

                        view.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) {
                                if (finished.get()) return
                                apiReadyByOrigin[origin] = true
                                // Allow Cloudflare JS one tick to settle before issuing fetch().
                                scheduled.post(350) { evaluate() }
                            }

                            override fun onReceivedError(
                                view: WebView,
                                request: WebResourceRequest,
                                error: WebResourceError,
                            ) {
                                if (request.isForMainFrame && apiReadyByOrigin[origin] != true) finish(null)
                            }
                        }

                        scheduled.post(timeoutMs) { finish(null) }
                        continuation.invokeOnCancellation { finish(null) }
                        if (apiReady) evaluate() else view.loadUrl(origin)
                    }
                }
            } finally {
                apiWebViews.releaseLease(origin)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createApiWebView(): WebView = WebView(context.applicationContext).apply {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = false
            blockNetworkImage = true
        }
    }

    private fun looksChallenged(html: String): Boolean {
        val lower = html.lowercase()
        return CHALLENGE_MARKERS.any { lower.contains(it) }
    }

    companion object {
        private const val MAX_WARM_WEBVIEWS = 4
        /** Hard upper bound on distinct origins concurrently holding a warm WebView lease. */
        internal const val MAX_ACTIVE_WARM_ORIGINS = 8
        /** Upper bound on how long fetchJson waits for a busy active-origin slot. */
        internal const val LEASE_WAIT_TIMEOUT_MS = 10_000L
        private val CHALLENGE_MARKERS = listOf(
            "just a moment",
            "cf-challenge",
            "checking your browser",
            "attention required",
            "请稍候",
        )
    }
}
