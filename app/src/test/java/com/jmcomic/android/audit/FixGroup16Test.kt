package com.jmcomic.android.audit

import com.jmcomic.android.core.UpdateChecker
import com.jmcomic.android.media.MediaReadPolicy
import com.jmcomic.android.net.JmCrypto
import com.jmcomic.android.site.adapters.JmChapter
import com.jmcomic.android.ui.jm.ReaderChapterHandoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit findings #1, #2, #5, #6 (round 3). */
class FixGroup16Test {

    @Test
    fun `jm token and tokenparam are derived from the supplied timestamp`() {
        val a = JmCrypto.token(1_700_000_000L)
        val b = JmCrypto.token(1_700_000_001L)
        assertNotEquals(a, b)
        assertEquals(JmCrypto.md5Hex("1700000000${JmCrypto.APP_TOKEN_SECRET}"), a)
        assertEquals("1700000000,${JmCrypto.APP_VERSION}", JmCrypto.tokenParam(1_700_000_000L))
    }

    @Test
    fun `media disk read guard rejects empty and oversized files`() {
        assertFalse(MediaReadPolicy.shouldReadDisk(0))
        assertFalse(MediaReadPolicy.shouldReadDisk(8))
        assertTrue(MediaReadPolicy.shouldReadDisk(9))
        assertTrue(MediaReadPolicy.shouldReadDisk(MediaReadPolicy.MAX_DISK_BYTES))
        assertFalse(MediaReadPolicy.shouldReadDisk(MediaReadPolicy.MAX_DISK_BYTES + 1))
        assertFalse(MediaReadPolicy.shouldDropOversized(MediaReadPolicy.MAX_DISK_BYTES))
        assertTrue(MediaReadPolicy.shouldDropOversized(MediaReadPolicy.MAX_DISK_BYTES + 1))
    }

    @Test
    fun `failed update check does not stamp the 24h throttle`() {
        assertFalse(UpdateChecker.shouldStamp(UpdateChecker.Result.Failed("timeout")))
        assertTrue(UpdateChecker.shouldStamp(UpdateChecker.Result.UpToDate))
        assertTrue(
            UpdateChecker.shouldStamp(
                UpdateChecker.Result.Available(
                    UpdateChecker.ReleaseInfo("v9.9.9", "9.9.9", "t", "", "u", null),
                ),
            ),
        )
    }

    @Test
    fun `large chapter lists go through the in-process handoff`() {
        ReaderChapterHandoff.clear()
        val small = List(ReaderChapterHandoff.MAX_BUNDLE_CHAPTERS) { JmChapter("$it", "c$it", it + 1) }
        val large = List(ReaderChapterHandoff.MAX_BUNDLE_CHAPTERS + 1) { JmChapter("$it", "c$it", it + 1) }
        assertFalse(ReaderChapterHandoff.shouldStash(small))
        assertTrue(ReaderChapterHandoff.shouldStash(large))
        ReaderChapterHandoff.stash("album1", large)
        assertEquals(large, ReaderChapterHandoff.take("album1"))
        assertTrue(ReaderChapterHandoff.take("other").isEmpty())
        assertTrue(ReaderChapterHandoff.take("").isEmpty())
        ReaderChapterHandoff.clear()
        assertTrue(ReaderChapterHandoff.take("album1").isEmpty())
    }
}
