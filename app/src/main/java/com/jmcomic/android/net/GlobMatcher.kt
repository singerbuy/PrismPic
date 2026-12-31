package com.jmcomic.android.net

import java.util.LinkedHashMap

/**
 * Wildcard (`*`, `?`) matcher used by proxy bypass rules. Compiled regexes are
 * cached with access-count + recency (LFU/LRU) eviction so hot bypass rules
 * survive high-churn rule bursts.
 */
class GlobMatcher(private val maxEntries: Int = 128) {

    private class Cached(val regex: Regex, var hits: Long, var lastUsed: Long)

    private val cache = LinkedHashMap<String, Cached>(maxEntries, 0.75f, true)
    private val compileLock = Any()
    private var clock = 0L

    fun matches(pattern: String, value: String): Boolean {
        val regex = synchronized(compileLock) {
            val now = ++clock
            val existing = cache[pattern]
            if (existing != null) {
                if (existing.hits < Long.MAX_VALUE) existing.hits++
                existing.lastUsed = now
                existing.regex
            } else {
                val compiled = build(pattern)
                if (cache.size >= maxEntries) {
                    // Evict the least-used entry, breaking ties by least-recently-used.
                    cache.entries.asSequence()
                        .filter { it.key != pattern }
                        .minWithOrNull(
                            compareBy<MutableMap.MutableEntry<String, Cached>> { it.value.hits }
                                .thenBy { it.value.lastUsed },
                        )?.let { cache.remove(it.key) }
                }
                cache[pattern] = Cached(compiled, 1L, now)
                compiled
            }
        }
        return regex.matches(value)
    }

    fun size(): Int = synchronized(compileLock) { cache.size }

    /** Direct cache inspection seam for asserting hot entries are retained, not recompiled. */
    internal fun contains(pattern: String): Boolean = synchronized(compileLock) {
        cache.containsKey(pattern)
    }

    private fun build(pattern: String): Regex = Regex(
        buildString {
            append('^')
            pattern.forEach { ch ->
                when (ch) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    else -> append(Regex.escape(ch.toString()))
                }
            }
            append('$')
        },
    )
}
