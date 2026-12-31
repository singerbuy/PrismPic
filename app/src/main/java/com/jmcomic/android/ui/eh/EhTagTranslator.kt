package com.jmcomic.android.ui.eh

import android.content.Context

/**
 * EhViewer's zh-rCN tag database (asset tag-translations-zh-rCN from
 * Mapaler/EhViewer / EhTagTranslation). It uses the same binary layout as
 * EhTagDatabase: 4-byte big-endian length + `key\rbase64(translation)` lines.
 */
object EhTagTranslator {
    private const val ASSET = "tag-translations-zh-rCN"

    private val namespaceToPrefix = mapOf(
        "rows" to "n:", "artist" to "a:", "cosplayer" to "cos:", "character" to "c:",
        "female" to "f:", "group" to "g:", "language" to "l:", "location" to "loc:",
        "male" to "m:", "misc" to "", "mixed" to "x:", "other" to "o:",
        "parody" to "p:", "reclass" to "r:",
    )
    private val prefixToNamespace = mapOf(
        "n:" to "rows", "a:" to "artist", "cos:" to "cosplayer", "c:" to "character",
        "f:" to "female", "g:" to "group", "l:" to "language", "loc:" to "location",
        "m:" to "male", "" to "misc", "x:" to "mixed", "o:" to "other",
        "p:" to "parody", "r:" to "reclass",
    )

    @Volatile
    private var translations: Map<String, String>? = null

    /** Warm the dictionary on a background thread at app startup. */
    fun preload(context: Context) {
        ensure(context)
    }

    private fun ensure(context: Context) {
        if (translations != null) return
        synchronized(this) {
            if (translations != null) return
            val loaded = runCatching {
                val bytes = context.applicationContext.assets.open(ASSET).use { it.readBytes() }
                EhTagDictionary.parse(bytes)
            }.getOrDefault(emptyMap())
            translations = loaded
        }
    }

    /** "language:chinese" -> "语言:中文"; unknown tags remain unchanged. */
    fun translateTag(context: Context, tag: String): String {
        ensure(context)
        val map = translations ?: return tag
        val trimmed = tag.trim()
        if (trimmed.isEmpty()) return ""
        val colon = trimmed.indexOf(':')
        if (colon <= 0) return map[trimmed] ?: trimmed
        val rawNamespace = trimmed.substring(0, colon)
        val body = trimmed.substring(colon + 1)
        val namespace = prefixToNamespace["$rawNamespace:"] ?: rawNamespace
        val prefix = namespaceToPrefix[namespace] ?: if (prefixToNamespace.containsKey("$rawNamespace:")) {
            "$rawNamespace:"
        } else {
            ""
        }
        val group = map["n:$namespace"]
        val translatedBody = map[prefix + body]
        return when {
            group != null && translatedBody != null -> "$group:$translatedBody"
            group != null -> "$group:$body"
            translatedBody != null -> "$rawNamespace:$translatedBody"
            else -> trimmed
        }
    }
}
