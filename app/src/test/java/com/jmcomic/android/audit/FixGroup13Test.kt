package com.jmcomic.android.audit

import com.jmcomic.android.ui.home.TagCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit findings #17-#19 (round 2). */
class FixGroup13Test {

    @Test
    fun `tag cache evicts least recently used entries beyond capacity`() {
        val cache = TagCache(maxEntries = 2, ttlMs = 60_000L)
        cache.put("a", listOf("1"), now = 1_000)
        cache.put("b", listOf("2"), now = 1_000)
        assertEquals(listOf("1"), cache.get("a", now = 2_000))
        cache.put("c", listOf("3"), now = 2_000)
        assertEquals(2, cache.size())
        assertNotNull(cache.get("a", now = 3_000))
        assertNull(cache.get("b", now = 3_000))
        assertEquals(listOf("3"), cache.get("c", now = 3_000))
    }

    @Test
    fun `tag cache expires entries after ttl`() {
        val cache = TagCache(maxEntries = 8, ttlMs = 1_000L)
        cache.put("k", listOf("tag"), now = 10_000)
        assertEquals(listOf("tag"), cache.get("k", now = 10_999))
        assertNull(cache.get("k", now = 11_001))
        assertEquals(0, cache.size())
    }

    @Test
    fun `tag cache overwrites existing key without growing`() {
        val cache = TagCache(maxEntries = 4, ttlMs = 60_000L)
        cache.put("k", listOf("old"), now = 1_000)
        cache.put("k", listOf("new"), now = 2_000)
        assertEquals(1, cache.size())
        assertTrue(cache.get("k", now = 3_000) == listOf("new"))
        assertNull(cache.get("missing", now = 3_000))
    }
}
