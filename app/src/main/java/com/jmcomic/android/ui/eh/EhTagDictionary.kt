package com.jmcomic.android.ui.eh

import java.util.Base64

/** Pure parser for the EhViewer tag database; safe to call off the UI thread. */
object EhTagDictionary {

    /** Binary layout: 4-byte big-endian header, then `key\rbase64(translation)` lines. */
    fun parse(bytes: ByteArray): Map<String, String> {
        if (bytes.size < 4) return emptyMap()
        val text = String(bytes, 4, bytes.size - 4, Charsets.UTF_8)
        val loaded = HashMap<String, String>(36_000)
        text.split('\n').forEach { line ->
            val split = line.indexOf('\r')
            if (split <= 0 || split == line.lastIndex) return@forEach
            val key = line.substring(0, split)
            val value = runCatching {
                String(Base64.getDecoder().decode(line.substring(split + 1)), Charsets.UTF_8)
            }.getOrNull() ?: return@forEach
            loaded[key] = value
        }
        return loaded
    }
}
