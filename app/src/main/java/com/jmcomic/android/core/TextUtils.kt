package com.jmcomic.android.core

import android.net.Uri
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

/** Pure helpers ported from the desktop gallery helpers (`base.py`, `downloads.py`). */
object TextUtils {

    private val ILLEGAL = Regex("[<>:\"/\\\\|?*\\u0000-\\u001f]")
    private val WHITESPACE = Regex("\\s+")
    private val SAFE_POST_ID = Regex("[^0-9A-Za-z_-]")
    private val EXT_IN_URL = Regex("\\.([A-Za-z0-9]{2,5})(?:$|[?#])")
    private val HTML_BR = Regex("(?i)<br\\s*/?>")
    private val HTML_TAG = Regex("<[^>]+>")
    private val MULTI_NEWLINE = Regex("\\n{3,}")
    private val JM_ID = Regex("^(?i)(?:JM)?(\\d{3,9})$")
    private val JM_URL_ID = Regex("/(?:album|photo)/(\\d+)")
    private val RESERVED = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif")
    private val VIDEO_EXTS = setOf("mp4", "webm", "mov", "m4v", "mkv", "ts", "m3u8")

    fun safeName(value: String, maxLength: Int = 96, fallback: String = "未命名"): String {
        var clean = ILLEGAL.replace(value, "_").trim().trim('.')
        clean = WHITESPACE.replace(clean, " ")
        if (clean.isEmpty()) clean = fallback
        if (clean.uppercase(Locale.ROOT).split('.').first() in RESERVED) clean = "_$clean"
        if (clean.length > maxLength) clean = clean.take(maxLength).trimEnd(' ', '.')
        return clean.ifBlank { fallback }
    }

    fun safePostId(value: String): String {
        val cleaned = SAFE_POST_ID.replace(value, "").trim('.', '_', '-')
        return cleaned.take(80).ifBlank { "unknown" }
    }

    fun extFromUrl(url: String, fallback: String = "jpg"): String {
        val path = runCatching { Uri.parse(url).path }.getOrNull().orEmpty()
        var ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext == "jpeg") ext = "jpg"
        if (ext in IMAGE_EXTS || ext in VIDEO_EXTS) return ext
        val match = EXT_IN_URL.find(url)
        ext = match?.groupValues?.get(1)?.lowercase(Locale.ROOT).orEmpty()
        if (ext == "jpeg") ext = "jpg"
        return if (ext in IMAGE_EXTS || ext in VIDEO_EXTS) ext else fallback
    }

    fun isVideoExt(ext: String): Boolean = ext.lowercase(Locale.ROOT).lstripDot() in VIDEO_EXTS

    fun isImageExt(ext: String): Boolean = ext.lowercase(Locale.ROOT).lstripDot() in IMAGE_EXTS

    private fun String.lstripDot(): String = removePrefix(".")

    fun absoluteUrl(base: String, value: String): String {
        val text = value.trim()
        if (text.isEmpty()) return ""
        if (text.startsWith("//")) return "https:$text"
        if (text.startsWith("http://") || text.startsWith("https://")) return text
        if (base.isEmpty()) return text
        return runCatching { Uri.parse(base).buildUpon().appendEncodedPath(text).build().toString() }
            .getOrDefault(text)
    }

    /** URL-resolution that keeps query strings intact (unlike appendEncodedPath). */
    fun resolve(base: String, value: String): String {
        val text = value.trim()
        if (text.isEmpty()) return ""
        if (text.startsWith("//")) return "https:$text"
        if (text.startsWith("http://") || text.startsWith("https://")) return text
        if (base.isEmpty()) return text
        return try {
            val b = java.net.URI(base)
            b.resolve(text).toString()
        } catch (_: Exception) {
            text
        }
    }

    fun buildUrl(base: String, path: String, params: Map<String, String> = emptyMap()): String {
        val url = if (path.startsWith("http://") || path.startsWith("https://")) {
            path
        } else {
            base.trimEnd('/') + "/" + path.trimStart('/')
        }
        if (params.isEmpty()) return url
        val query = params.entries
            .filter { it.value.isNotEmpty() }
            .joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        if (query.isEmpty()) return url
        return url + (if (url.contains('?')) "&" else "?") + query
    }

    fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun splitTags(value: Any?): List<String> {
        return when (value) {
            null -> emptyList()
            is Iterable<*> -> value.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.distinct()
            is Array<*> -> value.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.distinct()
            else -> {
                val text = value.toString().trim()
                if (text.isEmpty()) emptyList()
                else text.split(WHITESPACE).filter { it.isNotEmpty() }
            }
        }
    }

    fun tagText(value: String): List<String> {
        val text = value.trim()
        if (text.isEmpty()) return emptyList()
        if (text.contains(',') && !text.contains(' ')) {
            return text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        return text.split(WHITESPACE).filter { it.isNotEmpty() }
    }

    fun toInt(value: Any?, def: Int = 0): Int {
        return when (value) {
            null -> def
            is Int -> value
            is Long -> value.toInt()
            is Number -> value.toInt()
            else -> value.toString().trim().toDoubleOrNull()?.toInt() ?: def
        }
    }

    fun toLong(value: Any?, def: Long = 0L): Long {
        return when (value) {
            null -> def
            is Number -> value.toLong()
            else -> value.toString().trim().toDoubleOrNull()?.toLong() ?: def
        }
    }

    fun normalizeRating(raw: String): String {
        return when (raw.lowercase(Locale.ROOT).trim()) {
            "general", "safe", "s" -> "s"
            "sensitive", "questionable", "q" -> "q"
            "explicit", "e" -> "e"
            "" -> "s"
            else -> raw.lowercase(Locale.ROOT).take(1).ifBlank { "s" }
        }
    }

    fun sha1(value: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun md5Hex(value: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(value)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun md5Hex(value: String): String = md5Hex(value.toByteArray(Charsets.UTF_8))

    fun formatBytes(num: Long): String {
        if (num <= 0) return "0 B"
        var value = num.toDouble()
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var index = 0
        while (value >= 1024 && index < units.size - 1) {
            value /= 1024
            index++
        }
        return if (index == 0) "${num} B" else String.format(Locale.US, "%.1f %s", value, units[index])
    }

    fun formatSpeed(bytesPerSec: Long): String = formatBytes(bytesPerSec)

    fun formatCount(num: Int): String =
        if (num >= 10000) String.format(Locale.US, "%.1f万", num / 10000.0) else num.toString()

    fun stripHtml(text: String): String {
        if (text.isBlank()) return ""
        return text
            .replace(HTML_BR, "\n")
            .replace(HTML_TAG, "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace(MULTI_NEWLINE, "\n\n")
            .trim()
    }

    fun parseJmId(value: String): String? {
        val text = value.trim()
        JM_ID.matchEntire(text)?.let { return it.groupValues[1] }
        JM_URL_ID.find(text)?.let { return it.groupValues[1] }
        return null
    }
}
