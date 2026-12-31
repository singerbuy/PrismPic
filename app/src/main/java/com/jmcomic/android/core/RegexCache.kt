package com.jmcomic.android.core

/**
 * Small synchronized cache of compiled regexes for hot parsing loops
 * (declarative rule cards, HTML rows) where `Regex(pattern)` used to be
 * recompiled for every field of every item.
 */
class RegexCache(private val maxEntries: Int = 256) {

    private val cache = HashMap<String, Regex>()

    @Synchronized
    fun get(pattern: String): Regex {
        cache[pattern]?.let { return it }
        if (cache.size >= maxEntries) cache.clear()
        return Regex(pattern).also { cache[pattern] = it }
    }

    @Synchronized
    fun firstGroup(pattern: String, input: String): String? =
        get(pattern).find(input)?.groupValues?.getOrNull(1)

    @Synchronized
    fun contains(pattern: String, input: String): Boolean =
        get(pattern).containsMatchIn(input)

    @Synchronized
    fun size(): Int = cache.size
}

private val sharedRegexCache = RegexCache(128)

/**
 * Process-wide cache for regex literals used inside per-item parsing loops
 * (HTML rows, link scans) where constructing `Regex(...)` on every item is hot.
 */
fun sharedRegex(pattern: String): Regex = sharedRegexCache.get(pattern)
