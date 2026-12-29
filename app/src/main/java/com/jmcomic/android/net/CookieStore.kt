package com.jmcomic.android.net

import android.content.Context
import android.net.Uri
import com.jmcomic.android.core.Logx
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Domain/path aware cookie store shared by OkHttp, the embedded WebView and
 * ExoPlayer. On-disk layout stays compatible with the desktop client:
 *
 * ```json
 * {"sites": {"yande": {"cookies": {"k": "v"},
 *                      "items": [{"name","value","domain","path","secure","expires"}],
 *                      "updated_at": 0}}}
 * ```
 */
class CookieStore(context: Context) : CookieJar {

    private data class Record(
        val siteId: String,
        val name: String,
        val value: String,
        val domain: String,
        val path: String,
        val secure: Boolean,
        val expires: Long,
        val hostOnly: Boolean,
    )

    private val file = File(context.filesDir, "gallery/cookies.json")
    private val records = mutableListOf<Record>()
    private val hostToSite = ConcurrentHashMap<String, String>()
    private val lock = Any()

    init {
        load()
    }

    // -- site association ------------------------------------------------
    fun registerSiteHost(siteId: String, url: String) {
        val host = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase() ?: return
        if (host.isNotEmpty()) hostToSite[host] = siteId
    }

    private fun siteForHost(host: String?): String {
        val key = host?.lowercase().orEmpty()
        hostToSite[key]?.let { return it }
        // Fall back to the registrable domain so CDN cookies still group sanely.
        val root = rootDomain(key)
        hostToSite.entries.firstOrNull { it.key == root || it.key.endsWith(".$root") }?.let {
            return it.value
        }
        return root.ifBlank { "unknown" }
    }

