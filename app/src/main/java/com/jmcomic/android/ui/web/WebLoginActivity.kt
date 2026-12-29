package com.jmcomic.android.ui.web

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.core.VerificationBus
import com.jmcomic.android.core.Logx
import com.jmcomic.android.databinding.ActivityWebBinding
import com.jmcomic.android.ui.common.applyTopInset
import org.json.JSONObject
import org.json.JSONTokener

/** Embedded browser used for login and Cloudflare verification; saves cookies. */
class WebLoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebBinding
    private val container get() = (application as JmApp).container
    private val siteId: String by lazy { intent.getStringExtra(EXTRA_SITE_ID).orEmpty() }
    private val url: String by lazy {
        intent.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() }
            ?: container.registry.get(siteId)?.baseUrl.orEmpty()
    }
    private val cookieUrlHint: String by lazy {
        intent.getStringExtra(EXTRA_COOKIE_URL).orEmpty()
    }
    private val handler = Handler(Looper.getMainLooper())
    private var autoSave = false
    private var autoStartedAt = 0L
    private var goodTitleSince = 0L
    private var lastGateClickAt = 0L
    private var saved = false
    private var pageError = false

    private val autoCheckRunnable = object : Runnable {
        override fun run() {
            if (!autoSave || saved || isFinishing) return
            if (pageError) return
            if (SystemClock.elapsedRealtime() - autoStartedAt > 90_000) return
            val probe = "(function(){try{return JSON.stringify({" +
                "title:document.title||''," +
                "body:(document.body&&document.body.innerText?document.body.innerText:'').slice(0,12000)" +
                "})}catch(e){return '{}'}})()"
            binding.web.evaluateJavascript(probe) { raw ->
                if (saved || isFinishing) return@evaluateJavascript
                val decoded = runCatching {
                    JSONTokener(raw.orEmpty()).nextValue() as? String
                }.getOrNull().orEmpty()
                val page = runCatching { JSONObject(decoded) }.getOrNull()
                val title = page?.optString("title").orEmpty().trim()
                val bodyHead = page?.optString("body").orEmpty().trimStart()
                val challenged = CHALLENGE_TITLES.any { title.contains(it, ignoreCase = true) } ||
                    CHALLENGE_BODY_MARKERS.any { bodyHead.contains(it, ignoreCase = true) }
                // A raw JSON API document has no document.title in WebView.
                // Treat a top-level JSON body as a completed page as well.
                val looksJson = bodyHead.startsWith("[") || bodyHead.startsWith("{")
                val good = !challenged && (title.isNotBlank() || looksJson)
                if (siteId == "gyno" && bodyHead.contains("Before entering the gallery", ignoreCase = true)) {
                    // Gynodiversity shows an adult-content gate before its JS
                    // gallery. Complete it once so the site's challenge/session
                    // cookies can be issued; then wait for the real gallery.
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastGateClickAt > 1800) {
                        lastGateClickAt = now
                        goodTitleSince = 0L
                        binding.web.evaluateJavascript(
                            "(function(){var box=Array.from(document.querySelectorAll('input[type=checkbox]'))" +
                                ".find(function(c){var p=c.closest('label')||c.parentElement;" +
                                "return p&&(p.innerText||'').indexOf('I understand')>=0});" +
                                "if(box&&!box.checked)box.click();" +
                                "var e=Array.from(document.querySelectorAll('button,a'))" +
                                ".find(function(x){return (x.innerText||'').trim().toUpperCase()==='ENTER GALLERY'});" +
                                "if(e){e.click();return {checked:box?box.checked:null,clicked:true}}" +
                                "return {checked:box?box.checked:null,clicked:false}})()",
                        ) {}
                        handler.postDelayed(this, 1800)
                        return@evaluateJavascript
                    }
                }
                if (good) {
                    // A managed challenge can render a real-looking page and
                    // finish issuing its cookies a few seconds later. Wait for
                    // stable non-challenge content while keeping WebView alive.
                    val now = SystemClock.elapsedRealtime()
                    if (goodTitleSince == 0L) goodTitleSince = now
                    if (now - goodTitleSince < 3200) {
                        handler.postDelayed(this, 700)
                    } else {
                        saveCookies()
                    }
                } else {
                    goodTitleSince = 0L
                    handler.postDelayed(this, 1500)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        autoSave = intent.getBooleanExtra(EXTRA_AUTO_SAVE, false)
        autoStartedAt = SystemClock.elapsedRealtime()
        binding = ActivityWebBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applyTopInset()
        binding.toolbar.setNavigationOnClickListener { finish() }

        val web = binding.web
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportMultipleWindows(false)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                pageError = false
                goodTitleSince = 0L
            }

            override fun onPageFinished(view: WebView, url: String) {
                binding.progress.visibility = android.view.View.GONE
                if (autoSave) {
                    handler.removeCallbacks(autoCheckRunnable)
                    handler.postDelayed(autoCheckRunnable, 1200)
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: android.webkit.WebResourceRequest,
                error: android.webkit.WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    pageError = true
                    binding.progress.visibility = android.view.View.GONE
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                binding.progress.visibility = android.view.View.VISIBLE
                binding.progress.progress = newProgress
                if (newProgress >= 100) binding.progress.visibility = android.view.View.GONE
            }
        }
        web.loadUrl(url)
        binding.btnSave.setOnClickListener { saveCookies() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    private fun cookieHeaderForAll(vararg urls: String): String {
        val manager = CookieManager.getInstance()
        return urls.filter { it.isNotBlank() }
            .flatMap { each ->
                manager.getCookie(each).orEmpty()
                    .split(';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
            .distinctBy { it.substringBefore('=') }
            .joinToString("; ")
    }

    private fun saveCookies() {
        if (saved) return
        val manager = CookieManager.getInstance()
        val cookieUrl = binding.web.url ?: url
        val urls = linkedSetOf(cookieUrl, url, cookieUrlHint)
            .filter { it.isNotBlank() }
        val pairs = urls.flatMap { each ->
            manager.getCookie(each).orEmpty().split(';').mapNotNull { chunk ->
                val trimmed = chunk.trim()
                val index = trimmed.indexOf('=')
                if (index <= 0) {
                    null
                } else {
                    trimmed.substring(0, index) to trimmed.substring(index + 1)
                }
            }
        }.distinctBy { it.first }
        if (pairs.isEmpty()) {
            if (autoSave) handler.postDelayed(autoCheckRunnable, 1500)
            return
        }
        Logx.d(
            "WebLogin",
            "saving cookies across=$urls names=${pairs.map { it.first }}",
        )
        container.cookies.updateFromWebView(siteId, cookieUrl, pairs)
        if (siteId.isNotBlank()) {
            val ua = binding.web.settings.userAgentString
            if (!ua.isNullOrBlank()) container.settings.setUserAgent(siteId, ua)
        }
        saved = true
        val base = container.registry.get(siteId)?.baseUrl.orEmpty()
        val okhttpNames = container.cookies.cookieHeader(base)
            .split(';')
            .map { it.trim().substringBefore('=') }
            .filter { it.isNotEmpty() }
        Logx.d(
            "WebLogin",
            "okhttp cookie names for $base: $okhttpNames ua=${container.settings.userAgent(siteId).take(48)}",
        )
        VerificationBus.notifyVerified(siteId)
        Toast.makeText(this, getString(R.string.web_cookies_saved, pairs.size), Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoCheckRunnable)
        binding.web.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SITE_ID = "site_id"
        const val EXTRA_URL = "url"
        const val EXTRA_AUTO_SAVE = "auto_save"
        const val EXTRA_COOKIE_URL = "cookie_url"

        private val CHALLENGE_TITLES = listOf(
            "just a moment",
            "attention required",
            "checking your browser",
            "请稍候",
            "请稍等",
        )
        private val CHALLENGE_BODY_MARKERS = listOf(
            "performing security verification",
            "checking your browser",
            "checking if the site connection is secure",
            "verify you are human",
            "verifying you are human",
            "enable javascript and cookies",
        )
    }
}
