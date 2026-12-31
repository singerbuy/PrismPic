package com.jmcomic.android.audit

import com.jmcomic.android.data.HistoryWriteGate
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.ui.jm.FeedListMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit findings #20-#22 (round 2). */
class FixGroup14Test {

    private fun post(id: String) = Post(site = "jm", id = id, title = "t-$id")

    @Test
    fun `feed merge appends new posts and drops duplicates preserving order`() {
        val existing = listOf(post("a"), post("b"))
        val incoming = listOf(post("b"), post("c"), post("a"), post("d"))
        val merged = FeedListMerge.merge(existing, incoming)
        assertEquals(listOf("a", "b", "c", "d"), merged.map { it.id })
    }

    @Test
    fun `feed merge deduplicates a reset page`() {
        val incoming = listOf(post("a"), post("a"), post("b"))
        assertEquals(listOf("a", "b"), FeedListMerge.merge(emptyList(), incoming).map { it.id })
    }

    @Test
    fun `feed merge reuses existing list when incoming page is empty`() {
        val existing = listOf(post("a"))
        assertSame(existing, FeedListMerge.merge(existing, emptyList()))
    }

    @Test
    fun `history write gate throttles rapid page swipes but keeps force saves`() {
        val gate = HistoryWriteGate(minIntervalMs = 600L)
        assertFalse(gate.shouldWrite(""))
        assertTrue(gate.shouldWrite("p:1", now = 1_000, force = true))
        // Force saves bypass the duplicate-key throttle.
        assertTrue(gate.shouldWrite("p:1", now = 1_050, force = true))
        // Different page within the interval is dropped.
        assertFalse(gate.shouldWrite("p:2", now = 1_100))
        assertFalse(gate.shouldWrite("p:3", now = 1_500))
        // Once the interval passes, the new page is persisted.
        assertTrue(gate.shouldWrite("p:3", now = 1_651))
        assertFalse(gate.shouldWrite("p:3", now = 2_000))
        // Lifecycle stop saves the final page regardless of throttling.
        assertTrue(gate.shouldWrite("p:4", now = 2_050, force = true))
        assertTrue(gate.shouldWrite("p:4", now = 2_060, force = true))
    }
}
