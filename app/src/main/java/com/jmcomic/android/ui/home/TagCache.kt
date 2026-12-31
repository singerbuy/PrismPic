package com.jmcomic.android.ui.home

/**
 * Bounded, expiring cache for lazily loaded tag lists shown on home cards.
 *
 * The previous `ConcurrentHashMap` grew forever and never expired entries, so
 * long browsing sessions kept every tag list in memory.
 */
class TagCache(
    private val maxEntries: Int = 256,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private data class Entry(val tags: List<String>, val at: Long)

    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    @Synchronized
    fun get(key: String, now: Long = System.currentTimeMillis()): List<String>? {
        val entry = entries[key] ?: return null
        if (now - entry.at > ttlMs) {
            entries.remove(key)
            return null
        }
        return entry.tags
    }

    @Synchronized
    fun put(key: String, tags: List<String>, now: Long = System.currentTimeMillis()) {
        entries[key] = Entry(tags, now)
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        const val DEFAULT_TTL_MS = 10 * 60_000L
    }
}
