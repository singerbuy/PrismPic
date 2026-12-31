package com.jmcomic.android.audit

import com.jmcomic.android.core.AtomicFiles
import com.jmcomic.android.media.CacheTrimPolicy
import com.jmcomic.android.net.DownloadLimits
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Regression tests for audit findings #8-#10 (round 2). */
class FixGroup10Test {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `download limits allow exact cap and reject overflow`() {
        assertFalse(DownloadLimits.exceedsLimit(0))
        assertFalse(DownloadLimits.exceedsLimit(DownloadLimits.MAX_DOWNLOAD_BYTES))
        assertTrue(DownloadLimits.exceedsLimit(DownloadLimits.MAX_DOWNLOAD_BYTES + 1))
        assertTrue(DownloadLimits.exceedsLimit(101, limit = 100))
        assertFalse(DownloadLimits.exceedsLimit(100, limit = 100))
        // Non-positive limits disable the check.
        assertFalse(DownloadLimits.exceedsLimit(Long.MAX_VALUE, limit = 0))
    }

    @Test
    fun `cache trim policy trims first time then only on interval or write volume`() {
        assertTrue(CacheTrimPolicy.shouldTrim(nowMs = 1_000, lastTrimMs = 0, bytesSinceTrim = 0))

        val last = 10_000L
        assertFalse(CacheTrimPolicy.shouldTrim(last + 1_000, last, bytesSinceTrim = 1024))
        assertFalse(
            CacheTrimPolicy.shouldTrim(
                last + CacheTrimPolicy.MIN_INTERVAL_MS - 1,
                last,
                bytesSinceTrim = CacheTrimPolicy.WRITE_THRESHOLD_BYTES - 1,
            ),
        )
        assertTrue(
            CacheTrimPolicy.shouldTrim(
                last + 1_000,
                last,
                bytesSinceTrim = CacheTrimPolicy.WRITE_THRESHOLD_BYTES,
            ),
        )
        assertTrue(CacheTrimPolicy.shouldTrim(last + CacheTrimPolicy.MIN_INTERVAL_MS, last, 0))
    }

    @Test
    fun `atomic files write and replace content without leaving temp files`() {
        val target = File(temp.root, "nested/cache.json")
        assertTrue(AtomicFiles.writeText(target, "first"))
        assertEquals("first", target.readText())
        assertTrue(AtomicFiles.writeText(target, "second"))
        assertEquals("second", target.readText())

        val bin = File(temp.root, "nested/blob.bin")
        val bytes = byteArrayOf(1, 2, 3, 4)
        assertTrue(AtomicFiles.writeBytes(bin, bytes))
        assertTrue(bytes.contentEquals(bin.readBytes()))
        assertTrue(AtomicFiles.writeBytes(bin, byteArrayOf(9)))
        assertTrue(byteArrayOf(9).contentEquals(bin.readBytes()))

        val leftovers = temp.root.walkTopDown().filter { it.isFile && it.name.endsWith(".tmp") }.toList()
        assertTrue("temp files left behind: $leftovers", leftovers.isEmpty())
    }
}
