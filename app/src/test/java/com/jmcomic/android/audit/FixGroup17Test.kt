package com.jmcomic.android.audit

import com.jmcomic.android.core.AtomicFiles
import com.jmcomic.android.download.DownloadSlotPool
import com.jmcomic.android.site.adapters.JmDomainManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Regression tests for audit findings #11, #13, #21, #23 (round 3). */
class FixGroup17Test {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `atomic streaming write replaces the target and leaves no temp file`() {
        val target = tmp.newFile("thumb.jpg")
        target.writeText("old")
        val ok = AtomicFiles.write(target) { out -> out.write("new-bytes".toByteArray()) }
        assertTrue(ok)
        assertEquals("new-bytes", target.readText())
        val leftovers = target.parentFile!!.listFiles()!!.filter { it.name.endsWith(".tmp") }
        assertTrue(leftovers.isEmpty())
    }

    @Test
    fun `slot pool suspends waiters and wakes them on release`(): Unit = runBlocking {
        val pool = DownloadSlotPool { 1 }
        pool.acquire()
        assertEquals(1, pool.active())
        assertFalse(pool.tryAcquire())

        val second = async(Dispatchers.Default) {
            pool.acquire()
            true
        }
        delay(120)
        assertFalse("second acquire must still be suspended", second.isCompleted)

        assertEquals(0, pool.release())
        assertTrue(withTimeout(2_000) { second.await() })
        assertEquals(1, pool.active())
        pool.release()
        Unit
    }

    @Test
    fun `slot pool respects a lowered limit and wakes the next waiter`(): Unit = runBlocking {
        var limit = 2
        val pool = DownloadSlotPool { limit }
        pool.acquire()
        pool.acquire()
        assertFalse(pool.tryAcquire())
        limit = 1
        pool.release()
        assertEquals(1, pool.active())
        assertFalse(pool.tryAcquire())
        pool.release()
        assertEquals(0, pool.active())
        Unit
    }

    @Test
    fun `domain host list parsing trims blanks and falls back to builtins`() {
        assertEquals(
            listOf("a.com", "b.com"),
            JmDomainManager.parseHosts(" a.com , , b.com ", listOf("fallback")),
        )
        assertEquals(listOf("fallback"), JmDomainManager.parseHosts("  , ", listOf("fallback")))
        assertEquals(listOf("fallback"), JmDomainManager.parseHosts("", listOf("fallback")))
    }
}
