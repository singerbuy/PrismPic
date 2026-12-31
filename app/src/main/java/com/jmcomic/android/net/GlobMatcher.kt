package com.jmcomic.android.net

import java.util.concurrent.ConcurrentHashMap

/**
 * Wildcard (`*`, `?`) matcher used by proxy bypass rules. Compiled regexes are
 * cached because bypass checks run on every request route decision.
 */
class GlobMatcher(private val maxEntries: Int = 128) {

    private val cache = ConcurrentHashMap<String, Regex>()

    fun matches(pattern: String, value: String): Boolean {
        val regex = cache[pattern] ?: build(pattern).also { compiled ->
            if (cache.size >= maxEntries) cache.clear()
            cache[pattern] = compiled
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
