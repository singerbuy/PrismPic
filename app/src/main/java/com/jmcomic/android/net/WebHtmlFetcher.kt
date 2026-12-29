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
