package com.jmcomic.android.net

import java.util.concurrent.ConcurrentHashMap

/**
 * Wildcard (`*`, `?`) matcher used by proxy bypass rules. Compiled regexes are
 * cached because bypass checks run on every request route decision.
 */
class GlobMatcher(private val maxEntries: Int = 128) {

    private val cache = ConcurrentHashMap<String, Regex>()
    private val compileLock = Any()

    fun matches(pattern: String, value: String): Boolean {
        val regex = cache[pattern] ?: synchronized(compileLock) {
            // Serialize compile + eviction so a concurrent compilation is never
            // wiped by another thread's capacity eviction.
            cache[pattern] ?: build(pattern).also { compiled ->
                if (cache.size >= maxEntries) {
                    cache.keys.firstOrNull { it != pattern }?.let(cache::remove)
                }
                cache[pattern] = compiled
            }
        }
        return regex.matches(value)
    }

    fun size(): Int = cache.size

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
