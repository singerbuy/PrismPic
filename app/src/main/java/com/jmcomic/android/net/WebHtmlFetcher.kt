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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONTokener
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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

/** Thread-safe set of callbacks owned by one fetch, cancellable in one step. */
internal class TrackedCallbacks(private val queue: MainQueue) {
    private val scheduled = ConcurrentHashMap.newKeySet<Runnable>()

    fun post(delayMs: Long, action: () -> Unit) {
        lateinit var runnable: Runnable
        runnable = Runnable {
            scheduled.remove(runnable)
            action()
        }
        scheduled.add(runnable)
        queue.postDelayed(delayMs, runnable)
    }

    fun cancelAll() {
        scheduled.forEach(queue::remove)
        scheduled.clear()
    }

    fun activeCount(): Int = scheduled.size
}

/** Per-origin mutexes: same origin serializes on its warm WebView, others don't block. */
internal class OriginLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withLock(origin: String, block: suspend () -> T): T {
        val mutex = locks.computeIfAbsent(origin) { Mutex() }
        return mutex.withLock { block() }
    }
}

internal fun originOf(url: String): String? = runCatching {
    val uri = java.net.URI(url)
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT)
    if (scheme != null && host != null) "$scheme://$host/" else null
}.getOrNull()

/**
 * Last-resort HTML fetcher for Cloudflare-gated server-rendered sites.
 *
 * Some sites accept the WebView's TLS/browser fingerprint but reject OkHttp with
 * a managed challenge even when the clearance cookie is present. Rendering the
 * page in an offscreen WebView and returning its DOM lets those adapters keep
 * working after the user has completed verification.
 */
class WebHtmlFetcher private constructor(
    private val context: Context,
    private val mainQueue: MainQueue,
) {

    constructor(context: Context) : this(context, HandlerMainQueue(Handler(Looper.getMainLooper())))

    /** Reused browser context per origin for JSON API fallbacks. */
    private val apiWebViews = ConcurrentHashMap<String, WebView>()
    private val apiReadyByOrigin = ConcurrentHashMap<String, Boolean>()
    private val originLocks = OriginLocks()

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainQueue.postDelayed(0L, action)
        }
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
                onMain {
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
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val finished = AtomicBoolean(false)
                    var reloadedOnce = false
                    val scheduled = TrackedCallbacks(mainQueue)

                    fun finish(value: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        onMain {
                            scheduled.cancelAll()
                            if (continuation.isActive) continuation.resume(value)
                        }
                    }

                    // Keep one warm WebView per origin: passing Cloudflare once lets
                    // every subsequent API page use JS fetch() directly (~0.3s) instead
                    // of paying for a new WebView + managed challenge on every page.
                    val view = apiWebViews[origin] ?: createApiWebView().also {
                        apiWebViews[origin] = it
                        apiReadyByOrigin[origin] = false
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
        private val CHALLENGE_MARKERS = listOf(
            "just a moment",
            "cf-challenge",
            "checking your browser",
            "attention required",
            "请稍候",
        )
    }
}
