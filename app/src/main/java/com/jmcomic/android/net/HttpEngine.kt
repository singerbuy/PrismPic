package com.jmcomic.android.net

import android.os.SystemClock
import com.jmcomic.android.core.ChallengeException
import com.jmcomic.android.core.VerificationBus
import com.jmcomic.android.core.CancelledException
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.NetworkException
import com.jmcomic.android.core.ParseException
import com.jmcomic.android.core.RateLimitedException
import com.jmcomic.android.core.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Proxy
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.random.Random

/**
 * Transport layer ported from `gallery/http.py`:
 * - per-site rate limiting and retries with backoff
 * - proxy-first routing with a short direct fallback and 45s cooldown
 * - Cloudflare challenge detection
 * - cookie capture (OkHttp CookieJar)
 * - resumable streaming downloads
 */
class HttpEngine(
    private val settings: Settings,
    val cookies: CookieStore,
    val proxy: ProxyController,
) {

    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookies)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        // Shared across all per-route newBuilder() clients so 40 concurrent
        // thumbnail requests reuse TLS connections instead of re-handshaking.
        .connectionPool(ConnectionPool(16, 2, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .dns(IPv4FirstDns)
        .build()

    // Access-ordered LRU: evicting only the eldest client keeps the others'
    // connections warm, unlike clearing the whole map when the cap is hit.
    private val clients = object : LinkedHashMap<String, OkHttpClient>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, OkHttpClient>,
        ): Boolean = size > MAX_CLIENT_CACHE
    }
    private val gates = ConcurrentHashMap<String, RateGate>()

    // -- public API ------------------------------------------------------
    suspend fun getText(
        siteId: String,
        url: String,
        params: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        referer: String = "",
        timeoutSec: Long = 20,
        retries: Int = 3,
        limiterKey: String = siteId,
        limiterIntervalSec: Double? = null,
        accept: String = ACCEPT_HTML,
    ): String {
        val result = requestBytes(
            siteId = siteId,
            url = url,
            method = "GET",
            params = params,
            headers = headers,
            referer = referer,
            timeoutSec = timeoutSec,
            retries = retries,
            limiterKey = limiterKey,
            limiterIntervalSec = limiterIntervalSec,
            accept = accept,
        )
        return result.text
    }

    suspend fun getBytes(
        siteId: String,
        url: String,
        params: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        referer: String = "",
        timeoutSec: Long = 25,
        retries: Int = 2,
        limiterKey: String = "",
        limiterIntervalSec: Double = 0.02,
        accept: String = ACCEPT_IMAGE,
    ): ByteArray {
        return requestBytes(
            siteId = siteId,
            url = url,
            method = "GET",
            params = params,
            headers = headers,
            referer = referer,
            timeoutSec = timeoutSec,
            retries = retries,
            limiterKey = limiterKey.ifBlank { "img:${hostOf(url)}" },
            limiterIntervalSec = limiterIntervalSec,
            accept = accept,
        ).bytes
    }

    suspend fun getJson(
        siteId: String,
        url: String,
        params: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        referer: String = "",
        timeoutSec: Long = 20,
        retries: Int = 3,
        limiterKey: String = siteId,
        limiterIntervalSec: Double? = null,
    ): Any {
        val text = getText(
            siteId = siteId,
            url = url,
            params = params,
            headers = headers,
            referer = referer,
            timeoutSec = timeoutSec,
            retries = retries,
            limiterKey = limiterKey,
            limiterIntervalSec = limiterIntervalSec,
            accept = ACCEPT_JSON,
        )
        return parseJson(text)
    }

    suspend fun postForm(
        siteId: String,
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        referer: String = "",
        timeoutSec: Long = 25,
        retries: Int = 2,
    ): String {
        val encoded = form.entries.joinToString("&") {
            "${java.net.URLEncoder.encode(it.key, "UTF-8")}=${java.net.URLEncoder.encode(it.value, "UTF-8")}"
        }
        return requestBytes(
            siteId = siteId,
            url = url,
            method = "POST",
            params = emptyMap(),
            headers = headers,
            referer = referer,
            timeoutSec = timeoutSec,
            retries = retries,
            limiterKey = siteId,
            limiterIntervalSec = null,
            accept = ACCEPT_JSON,
            formBody = encoded,
        ).text
    }

    /** POST a JSON body (used by E-Hentai's api.php). */
    suspend fun postJson(
        siteId: String,
        url: String,
        json: String,
        headers: Map<String, String> = emptyMap(),
        referer: String = "",
        timeoutSec: Long = 25,
        retries: Int = 1,
        limiterKey: String = siteId,
        limiterIntervalSec: Double? = null,
    ): String {
        return requestBytes(
            siteId = siteId,
            url = url,
            method = "POST",
            params = emptyMap(),
            headers = headers + mapOf("Content-Type" to "application/json"),
            referer = referer,
            timeoutSec = timeoutSec,
            retries = retries,
            limiterKey = limiterKey,
            limiterIntervalSec = limiterIntervalSec,
            accept = ACCEPT_JSON,
            formBody = json,
        ).text
    }

    /** Streaming download with optional HTTP Range resume. Returns bytes written. */
    suspend fun download(
        siteId: String,
        url: String,
        destination: File,
        referer: String = "",
        headers: Map<String, String> = emptyMap(),
        resume: Boolean = true,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): Long = withContext(Dispatchers.IO) {
        cookies.registerSiteHost(siteId, url)
        val existing = if (resume && destination.exists()) destination.length() else 0L
        val httpUrl = url.toHttpUrlOrNull() ?: throw NetworkException("无效的下载地址")
        val requestBuilder = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", settings.userAgent(siteId))
            .header("Accept-Language", UserAgents.LANGUAGE)
            .header("Accept", ACCEPT_IMAGE)
        if (referer.isNotEmpty()) requestBuilder.header("Referer", referer)
        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) requestBuilder.header(k, v) }
        if (existing > 0) requestBuilder.header("Range", "bytes=$existing-")

        var lastError: Exception? = null
        val routes = proxy.routesFor(url)
        for ((index, proxyValue) in routes.withIndex()) {
            coroutineContext.ensureActive()
            val client = clientFor(proxyValue, 120)
            try {
                val call = client.newCall(requestBuilder.build())
                val response = call.await()
                response.use { resp ->
                    if (resp.code == 416) {
                        proxy.report(url, proxyValue != null, true)
                        return@withContext existing
                    }
                    if (resp.code >= 400) {
                        proxy.report(url, proxyValue != null, false)
                        throw NetworkException("HTTP ${resp.code}")
                    }
                    proxy.report(url, proxyValue != null, true)
                    val append = resp.code == 206 && existing > 0
                    if (!append && destination.exists()) destination.delete()
                    destination.parentFile?.mkdirs()
                    val body = resp.body ?: throw NetworkException("响应为空")
                    val total = DownloadProgress.totalBytes(existing, append, body.contentLength())
                    var written = if (append) existing else 0L
                    body.byteStream().use { input ->
                        FileOutputStream(destination, append).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var lastReport = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                written += read
                                if (DownloadLimits.exceedsLimit(written)) {
                                    throw NetworkException("文件过大，已取消下载", noRetry = true)
                                }
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastReport > 180) {
                                    lastReport = now
                                    onProgress(written, total)
                                }
                            }
                            output.flush()
                        }
                    }
                    onProgress(written, total)
                    return@withContext written
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                if (error is NetworkException && error.noRetry) {
                    runCatching { destination.delete() }
                    throw error
                }
                lastError = error
                proxy.report(url, proxyValue != null, false)
                Logx.w("Http", "download failed via ${if (proxyValue != null) "proxy" else "direct"}: ${error.message}")
            }
        }
        throw NetworkException("下载失败：${lastError?.message ?: "未知错误"}", lastError)
    }

    // -- core request ----------------------------------------------------
    private suspend fun requestBytes(
        siteId: String,
        url: String,
        method: String,
        params: Map<String, String>,
        headers: Map<String, String>,
        referer: String,
        timeoutSec: Long,
        retries: Int,
        limiterKey: String,
        limiterIntervalSec: Double?,
        accept: String,
        formBody: String? = null,
    ): HttpResult {
        if (url.isBlank()) throw NetworkException("请求地址为空")
        cookies.registerSiteHost(siteId, url)
        val builder = url.toHttpUrlOrNull()?.newBuilder() ?: throw NetworkException("无效地址：$url")
        params.forEach { (key, value) -> if (value.isNotEmpty()) builder.addQueryParameter(key, value) }
        val httpUrl = builder.build()
        val fullUrl = httpUrl.toString()

        val gate = gates.getOrPut(limiterKey) { RateGate() }
        if (limiterIntervalSec != null) gate.intervalSec = limiterIntervalSec

        val body = formBody?.toRequestBody("application/x-www-form-urlencoded".toMediaTypeOrNull())
        var lastError: Exception? = null
        val attempts = max(1, retries + 1)
        for (attempt in 0 until attempts) {
            coroutineContext.ensureActive()
            gate.acquire()
            val routes = proxy.routesFor(fullUrl)
            var rateLimited = false
            for ((index, proxyValue) in routes.withIndex()) {
                coroutineContext.ensureActive()
                val request = Request.Builder()
                    .url(httpUrl)
                    .header("User-Agent", settings.userAgent(siteId))
                    .header("Accept-Language", UserAgents.LANGUAGE)
                    .header("Accept", accept)
                    .apply {
                        if (referer.isNotEmpty()) header("Referer", referer)
                        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) }
                        if (method == "POST") {
                            this.method("POST", body ?: ByteArray(0).toRequestBody())
                        } else {
                            get()
                        }
                    }
                    .build()
                val client = clientFor(proxyValue, timeoutSec)
                try {
                    val response = client.newCall(request).await()
                    val result = response.use { resp ->
                        val bytes = withContext(Dispatchers.IO) {
                            val stream = resp.body?.byteStream() ?: return@withContext ByteArray(0)
                            stream.use { BoundedStreams.readLimited(it, MAX_BODY.toInt()) }
                        }
                        HttpResult(
                            status = resp.code,
                            bytes = bytes,
                            contentType = resp.header("Content-Type").orEmpty(),
                            finalUrl = resp.request.url.toString(),
                            cfMitigated = resp.header("cf-mitigated") != null,
                            retryAfter = resp.header("Retry-After")?.toIntOrNull(),
                        )
                    }
                    if (result.status >= 500) {
                        proxy.report(fullUrl, proxyValue != null, false)
                        lastError = NetworkException("$siteId 返回 HTTP ${result.status}")
                        if (index < routes.size - 1) continue
                        break
                    }
                    proxy.report(fullUrl, proxyValue != null, true)
                    if (result.status == 429) {
                        val wait = (result.retryAfter ?: 2).coerceIn(1, 15)
                        gate.penalize(wait.toDouble())
                        rateLimited = true
                        lastError = RateLimitedException("$siteId 请求过于频繁，请稍后再试", wait)
                        if (attempt < attempts - 1) break
                        throw (lastError ?: RateLimitedException("$siteId 请求过于频繁，请稍后再试", wait))
                    }
                    if (isChallenge(result)) {
                        VerificationBus.request(siteId, result.finalUrl)
                        throw ChallengeException(
                            siteId = siteId,
                            challengedUrl = result.finalUrl,
                            message = "$siteId 要求人机验证（Cloudflare），请打开网页完成验证后重试",
                        )
                    }
                    if (result.status == 404 || result.status == 410) {
                        // The resource does not exist on this URL; switching proxy
                        // routes or retrying cannot fix it and only delays callers
                        // (e.g. Gelbooru thumbnail fallback to /thumbnails/).
                        proxy.report(fullUrl, proxyValue != null, true)
                        throw NetworkException("$siteId 返回 HTTP ${result.status}", noRetry = true)
                    }
                    if (result.status >= 400) {
                        throw NetworkException("$siteId 返回 HTTP ${result.status}")
                    }
                    if (result.bytes.size > MAX_BODY) {
                        throw NetworkException("$siteId 返回内容过大")
                    }
                    return result
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (challenge: ChallengeException) {
                    throw challenge
                } catch (limited: RateLimitedException) {
                    throw limited
                } catch (error: Exception) {
                    if ((error as? NetworkException)?.noRetry == true) throw error
                    lastError = error
                    proxy.report(fullUrl, proxyValue != null, false)
                    Logx.w(
                        "Http",
                        "request failed site=$siteId url=$fullUrl route=${if (proxyValue != null) "proxy" else "direct"} err=${error.message}",
                    )
                    if (index < routes.size - 1) continue
                }
            }
            if (attempt < attempts - 1 && !rateLimited) {
                val backoff = 600L * (attempt + 1) + Random.nextLong(0L, 400L)
                kotlinx.coroutines.delay(backoff)
            }
        }
        throw when (val error = lastError) {
            is RateLimitedException -> error
            is ChallengeException -> error
            is NetworkException -> error
            null -> NetworkException("$siteId 请求失败")
            else -> NetworkException("$siteId 请求失败：${error.message}", error)
        }
    }

    // -- helpers ---------------------------------------------------------
    private fun clientFor(proxyValue: Proxy?, timeoutSec: Long): OkHttpClient {
        val key = "${proxyValue?.address()}|${proxyValue?.type()}|${timeoutSec}s"
        synchronized(clients) { clients[key] }?.let { return it }
        // Per-route clients share baseClient's connection pool and dispatcher;
        // the access-ordered LRU cap keeps proxy/timeout churn bounded without
        // dropping every in-flight client at once.
        val builder = baseClient.newBuilder()
            .callTimeout(timeoutSec, TimeUnit.SECONDS)
            .connectTimeout(minOf(timeoutSec, 15), TimeUnit.SECONDS)
            .readTimeout(maxOf(10L, timeoutSec), TimeUnit.SECONDS)
        if (proxyValue != null) {
            builder.proxy(proxyValue)
            proxy.credentials()?.let { (user, pass) ->
                builder.proxyAuthenticator { _, response ->
                    if (response.code == 407) {
                        val credential = Credentials.basic(user, pass)
                        response.request.newBuilder().header("Proxy-Authorization", credential).build()
                    } else {
                        null
                    }
                }
            }
        } else {
            // Explicitly bypass OkHttp's default ProxySelector for "direct".
            builder.proxy(Proxy.NO_PROXY)
        }
        val built = builder.build()
        synchronized(clients) {
            return clients.getOrPut(key) { built }
        }
    }

    private fun isChallenge(result: HttpResult): Boolean {
        if (result.status !in CHALLENGE_STATUS && result.status != 200) return false
        if (result.cfMitigated) return true
        // Some CDNs answer a bare 403 to non-browser clients; that is usually
        // the same Cloudflare/hotlink gate and can be solved in the WebView.
        if (result.status == 403 && result.bytes.isEmpty()) return true
        val type = result.contentType.lowercase(Locale.ROOT)
        if (!(type.contains("html") || type.contains("text"))) return false
        if (result.status == 200 && !type.contains("html")) return false
        val text = String(result.bytes, 0, minOf(result.bytes.size, 200_000), Charsets.UTF_8)
            .lowercase(Locale.ROOT)
        return CHALLENGE_MARKERS.any { text.contains(it) }
    }

    fun parseJson(text: String): Any {
        val trimmed = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return try {
            when {
                trimmed.startsWith("{") -> JSONObject(trimmed)
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> throw ParseException("返回内容不是 JSON")
            }
        } catch (error: Exception) {
            throw ParseException("站点返回了无法解析的内容", error)
        }
    }

    fun imageHeaders(siteId: String): Map<String, String> = mapOf(
        "User-Agent" to settings.userAgent(siteId),
        "Accept" to ACCEPT_IMAGE,
        "Accept-Language" to UserAgents.LANGUAGE,
    )

    /** Headers for ExoPlayer / WebView media requests (cookies included). */
    fun mediaHeaders(siteId: String, url: String, referer: String = ""): Map<String, String> {
        val headers = mutableMapOf(
            "User-Agent" to settings.userAgent(siteId),
            "Accept" to "*/*",
            "Accept-Language" to UserAgents.LANGUAGE,
        )
        if (referer.isNotEmpty()) headers["Referer"] = referer
        val cookie = cookies.cookieHeader(url)
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        return headers
    }

    fun hostOf(url: String): String =
        url.toHttpUrlOrNull()?.host.orEmpty()

    private data class HttpResult(
        val status: Int,
        val bytes: ByteArray,
        val contentType: String,
        val finalUrl: String,
        val cfMitigated: Boolean,
        val retryAfter: Int?,
    ) {
        val text: String get() = String(bytes, Charsets.UTF_8)
    }

    private class RateGate {
        @Volatile
        var intervalSec: Double = 0.6
        private var nextAt: Long = 0L
        private val mutex = Mutex()

        suspend fun acquire() {
            mutex.withLock {
                val now = SystemClock.elapsedRealtime()
                val wait = nextAt - now
                if (wait > 0) kotlinx.coroutines.delay(wait)
                nextAt = max(SystemClock.elapsedRealtime(), nextAt) + (intervalSec * 1000).toLong()
            }
        }

        suspend fun penalize(seconds: Double) {
            mutex.withLock {
                nextAt = max(nextAt, SystemClock.elapsedRealtime() + (seconds * 1000).toLong())
            }
        }
    }

    companion object {
        /**
         * Emulator/NAT and some home networks advertise broken IPv6 routes; the
         * desktop client never needed this, but Android devices often do.
         */
        private object IPv4FirstDns : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = Dns.SYSTEM.lookup(hostname)
                val ipv4 = addresses.filterIsInstance<Inet4Address>()
                return if (ipv4.isNotEmpty()) ipv4 else addresses
            }
        }

        const val ACCEPT_HTML =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
        const val ACCEPT_JSON = "application/json, text/plain, */*"
        const val ACCEPT_IMAGE = "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"

        private const val MAX_BODY = 64L * 1024 * 1024
        private const val MAX_CLIENT_CACHE = 24
        private val CHALLENGE_STATUS = setOf(403, 503, 521, 522, 523, 524)
        private val CHALLENGE_MARKERS = listOf(
            "just a moment",
            "cf-challenge",
            "cf_chl_",
            "__cf_chl",
            "attention required",
            "enable javascript and cookies",
            "checking your browser",
        )

        /** Default per-site metadata intervals (seconds), from the desktop client. */
        val DEFAULT_INTERVALS = mapOf(
            "yande" to 0.9,
            "konachan" to 0.9,
            "danbooru" to 0.3,
            "gelbooru" to 1.1,
            "wallhaven" to 0.45,
            "jm" to 0.5,
        )
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWith(Result.failure(e))
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) {
                continuation.resumeWith(Result.success(response))
            } else {
                response.close()
            }
        }
    })
}
