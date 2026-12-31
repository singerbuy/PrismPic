package com.jmcomic.android.audit

import com.jmcomic.android.core.NetworkException
import com.jmcomic.android.media.CacheBudget
import com.jmcomic.android.net.BoundedStreams
import com.jmcomic.android.net.FetchJsonState
import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Regression tests for audit findings #16-#18. */
class FixGroup6Test {

    @Test
    fun `cache budget is clamped and split across thumb and original`() {
        val low = CacheBudget.forDevice(0L)
        assertTrue(low.first > 0)
        assertTrue(low.second > 0)
        assertEquals(32 * 1024, low.first + low.second)

        val mid = CacheBudget.forDevice(512L * 1024 * 1024)
        assertEquals(64 * 1024, mid.first + mid.second)
        assertTrue(mid.first > mid.second)

        val high = CacheBudget.forDevice(8L * 1024 * 1024 * 1024)
        assertEquals(128 * 1024, high.first + high.second)
        assertEquals(high, CacheBudget.forDevice(Long.MAX_VALUE))
    }

    @Test
    fun `bounded stream reads exact payload within cap`() {
        val payload = "{\"posts\":[1,2,3]}".toByteArray()
        assertEquals(
            "{\"posts\":[1,2,3]}",
            String(BoundedStreams.readLimited(ByteArrayInputStream(payload), payload.size)),
        )
        assertEquals(
            "",
            String(BoundedStreams.readLimited(ByteArrayInputStream(ByteArray(0)), 16)),
        )
    }

    @Test
    fun `bounded stream rejects oversized or never ending payload without buffering all`() {
        val payload = ByteArray(64 * 1024) { 'x'.code.toByte() }
        try {
            BoundedStreams.readLimited(ByteArrayInputStream(payload), 1024)
            fail("expected NetworkException")
        } catch (e: NetworkException) {
            assertTrue(e.noRetry)
        }

        // An infinite stream must fail after the first chunk instead of exhausting memory.
        val endless = object : InputStream() {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                java.util.Arrays.fill(b, off, off + len, 'y'.code.toByte())
                return len
            }

            override fun read(): Int = 'y'.code
        }
        try {
            BoundedStreams.readLimited(endless, 4096)
            fail("expected NetworkException")
        } catch (e: NetworkException) {
            assertTrue(e.noRetry)
        }
    }

    @Test
    fun `webview json state rejects challenges and blank bodies`() {
        assertTrue(FetchJsonState.isUsableJson("[{\"id\":1}]"))
        assertTrue(FetchJsonState.isUsableJson("  {\"a\": 1}  "))
        assertFalse(FetchJsonState.isUsableJson(""))
        assertFalse(FetchJsonState.isUsableJson("   "))
        assertFalse(FetchJsonState.isUsableJson("<html>Just a moment...</html>"))
        assertFalse(FetchJsonState.isUsableJson("{\"title\":\"Checking your browser\"}"))
        assertFalse(FetchJsonState.isUsableJson("<html>请稍候</html>"))
    }

    @Test
    fun `webview json state reloads origin once then fails`() {
        val json = "[1,2,3]"
        val challenge = "<html>Just a moment...</html>"

        assertEquals(FetchJsonState.Action.FINISH, FetchJsonState.action(json, false))
        assertEquals(FetchJsonState.Action.FINISH, FetchJsonState.action(json, true))
        assertEquals(FetchJsonState.Action.RELOAD_ORIGIN, FetchJsonState.action(challenge, false))
        assertEquals(FetchJsonState.Action.FAIL, FetchJsonState.action(challenge, true))
        assertEquals(FetchJsonState.Action.RELOAD_ORIGIN, FetchJsonState.action("", false))
        assertEquals(FetchJsonState.Action.FAIL, FetchJsonState.action("", true))
    }
}
