package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.Settings
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.net.JmCrypto
import com.jmcomic.android.net.UserAgents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

data class JmDomainResult(
    val domain: String,
    val kind: String,
    val ok: Boolean,
    val latencyMs: Long,
    val error: String = "",
)

data class JmDomainReport(
    val results: List<JmDomainResult>,
    val api: List<String>,
    val html: List<String>,
    val image: List<String>,
)

/**
 * Mirrors jmcomic's domain strategy: probe candidate hosts, persist the
 * reachable ones, and let the client pick the least-failed node.
 */
object JmDomainManager {

    val API_CANDIDATES = listOf(
        "www.cdnutc.club",
        "www.cdnutc.cc",
        "www.cdngwc.net",
        "www.cdngwc.club",
        "www.cdnutc.me",
    )

    val IMAGE_CANDIDATES = listOf(
        "cdn-msp.jmdanjonproxy.vip",
        "cdn-msp2.jmdanjonproxy.vip",
        "cdn-msp.jmdanjonproxy.xyz",
        "cdn-msp12.jmdanjonproxy.xyz",
        "cdn-msp.jmapiproxy3.cc",
        "cdn-msp2.jmapiproxy3.cc",
    )

    val HTML_CANDIDATES = listOf(
        "18comic.vip",
        "18comic.org",
        "18comic-palworld.vip",
        "18comic-c.art",
        "jmcomic1.me",
        "jmcomic.me",
        "18comic-palworld.club",
    )

    internal data class HostSnapshot(val raw: String?, val parsed: List<String>)

    /** Single volatile immutable snapshot prevents torn raw/parsed reads. */
    internal class HostCache {
        @Volatile var snapshot: HostSnapshot = HostSnapshot(null, emptyList())
    }

    private val apiCache = HostCache()
    private val imageCache = HostCache()
    private val htmlCache = HostCache()

    /**
     * Parse a comma-separated host list, falling back to built-ins. Kept pure
     * so the settings string is only split when it actually changed.
     */
    fun parseHosts(raw: String, fallback: List<String>): List<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotBlank() }.ifEmpty { fallback }

    internal fun cached(cache: HostCache, raw: String, fallback: List<String>): List<String> {
        val current = cache.snapshot
        if (current.raw == raw) return current.parsed
        val parsed = parseHosts(raw, fallback)
        cache.snapshot = HostSnapshot(raw, parsed)
        return parsed
    }

    fun apiHosts(settings: Settings): List<String> = cached(apiCache, settings.jmApiDomains, API_CANDIDATES)

    fun imageHosts(settings: Settings): List<String> = cached(imageCache, settings.jmImageDomains, IMAGE_CANDIDATES)

    fun htmlHosts(settings: Settings): List<String> = cached(htmlCache, settings.jmHtmlDomains, HTML_CANDIDATES)

    /** Probe all candidates concurrently. Call from a background dispatcher. */
    suspend fun testAll(http: HttpEngine, settings: Settings): JmDomainReport =
        withContext(Dispatchers.IO) {
            coroutineScope {
                val jobs = mutableListOf<kotlinx.coroutines.Deferred<JmDomainResult>>()
                API_CANDIDATES.forEach { host ->
                    jobs += async { probeApi(http, host) }
                }
                HTML_CANDIDATES.forEach { host ->
                    jobs += async { probeHtml(http, settings, host) }
                }
                IMAGE_CANDIDATES.forEach { host ->
                    jobs += async { probeImage(http, host) }
                }
                val results = jobs.awaitAll()
                val api = results.filter { it.kind == "api" && it.ok }.sortedBy { it.latencyMs }
                    .map { it.domain }.ifEmpty { API_CANDIDATES }
                val html = results.filter { it.kind == "html" && it.ok }.sortedBy { it.latencyMs }
                    .map { it.domain }.ifEmpty { HTML_CANDIDATES }
                val image = results.filter { it.kind == "image" && it.ok }.sortedBy { it.latencyMs }
                    .map { it.domain }.ifEmpty { IMAGE_CANDIDATES }
                settings.jmApiDomains = api.joinToString(",")
                settings.jmHtmlDomains = html.joinToString(",")
                settings.jmImageDomains = image.joinToString(",")
                settings.jmDomainsTestedAt = System.currentTimeMillis()
                JmDomainReport(results, api, html, image)
            }
        }

    private suspend fun probeApi(http: HttpEngine, host: String): JmDomainResult {
        val start = System.currentTimeMillis()
        return try {
            val ts = System.currentTimeMillis() / 1000
            val text = http.getText(
                siteId = "jm",
                url = "https://$host/setting",
                headers = mapOf(
                    "User-Agent" to UserAgents.JM_APP,
                    "Accept" to "*/*",
                    "token" to JmCrypto.token(ts),
                    "tokenparam" to JmCrypto.tokenParam(ts),
                ),
                referer = "https://$host/",
                timeoutSec = 12,
                retries = 0,
            )
            val ok = runCatching { org.json.JSONObject(text).optInt("code", -1) == 200 }
                .getOrDefault(false)
            JmDomainResult(host, "api", ok, System.currentTimeMillis() - start, if (ok) "" else "code!=200")
        } catch (error: Exception) {
            JmDomainResult(host, "api", false, System.currentTimeMillis() - start, error.message.orEmpty())
        }
    }

    private suspend fun probeHtml(http: HttpEngine, settings: Settings, host: String): JmDomainResult {
        val start = System.currentTimeMillis()
        return try {
            val text = http.getText(
                siteId = "jm",
                url = "https://$host/",
                headers = mapOf("User-Agent" to UserAgents.DEFAULT),
                referer = "https://$host/",
                timeoutSec = 12,
                retries = 0,
                accept = "text/html",
            )
            val ok = text.contains("18comic", ignoreCase = true) || text.contains("禁漫", ignoreCase = true)
            JmDomainResult(host, "html", ok, System.currentTimeMillis() - start, if (ok) "" else "unexpected page")
        } catch (error: Exception) {
            JmDomainResult(host, "html", false, System.currentTimeMillis() - start, error.message.orEmpty())
        }
    }

    private suspend fun probeImage(http: HttpEngine, host: String): JmDomainResult {
        val start = System.currentTimeMillis()
        return try {
            http.getBytes(
                siteId = "jm",
                url = "https://$host/media/albums/1_3x4.jpg",
                headers = mapOf("User-Agent" to UserAgents.DEFAULT),
                referer = "https://$host/",
                timeoutSec = 10,
                retries = 0,
            )
            JmDomainResult(host, "image", true, System.currentTimeMillis() - start)
        } catch (error: Exception) {
            Logx.d("JM", "image probe $host failed: ${error.message}")
            JmDomainResult(host, "image", false, System.currentTimeMillis() - start, error.message.orEmpty())
        }
    }
}
