package com.jmcomic.android.audit

import com.jmcomic.android.download.LongImageLayout
import com.jmcomic.android.ui.jm.ReaderProgressGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit findings #1-#3 (round 2). */
class FixGroup7Test {

    @Test
    fun `long image plan keeps native size when under the cap`() {
        val plan = LongImageLayout.plan(listOf(1000, 800, 1000), listOf(2000, 1500, 2500))
        assertNotNull(plan)
        plan!!
        assertEquals(1f, plan.ratio, 0f)
        assertEquals(1000, plan.targetWidth)
        assertEquals(6000, plan.targetHeight)
        assertEquals(listOf(2000, 1500, 2500), plan.pageHeights)
        assertFalse(plan.overflow)
    }

    @Test
    fun `long image plan scales pages down proportionally to the height cap`() {
        val heights = List(20) { 2000 }
        val widths = List(20) { 1000 }
        val plan = LongImageLayout.plan(widths, heights, maxHeight = 16000)
        assertNotNull(plan)
        plan!!
        assertEquals(0.4f, plan.ratio, 0.0001f)
        assertEquals(16000, plan.targetHeight)
        assertEquals(400, plan.targetWidth)
        assertEquals(16000, plan.pageHeights.sum())
        assertTrue(plan.pageHeights.all { it == 800 })
        assertFalse(plan.overflow)
    }

    @Test
    fun `long image plan rejects empty or invalid bounds`() {
        assertNull(LongImageLayout.plan(emptyList(), emptyList()))
        assertNull(LongImageLayout.plan(listOf(100, 100), listOf(100)))
        assertNull(LongImageLayout.plan(listOf(0, 100), listOf(100, 100)))
        assertNull(LongImageLayout.plan(listOf(100, 100), listOf(100, -5)))
    }

    @Test
    fun `progress gate suppresses duplicate chapter and page writes`() {
        val gate = ReaderProgressGate()
        assertTrue(gate.shouldRecord("c1", 0))
        assertFalse(gate.shouldRecord("c1", 0))
        assertFalse(gate.shouldRecord("c1", 0))
        assertTrue(gate.shouldRecord("c1", 3))
        assertFalse(gate.shouldRecord("c1", 3))
        // Re-reading the same page after a reset (e.g. chapter jump) must be persisted again.
        gate.reset()
        assertTrue(gate.shouldRecord("c1", 3))
    }

    @Test
    fun `progress gate records chapter changes and ignores blank chapters`() {
        val gate = ReaderProgressGate()
        assertFalse(gate.shouldRecord("", 0))
        assertTrue(gate.shouldRecord("c1", 5))
        assertTrue(gate.shouldRecord("c2", 5))
        assertTrue(gate.shouldRecord("c2", 0))
        assertFalse(gate.shouldRecord("c2", 0))
    }
}
