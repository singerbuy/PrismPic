package com.jmcomic.android.core

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/**
 * Global booru tag localization backed by `all_tags_cn.json` (EhViewer / Danbooru
 * Chinese tag dictionary). Raw tags are always kept for search and API requests;
 * this translator only changes what the user sees.
 *
 * EH's namespaced tags still use [com.jmcomic.android.ui.eh.EhTagTranslator]
 * first, falling back to this dictionary for tags the EH database lacks.
 */
object GlobalTagTranslator {

    private const val ASSET = "all_tags_cn.json"

    private val metaPrefixes = setOf(
        "rating", "order", "sort", "score", "width", "height", "ratio",
        "filesize", "file", "md5", "id", "date", "source", "pool", "fav",
        "tag", "tags", "limit", "page", "status",
    )

    private val ehNamespaces = setOf(
        "n", "artist", "a", "cosplayer", "cos", "character", "c", "female", "f",
        "group", "g", "language", "l", "location", "loc", "male", "m", "misc",
        "mixed", "x", "other", "o", "parody", "p", "reclass", "r",
    )

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var map: Map<String, String>? = null

    /** Called once at application startup; parsing ~12k entries takes tens of ms. */
    fun init(context: Context) {
        appContext = context.applicationContext
        if (map != null) return
        synchronized(this) {
            if (map != null) return
            val loaded = HashMap<String, String>(16_000)
            runCatching {
                val text = context.applicationContext.assets.open(ASSET).use { stream ->
                    stream.readBytes().toString(Charsets.UTF_8)
                }
                val root = JSONObject(text)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = root.optString(key)
                    if (key.isBlank() || value.isBlank() || key == value) continue
                    loaded[key] = value
                }
            }.onFailure { error ->
                Logx.w("Tag", "failed to load $ASSET", error)
            }
            map = loaded
        }
    }

    fun translate(tag: String): String {
        val raw = tag.trim()
        if (raw.isEmpty()) return ""

        // Preserve search operators such as `-tag` or `~tag`.
        var operator = ""
        var body = raw
        val first = body[0]
        if (first == '-' || first == '~' || first == '+') {
            operator = first.toString()
            body = body.substring(1).trim()
            if (body.isEmpty()) return raw
        }

        // Anime Pictures detail tags look like "blue_eyes[青い目]".
        var suffix = ""
        val bracket = body.indexOf('[')
        if (bracket > 0 && body.endsWith(']')) {
            suffix = body.substring(bracket)
            body = body.substring(0, bracket).trim()
        }

        val translated = translateCore(body)
        return operator + translated + suffix
    }

    fun translate(tags: Iterable<String>): List<String> = tags.map(::translate)

    private fun translateCore(raw: String): String {
        val colon = raw.indexOf(':')
        if (colon <= 0) return lookup(raw) ?: raw
        val namespace = raw.substring(0, colon)
        val value = raw.substring(colon + 1)
        if (value.isBlank()) return raw
        if (namespace.lowercase() in metaPrefixes) return raw

        if (namespace.lowercase() in ehNamespaces) {
            val context = appContext
            if (context != null) {
                val eh = com.jmcomic.android.ui.eh.EhTagTranslator.translateTag(context, raw)
                if (eh != raw) return eh
            }
        }
        return lookup(raw)
            ?: lookup(value)?.let { "$namespace:$it" }
            ?: raw
    }

    private fun lookup(raw: String): String? {
        val dict = map ?: return null
        dict[raw]?.let { return it }
        val normalized = raw.replace(' ', '_')
        dict[normalized]?.let { return it }
        return dict[normalized.lowercase(Locale.ROOT)]
    }
}
