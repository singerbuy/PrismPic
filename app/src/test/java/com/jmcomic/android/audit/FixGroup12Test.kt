package com.jmcomic.android.audit

import com.jmcomic.android.core.RegexCache
import com.jmcomic.android.net.GlobMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit findings #14-#16 (round 2). */
class FixGroup12Test {

    @Test
    fun `regex cache reuses compiled patterns and extracts groups`() {
        val cache = RegexCache()
        val first = cache.get("/g/(\\d+)/([0-9a-fA-F]+)/?")
        val second = cache.get("/g/(\\d+)/([0-9a-fA-F]+)/?")
        assertSame(first, second)
        assertEquals(1, cache.size())

        assertEquals("123", cache.firstGroup("/g/(\\d+)/([0-9a-fA-F]+)/?", "https://e-hentai.org/g/123/abc/"))
        assertNull(cache.firstGroup("/g/(\\d+)/", "no match here"))
        assertTrue(cache.contains("(?:^|;\\s*)nw=1(?:;|$)", "foo=1; nw=1; bar=2"))
        assertFalse(cache.contains("(?:^|;\\s*)nw=1(?:;|$)", "nw=10"))
    }

    @Test
    fun `regex cache stays bounded and keeps working after clearing`() {
        val cache = RegexCache(maxEntries = 3)
        cache.get("a")
        cache.get("b")
        cache.get("c")
        assertEquals(3, cache.size())
        cache.get("d")
        assertTrue(cache.size() <= 3)
        assertEquals("7", cache.firstGroup("id=(\\d+)", "id=7"))
    }

    @Test
    fun `glob matcher handles star question and literal characters`() {
        val matcher = GlobMatcher()
        assertTrue(matcher.matches("*.example.com", "cdn.example.com"))
        assertTrue(matcher.matches("*.example.com", "a.b.example.com"))
        assertFalse(matcher.matches("*.example.com", "example.com"))
        assertTrue(matcher.matches("img-?.test", "img-1.test"))
        assertFalse(matcher.matches("img-?.test", "img-12.test"))
        assertTrue(matcher.matches("img-*.test", "img-12.test"))
        // Regex metacharacters must be treated literally.
        assertTrue(matcher.matches("a[bc].test", "a[bc].test"))
        assertFalse(matcher.matches("a[bc].test", "ab.test"))
        assertTrue(matcher.matches("host+1.test", "host+1.test"))
    }

    @Test
    fun `glob matcher caches compiled regexes`() {
        val matcher = GlobMatcher()
        assertTrue(matcher.matches("*.foo", "a.foo"))
        assertTrue(matcher.matches("*.foo", "b.foo"))
        assertEquals(1, matcher.size())
        matcher.matches("*.bar", "a.bar")
        assertEquals(2, matcher.size())
    }
}
