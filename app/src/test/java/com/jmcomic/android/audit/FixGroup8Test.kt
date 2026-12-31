package com.jmcomic.android.audit

import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.download.DownloadEmitPolicy
import com.jmcomic.android.download.DownloadJob
import com.jmcomic.android.download.DownloadSnapshot
import com.jmcomic.android.download.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit findings #4-#6 (round 2). */
class FixGroup8Test {

    private fun job(
        id: String,
        createdAt: Long,
        status: DownloadStatus = DownloadStatus.QUEUED,
        bytes: Long = 0L,
    ) = DownloadJob(
        id = id,
        site = "jm",
        siteName = "JM",
        title = "title-$id",
        url = "https://example.test/$id",
        referer = "",
        relativeDir = "dir",
        fileName = "$id.jpg",
        mime = "image/jpeg",
        kind = MediaKind.IMAGE,
        status = status,
        bytes = bytes,
        createdAt = createdAt,
    )

    @Test
    fun `download snapshot updates progress in place without resorting`() {
        val a = job("a", 300, DownloadStatus.RUNNING)
        val b = job("b", 200, DownloadStatus.RUNNING)
        val c = job("c", 100, DownloadStatus.RUNNING)
        val current = listOf(a, b, c)

        val updated = DownloadSnapshot.upsert(current, b.copy(bytes = 512))
        assertEquals(listOf("a", "b", "c"), updated.map { it.id })
        assertEquals(512L, updated[1].bytes)
        assertEquals(listOf(a, c), listOf(updated[0], updated[2]))
    }

    @Test
    fun `download snapshot skips allocation when job is unchanged`() {
        val current = listOf(job("a", 300), job("b", 200))
        assertSame(current, DownloadSnapshot.upsert(current, current[1]))
    }

    @Test
    fun `download snapshot inserts sorted and reorders on retry`() {
        val a = job("a", 300)
        val b = job("b", 200)
        val c = job("c", 100)
        val current = listOf(a, b, c)

        val inserted = DownloadSnapshot.upsert(current, job("d", 250))
        assertEquals(listOf("a", "d", "b", "c"), inserted.map { it.id })

        // Retry resets createdAt to now, so the job moves to the front.
        val retried = DownloadSnapshot.upsert(current, b.copy(createdAt = 400))
        assertEquals(listOf("b", "a", "c"), retried.map { it.id })

        val appended = DownloadSnapshot.upsert(current, job("e", 50))
        assertEquals(listOf("a", "b", "c", "e"), appended.map { it.id })
    }

    @Test
    fun `download snapshot removes by id and reuses list when missing`() {
        val current = listOf(job("a", 300), job("b", 200))
        assertEquals(listOf("a"), DownloadSnapshot.remove(current, "b").map { it.id })
        assertSame(current, DownloadSnapshot.remove(current, "missing"))
    }

    @Test
    fun `download emit policy publishes transitions immediately and throttles running ticks`() {
        assertTrue(DownloadEmitPolicy.shouldEmit(DownloadStatus.QUEUED, DownloadStatus.RUNNING, 0))
        assertTrue(DownloadEmitPolicy.shouldEmit(DownloadStatus.RUNNING, DownloadStatus.COMPLETED, 0))
        assertTrue(DownloadEmitPolicy.shouldEmit(DownloadStatus.RUNNING, DownloadStatus.FAILED, 0))
        assertTrue(DownloadEmitPolicy.shouldEmit(DownloadStatus.RUNNING, DownloadStatus.CANCELLED, 0))
        assertTrue(DownloadEmitPolicy.shouldEmit(DownloadStatus.QUEUED, DownloadStatus.QUEUED, 0))

        assertFalse(DownloadEmitPolicy.shouldEmit(DownloadStatus.RUNNING, DownloadStatus.RUNNING, 0))
        assertFalse(DownloadEmitPolicy.shouldEmit(DownloadStatus.RUNNING, DownloadStatus.RUNNING, 199))
        assertTrue(DownloadEmitPolicy.shouldEmit(DownloadStatus.RUNNING, DownloadStatus.RUNNING, 200))
        assertTrue(DownloadEmitPolicy.shouldEmit(DownloadStatus.RUNNING, DownloadStatus.RUNNING, 500, 100))
    }
}
