package com.jmcomic.android.audit

import com.jmcomic.android.data.LocalStoreIo
import com.jmcomic.android.net.DownloadProgress
import com.jmcomic.android.ui.eh.EhTagDictionary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Regression tests for audit findings #7-#9. */
class FixGroup3Test {

    private fun dictionaryBytes(body: String): ByteArray {
        val header = byteArrayOf(0, 0, 1, 0)
        return header + body.toByteArray(StandardCharsets.UTF_8)
    }

    @Test
    fun `eh tag dictionary parses header and base64 lines`() {
        val zh = Base64.getEncoder().encodeToString("中文".toByteArray(StandardCharsets.UTF_8))
        val body = "n:original\r$zh\na:artist\r\nignored-line\n"
        val map = EhTagDictionary.parse(dictionaryBytes(body))

        assertEquals("中文", map["n:original"])
        assertEquals(1, map.size)
    }

    @Test
    fun `eh tag dictionary tolerates short input`() {
        assertTrue(EhTagDictionary.parse(ByteArray(2)).isEmpty())
        assertTrue(EhTagDictionary.parse(ByteArray(0)).isEmpty())
    }

    @Test
    fun `local store io runs off the calling thread`() {
        val latch = CountDownLatch(1)
        val caller = Thread.currentThread().name
        var worker = ""

        LocalStoreIo.run {
            worker = Thread.currentThread().name
            latch.countDown()
        }

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertNotEquals(caller, worker)
        assertFalse(worker.startsWith("main"))
    }

    @Test
    fun `download progress denominator ignores existing bytes on full 200 response`() {
        assertEquals(20L, DownloadProgress.totalBytes(10L, append = false, contentLength = 20L))
        assertEquals(30L, DownloadProgress.totalBytes(10L, append = true, contentLength = 20L))
        assertEquals(0L, DownloadProgress.totalBytes(10L, append = false, contentLength = -1L))
        assertEquals(0L, DownloadProgress.totalBytes(0L, append = false, contentLength = -1L))
    }
}