    // -- CookieJar -------------------------------------------------------
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis() / 1000
        val result = mutableListOf<Cookie>()
        synchronized(lock) {
            records.forEach { record ->
                if (record.expires in 1 until now) return@forEach
                val cookie = runCatching { toCookie(record) }.getOrNull() ?: return@forEach
                if (cookie.matches(url)) result.add(cookie)
            }
        }
        return result
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val siteId = siteForHost(url.host)
        var changed = false
        synchronized(lock) {
            cookies.forEach { cookie ->
                val record = Record(
                    siteId = siteId,
                    name = cookie.name,
                    value = cookie.value,
                    domain = cookie.domain,
                    path = cookie.path,
                    secure = cookie.secure,
                    expires = cookie.expiresAt / 1000,
                    hostOnly = cookie.hostOnly,
                )
                val index = records.indexOfFirst {
                    it.siteId == record.siteId &&
                        it.name == record.name &&
                        it.domain.equals(record.domain, ignoreCase = true) &&
                        it.path == record.path
                }
                if (index >= 0) records[index] = record else records.add(record)
                changed = true
            }
            if (changed) saveLocked()
        }
    }

    // -- direct access ---------------------------------------------------
    fun cookiesForSite(siteId: String): List<Cookie> {
        synchronized(lock) {
            return records.filter { it.siteId == siteId }.mapNotNull {
                runCatching { toCookie(it) }.getOrNull()
            }
        }
    }

    fun cookieHeader(url: String): String {
        val httpUrl = url.toHttpUrlOrNull() ?: return ""
        return loadForRequest(httpUrl).joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun put(siteId: String, name: String, value: String, domain: String = "", path: String = "/", secure: Boolean = false) {
        synchronized(lock) {
            val hostOnly = domain.isBlank()
            val effectiveDomain = domain.ifBlank { siteId }.removePrefix(".")
            val record = Record(
                siteId = siteId,
                name = name,
                value = value,
                domain = effectiveDomain,
                path = path,
                secure = secure,
                expires = 0L,
                hostOnly = hostOnly,
            )
            val index = records.indexOfFirst {
                it.siteId == siteId && it.name == name &&
                    it.domain.equals(effectiveDomain, ignoreCase = true) && it.path == path
            }
            if (index >= 0) records[index] = record else records.add(record)
            saveLocked()
        }
    }

    /** Merge cookies captured by the WebView (login / Cloudflare clearance). */
    fun updateFromWebView(siteId: String, url: String, cookies: List<Pair<String, String>>) {
        if (cookies.isEmpty()) return
        val host = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase().orEmpty()
        val root = rootDomain(host)
        if (root.isBlank()) return
        synchronized(lock) {
            cookies.forEach { (name, value) ->
                if (name.isBlank()) return@forEach
                val record = Record(
                    siteId = siteId,
                    name = name,
                    value = value,
                    // OkHttp's Cookie.Builder rejects a leading dot; store the
                    // canonical registrable domain and let domain-matching cover
                    // all subdomains (api./oimages./opreviews.).
                    domain = root,
                    path = "/",
                    secure = true,
                    expires = 0L,
                    hostOnly = false,
                )
                val index = records.indexOfFirst { it.siteId == siteId && it.name == name }
                if (index >= 0) records[index] = record else records.add(record)
            }
            saveLocked()
        }
        Logx.d("CookieStore", "webview cookies merged for $siteId: ${cookies.size}")
    }

    fun clearSite(siteId: String) {
        synchronized(lock) {
            records.removeAll { it.siteId == siteId }
            saveLocked()
        }
    }

    fun clearAll() {
        synchronized(lock) {
            records.clear()
            saveLocked()
        }
    }

    fun countForSite(siteId: String): Int = synchronized(lock) { records.count { it.siteId == siteId } }

    // -- conversion ------------------------------------------------------
    private fun toCookie(record: Record): Cookie {
        val domain = record.domain.removePrefix(".").trim()
        require(domain.isNotEmpty()) { "empty cookie domain" }
        val builder = Cookie.Builder()
            .name(record.name)
            .value(record.value)
            .path(record.path.ifBlank { "/" })
        if (record.hostOnly) {
            builder.hostOnlyDomain(domain)
        } else {
            builder.domain(domain)
        }
        if (record.secure) builder.secure()
        if (record.expires > 0) builder.expiresAt(record.expires * 1000)
        return builder.build()
    }

    // -- persistence -----------------------------------------------------
    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val sites = root.optJSONObject("sites") ?: return@runCatching
            synchronized(lock) {
                records.clear()
                sites.keys().forEach { siteId ->
                    val payload = sites.optJSONObject(siteId) ?: return@forEach
                    val items = payload.optJSONArray("items")
                    if (items != null) {
                        for (i in 0 until items.length()) {
                            val item = items.optJSONObject(i) ?: continue
                            val name = item.optString("name")
                            if (name.isBlank()) continue
                            records.add(
                                Record(
                                    siteId = siteId,
                                    name = name,
                                    value = item.optString("value"),
                                    domain = item.optString("domain").ifBlank { siteId }.removePrefix("."),
                                    path = item.optString("path", "/"),
                                    secure = item.optBoolean("secure", false),
                                    expires = item.optLong("expires", 0L),
                                    hostOnly = item.optBoolean("host_only", item.optString("domain").isBlank()),
                                )
                            )
                        }
                    } else {
                        // Legacy flat map.
                        payload.optJSONObject("cookies")?.let { flat ->
                            flat.keys().forEach { name ->
                                records.add(
                                    Record(
                                        siteId = siteId,
                                        name = name,
                                        value = flat.optString(name),
                                        domain = siteId,
                                        path = "/",
                                        secure = false,
                                        expires = 0L,
                                        hostOnly = true,
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }.onFailure { Logx.w("CookieStore", "load failed", it) }
    }

    private fun saveLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            val sites = JSONObject()
            records.groupBy { it.siteId }.forEach { (siteId, items) ->
                val payload = JSONObject()
                val flat = JSONObject()
                val array = JSONArray()
                items.forEach { record ->
                    flat.put(record.name, record.value)
                    array.put(
                        JSONObject().apply {
                            put("name", record.name)
                            put("value", record.value)
                            put("domain", record.domain)
                            put("path", record.path)
                            put("secure", record.secure)
                            put("expires", record.expires)
                            put("host_only", record.hostOnly)
                        }
                    )
                }
                payload.put("cookies", flat)
                payload.put("items", array)
                payload.put("updated_at", System.currentTimeMillis() / 1000.0)
                sites.put(siteId, payload)
            }
            val root = JSONObject().put("sites", sites)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(root.toString(2), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString(2), Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { Logx.w("CookieStore", "save failed", it) }
    }

    companion object {
        private val MULTI_PART = setOf(
            "co.uk", "org.uk", "ac.uk", "com.cn", "net.cn", "org.cn",
            "com.au", "net.au", "co.jp", "co.kr", "com.br", "com.tw", "com.hk",
        )

        fun rootDomain(host: String): String {
            val clean = host.lowercase().trim('.')
            if (clean.isEmpty()) return ""
            if (clean.matches(Regex("^[0-9.]+$"))) return clean
            val parts = clean.split('.').filter { it.isNotEmpty() }
            if (parts.size <= 2) return parts.joinToString(".")
            val lastTwo = parts.takeLast(2).joinToString(".")
            return if (lastTwo in MULTI_PART) parts.takeLast(3).joinToString(".") else lastTwo
        }
    }
}
