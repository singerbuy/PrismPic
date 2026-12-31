package com.jmcomic.android.audit

import com.jmcomic.android.download.DownloadSlotPool
import com.jmcomic.android.site.adapters.HydratePolicy
import com.jmcomic.android.ui.home.WaterfallDecode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Regression tests for audit findings #10-#12. */
class FixGroup4Test {

    @Test
    fun `download slot pool never exceeds configured threads under contention`() {
        val pool = DownloadSlotPool { 3 }
        val acquired = AtomicInteger(0)
        val granted = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)
        val start = CountDownLatch(1)
        val done = CountDownLatch(24)
        val threads = (1..24).map {
            Thread {
                start.await()
                if (pool.tryAcquire()) {
                    granted.incrementAndGet()
                    val now = acquired.incrementAndGet()
                    maxObserved.accumulateAndGet(now, { a, b -> kotlin.math.max(a, b) })
                    acquired.decrementAndGet()
                }
                done.countDown()
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        threads.forEach { it.join(1000) }

        assertTrue(maxObserved.get() <= 3)
        assertEquals(granted.get(), pool.active())
        repeat(granted.get()) { pool.release() }
        assertEquals(0, pool.active())
        repeat(3) { assertTrue(pool.tryAcquire()) }
        assertTrue(!pool.tryAcquire())
        repeat(3) { pool.release() }
    }

    @Test
    fun `waterfall decode target follows actual span count`() {
        assertEquals(640, WaterfallDecode.targetPxFor(1080, 2))
        assertEquals(640, WaterfallDecode.targetPxFor(2400, 6))
        assertEquals(1200, WaterfallDecode.targetPxFor(2400, 2))
        assertEquals(400, WaterfallDecode.targetPxFor(1200, 3, minPx = 100))
        assertEquals(1200, WaterfallDecode.targetPxFor(1200, 0, minPx = 100))
    }

    @Test
    fun `tag hydration caps concurrency and keeps a small rate interval`() {
        assertEquals(5, HydratePolicy.MAX_CONCURRENCY)
        assertTrue(HydratePolicy.RATE_INTERVAL_SEC > 0.0)
        assertEquals(5, HydratePolicy.activeRequests(40))
        assertEquals(2, HydratePolicy.activeRequests(2))
        assertEquals(0, HydratePolicy.activeRequests(0))
    }
}
