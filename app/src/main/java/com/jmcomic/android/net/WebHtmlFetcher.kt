package com.jmcomic.android.net

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONTokener
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Last-resort HTML fetcher for Cloudflare-gated server-rendered sites.
 *
 * Some sites accept the WebView's TLS/browser fingerprint but reject OkHttp with
 * a managed challenge even when the clearance cookie is present. Rendering the
 * page in an offscreen WebView and returning its DOM lets those adapters keep
 * working after the user has completed verification.
 */
class WebHtmlFetcher(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())

    /** Reused browser context for JSON API fallbacks (avoids a fresh CF challenge per page). */
    private var apiWebView: WebView? = null
    private var apiOrigin: String? = null
    private var apiReady = false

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

            fun finish(html: String?) {
                if (!finished.compareAndSet(false, true)) return
                runCatching { web?.stopLoading() }
                runCatching { web?.destroy() }
                web = null
                if (continuation.isActive) continuation.resume(html)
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
                        if (attempts++ < 15) handler.postDelayed(::evaluate, 1200) else finish(null)
                    } else if (looksChallenged(html) && attempts++ < 15) {
                        handler.postDelayed(::evaluate, 1200)
                    } else {
                        finish(html)
                    }
                }
            }

            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    // Give the Cloudflare JS one tick after onPageFinished.
                    handler.postDelayed(::evaluate, 800)
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (request.isForMainFrame) {
                        if (attempts++ < 3) handler.postDelayed(::evaluate, 1200) else finish(null)
                    }
                }
            }

            handler.postDelayed({ finish(null) }, timeoutMs)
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
     * body.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchJson(
        siteId: String,
        url: String,
        timeoutMs: Long = 25_000,
    ): String? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            val target = runCatching { android.net.Uri.parse(url) }.getOrNull()
            val origin = if (target?.host != null) "${target.scheme}://${target.host}/" else return@suspendCancellableCoroutine
            val finished = AtomicBoolean(false)
            var reloadedOnce = false

            fun finish(value: String?) {
                if (!finished.compareAndSet(false, true)) return
                if (continuation.isActive) continuation.resume(value)
            }

            // Keep one warm WebView per origin: passing Cloudflare once lets
            // every subsequent API page use JS fetch() directly (~0.3s) instead
            // of paying for a new WebView + managed challenge on every page.
            val view = if (apiOrigin == origin && apiWebView != null) {
                apiWebView!!
            } else {
                createApiWebView().also {
                    apiWebView = it
                    apiOrigin = origin
                    apiReady = false
                }
            }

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
                    val looksLikeJson = body.startsWith("[") || body.startsWith("{")
                    when {
                        body.isBlank() || looksChallenged(body) || !looksLikeJson -> {
                            // Clearance may have expired; reload origin once and retry.
                            if (!reloadedOnce) {
                                reloadedOnce = true
                                apiReady = false
                                view.loadUrl(origin)
                            } else {
                                apiReady = false
                                finish(null)
                            }
                        }
                        else -> {
                            apiReady = true
                            finish(body)
                        }
                    }
                }
            }

            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    if (finished.get()) return
                    apiReady = true
                    // Allow Cloudflare JS one tick to settle before issuing fetch().
                    handler.postDelayed(::evaluate, 350)
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (request.isForMainFrame && !apiReady) finish(null)
                }
            }

            handler.postDelayed({ finish(null) }, timeoutMs)
            continuation.invokeOnCancellation { finish(null) }
            if (apiReady) evaluate() else view.loadUrl(origin)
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
