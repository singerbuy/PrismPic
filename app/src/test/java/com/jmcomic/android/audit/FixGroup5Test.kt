package com.jmcomic.android.audit

import com.jmcomic.android.net.CookieSavePolicy
import com.jmcomic.android.repo.CacheFreshness
import com.jmcomic.android.site.adapters.BoundedWorkers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit findings #13-#15. */
class FixGroup5Test {

    @Test
    fun `page worker count is bounded regardless of gallery size`() {
        assertEquals(0, BoundedWorkers.workerCount(1))
        assertEquals(1, BoundedWorkers.workerCount(2))
        assertEquals(4, BoundedWorkers.workerCount(5))
        assertEquals(4, BoundedWorkers.workerCount(1000))
        assertEquals(2, BoundedWorkers.workerCount(1000, maxWorkers = 2))
    }

    @Test
    fun `disk cache promotion keeps original save time`() {
        val now = 1_000_000L
        val savedAt = 100_000L
        assertEquals(savedAt, CacheFreshness.memoryTimestamp(savedAt, now))
        assertEquals(0L, CacheFreshness.memoryTimestamp(-5L, now))
        assertEquals(now, CacheFreshness.memoryTimestamp(now + 5_000L, now))
    }

    @Test
    fun `cache ttl rejects expired or negative age`() {
        assertTrue(CacheFreshness.isWithinTtl(60_000L, 120_000L))
        assertTrue(CacheFreshness.isWithinTtl(0L, 120_000L))
        assertFalse(CacheFreshness.isWithinTtl(120_001L, 120_000L))
        assertFalse(CacheFreshness.isWithinTtl(-1L, 120_000L))
        assertFalse(CacheFreshness.isWithinTtl(10L, 0L))
    }

    @Test
    fun `cookie store skips identical serialized content`() {
        assertTrue(CookieSavePolicy.shouldWrite(null, "{}"))
        assertFalse(CookieSavePolicy.shouldWrite("{}", "{}"))
        assertTrue(CookieSavePolicy.shouldWrite("{}", "{\"a\":1}"))
    }
}
