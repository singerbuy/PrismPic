package com.jmcomic.android.net

import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves the effective proxy route the same way the desktop client does:
 * manual override -> off -> system proxy -> direct. Route memory only downgrades
 * after an actual failure and never lets "direct worked once" steal traffic from
 * an explicitly enabled proxy.
 */
class ProxyController(private val settings: Settings) {

    private data class HostRoute(
        var proxyFailUntil: Long = 0L,
        var directFailUntil: Long = 0L,
        var proxyFails: Int = 0,
        var directFails: Int = 0,
    )

    private val routes = ConcurrentHashMap<String, HostRoute>()
    private val mutableState = MutableStateFlow(ProxyInfo())

    @Volatile
    private var cached: ProxyInfo = ProxyInfo()

    @Volatile
    private var cachedAt: Long = 0L

    @Volatile
    private var generation: Int = 0

    val state: StateFlow<ProxyInfo> = mutableState

    fun refresh(): ProxyInfo {
        val info = resolve()
        if (info.fingerprint != cached.fingerprint) {
            generation++
            routes.clear()
            Logx.i("Proxy", "route changed -> ${info.describe()}")
        }
        cached = info
        cachedAt = System.currentTimeMillis()
        mutableState.value = info
        return info
    }

    private fun current(): ProxyInfo {
        val now = System.currentTimeMillis()
        if (now - cachedAt > 2_000L) refresh()
        return cached
    }

    fun describe(): String = current().describe()

    // -- route planning --------------------------------------------------
    fun routesFor(url: String): List<Proxy?> {
        val info = current()
        val host = hostOf(url)
        if (host.isNotEmpty() && bypassed(host)) return listOf(null)
        if (!info.enabled) return listOf(null)
        val proxy = proxyFrom(info) ?: return listOf(null)
        if (info.mode == ProxyMode.MANUAL) return listOf(proxy)
        if (!settings.proxyFallback) return listOf(proxy)
        val state = routes.getOrPut(host) { HostRoute() }
        val now = System.currentTimeMillis()
        return if (now < state.proxyFailUntil) listOf(null, proxy) else listOf(proxy, null)
    }

    fun report(url: String, viaProxy: Boolean, ok: Boolean) {
        val host = hostOf(url)
        if (host.isEmpty()) return
        val state = routes.getOrPut(host) { HostRoute() }
        val now = System.currentTimeMillis()
        if (viaProxy) {
            if (ok) state.proxyFailUntil = 0L else {
                state.proxyFails++
                state.proxyFailUntil = now + 45_000L
            }
        } else {
            if (ok) state.directFailUntil = 0L else {
                state.directFails++
                state.directFailUntil = now + 45_000L
            }
        }
    }

    fun forgetRoutes() {
        routes.clear()
    }

    fun proxyFrom(info: ProxyInfo): Proxy? {
        val url = info.primaryUrl
        if (url.isEmpty()) return null
        return parseProxy(url)
    }

    /** System proxy for one URL (falls back to null / direct). */
    private fun systemProxyFor(url: String): Proxy? {
        return try {
            val selector = ProxySelector.getDefault() ?: return null
            val uri = URI(url)
            val selected = selector.select(uri).firstOrNull() ?: return null
            if (selected.type() == Proxy.Type.DIRECT) null else selected
        } catch (error: Exception) {
            Logx.d("Proxy", "system proxy lookup failed: ${error.message}")
            null
        }
    }

    // -- resolution ------------------------------------------------------
    private fun resolve(): ProxyInfo {
        when (settings.proxyMode) {
            ProxyMode.OFF -> return ProxyInfo(mode = ProxyMode.OFF, source = "设置")
            ProxyMode.MANUAL -> {
                val raw = settings.proxyUrl.trim()
                if (raw.isEmpty()) {
                    return ProxyInfo(mode = ProxyMode.MANUAL, source = "手动（未填写地址）")
                }
                val normalized = normalize(raw)
                return ProxyInfo(
                    mode = ProxyMode.MANUAL,
                    http = normalized,
                    https = normalized,
                    bypass = splitBypass(settings.proxyBypass),
                    source = "手动设置",
                )
            }
            ProxyMode.SYSTEM -> {
                val sample = "https://www.google.com/"
                val proxy = systemProxyFor(sample)
                if (proxy != null) {
                    val address = proxy.address() as? InetSocketAddress
                    if (address != null) {
                        val scheme = if (proxy.type() == Proxy.Type.SOCKS) "socks5" else "http"
                        val url = "$scheme://${address.hostString}:${address.port}"
                        return ProxyInfo(
                            mode = ProxyMode.SYSTEM,
                            http = url,
                            https = url,
                            bypass = splitBypass(settings.proxyBypass),
                            source = "系统代理",
                        )
                    }
                }
                return ProxyInfo(mode = ProxyMode.SYSTEM, source = "系统")
            }
        }
    }

    // -- helpers ---------------------------------------------------------
    fun bypassed(host: String): Boolean {
        val value = host.lowercase(Locale.ROOT).trim('.')
        if (value.isEmpty()) return true
        if (value == "localhost" || value == "127.0.0.1" || value == "::1" || value == "0.0.0.0") return true
        if (value.endsWith(".local")) return true
        val info = current()
        for (pattern in info.bypass) {
            val cleaned = pattern.trim().lowercase(Locale.ROOT)
            if (cleaned.isEmpty()) continue
            if (cleaned == "<local>") {
                if (!value.contains('.')) return true
                continue
            }
            if (cleaned.startsWith("*.")) {
                val suffix = cleaned.substring(1)
                if (value == cleaned.substring(2) || value.endsWith(suffix)) return true
                continue
            }
            if (cleaned.any { it == '*' || it == '?' || it == '[' }) {
                if (glob(cleaned, value)) return true
                continue
            }
            if (value == cleaned || value.endsWith(".$cleaned")) return true
        }
        return false
    }

    private fun glob(pattern: String, value: String): Boolean {
        val regex = buildString {
            append("^")
            pattern.forEach { ch ->
                when (ch) {
                    '*' -> append(".*")
                    '?' -> append(".")
                    else -> append(Regex.escape(ch.toString()))
                }
            }
            append('$')
        }
        return Regex(regex).matches(value)
    }

    private fun normalize(value: String): String {
        if (value.contains("://")) return value
        return if (value.startsWith("socks")) "socks5://$value" else "http://$value"
    }

    private fun splitBypass(raw: String): List<String> =
        raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

    private fun parseProxy(url: String): Proxy? {
        return try {
            val uri = URI(url)
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else {
                if (uri.scheme.lowercase(Locale.ROOT).startsWith("socks")) 1080 else 8080
            }
            val type = if (uri.scheme.lowercase(Locale.ROOT).startsWith("socks")) {
                Proxy.Type.SOCKS
            } else {
                Proxy.Type.HTTP
            }
            Proxy(type, InetSocketAddress(host, port))
        } catch (error: Exception) {
            Logx.w("Proxy", "bad proxy url $url", error)
            null
        }
    }

    fun credentials(): Pair<String, String>? {
        val url = current().primaryUrl
        if (url.isEmpty()) return null
        return try {
            val uri = URI(url)
            val userInfo = uri.userInfo ?: return null
            val parts = userInfo.split(':', limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else parts[0] to ""
        } catch (_: Exception) {
            null
        }
    }

    private fun hostOf(url: String): String =
        runCatching { URI(url).host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
}
