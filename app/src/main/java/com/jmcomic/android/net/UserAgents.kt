package com.jmcomic.android.net

import java.util.Locale

/** Desktop gallery default (Chrome/140 on Windows) kept for site compatibility. */
object UserAgents {
    const val DEFAULT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    const val MOBILE =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"

    const val JM_APP =
        "Mozilla/5.0 (Linux; Android 9; V1938CT Build/PQ3A.190705.11211812; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36"

    const val LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8"

    fun normalize(value: String?): String =
        value?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT
}

enum class ProxyMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    MANUAL("manual", "手动代理"),
    OFF("off", "不使用代理");

    companion object {
        fun fromKey(key: String?): ProxyMode =
            entries.firstOrNull { it.key == key?.lowercase(Locale.ROOT) } ?: SYSTEM
    }
}

/** Resolved proxy route, mirroring `gallery.proxy.ProxyConfig`. */
data class ProxyInfo(
    val mode: ProxyMode = ProxyMode.SYSTEM,
    val http: String = "",
    val https: String = "",
    val bypass: List<String> = emptyList(),
    val source: String = "",
) {
    val enabled: Boolean get() = http.isNotEmpty() || https.isNotEmpty()
    val primaryUrl: String get() = https.ifEmpty { http }

    val fingerprint: String get() = "$mode|$http|$https|${bypass.joinToString(",")}"

    fun describe(): String = when {
        enabled -> {
            val suffix = if (source.isNotEmpty()) "（$source）" else ""
            primaryUrl + suffix
        }
        mode == ProxyMode.OFF -> "不使用代理"
        mode == ProxyMode.MANUAL -> "手动代理未填写地址"
        else -> "直连（未发现系统代理）"
    }
}
