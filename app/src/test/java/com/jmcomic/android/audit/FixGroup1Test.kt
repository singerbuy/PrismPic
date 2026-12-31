package com.jmcomic.android.audit

import com.jmcomic.android.core.PageCacheFiles
import com.jmcomic.android.download.DownloadServicePolicy
import com.jmcomic.android.download.MediaStorePathMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Regression tests for audit findings #1-#3. */
class FixGroup1Test {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `clearSharded removes files inside non-empty shard directories`() {
        val root = temp.newFolder("pages")
        val shard = File(root, "ab").apply { mkdirs() }
        val cached = File(shard, "deadbeef.json").apply { writeText("{}") }
        val other = File(File(root, "cd").apply { mkdirs() }, "cafe.json").apply { writeText("{}") }

        val deleted = PageCacheFiles.clearSharded(root)

        assertTrue(deleted >= 4)
        assertFalse(cached.exists())
        assertFalse(other.exists())
        assertFalse(shard.exists())
        assertEquals(0, root.listFiles()?.size ?: 0)
    }

    @Test
    fun `clearSharded handles missing root and stray files`() {
        val missing = File(temp.root, "missing")
        assertEquals(0, PageCacheFiles.clearSharded(missing))

        val root = temp.newFolder("pages2")
        val stray = File(root, "stray.json").apply { writeText("{}") }
        PageCacheFiles.clearSharded(root)
        assertFalse(stray.exists())
    }

    @Test
    fun `media store matcher rejects unrelated empty relative path`() {
        val target = "Pictures/JMComic/Album/001.jpg"
        assertFalse(MediaStorePathMatcher.matches(target, null))
        assertFalse(MediaStorePathMatcher.matches(target, ""))
        assertFalse(MediaStorePathMatcher.matches(target, "Download/"))
        assertFalse(MediaStorePathMatcher.matches(target, "Pictures/Other/001.jpg"))
    }

    @Test
    fun `media store matcher accepts exact path with optional trailing slash`() {
        val target = "Pictures/JMComic/Album/001.jpg"
        assertTrue(MediaStorePathMatcher.matches(target, target))
        assertTrue(MediaStorePathMatcher.matches(target, "$target/"))
        assertTrue(MediaStorePathMatcher.matches("", ""))
    }

    @Test
    fun `service stops only when both active and pending are zero`() {
        assertTrue(DownloadServicePolicy.shouldStopAfterIdleDelay(0, 0))
        assertFalse(DownloadServicePolicy.shouldStopAfterIdleDelay(1, 0))
        assertFalse(DownloadServicePolicy.shouldStopAfterIdleDelay(0, 1))
        assertFalse(DownloadServicePolicy.shouldStopAfterIdleDelay(2, 3))
    }
}
