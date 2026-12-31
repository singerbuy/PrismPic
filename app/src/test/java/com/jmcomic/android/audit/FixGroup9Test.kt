package com.jmcomic.android.audit

import com.jmcomic.android.site.adapters.JmChapter
import com.jmcomic.android.ui.jm.DetailRenderGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit finding #7 (round 2). */
class FixGroup9Test {

    @Test
    fun `detail gate writes metadata once per snapshot`() {
        val gate = DetailRenderGate()
        assertTrue(gate.shouldWriteMetadata("100", "Title", "Author", "https://c/1.jpg"))
        assertFalse(gate.shouldWriteMetadata("100", "Title", "Author", "https://c/1.jpg"))
        assertTrue(gate.shouldWriteMetadata("100", "New title", "Author", "https://c/1.jpg"))
        assertFalse(gate.shouldWriteMetadata("100", "New title", "Author", "https://c/1.jpg"))
        assertTrue(gate.shouldWriteMetadata("101", "New title", "Author", "https://c/1.jpg"))
    }

    @Test
    fun `detail gate loads cover only when url changes and ignores blank`() {
        val gate = DetailRenderGate()
        assertFalse(gate.shouldLoadCover(""))
        assertTrue(gate.shouldLoadCover("https://c/1.jpg"))
        assertFalse(gate.shouldLoadCover("https://c/1.jpg"))
        assertTrue(gate.shouldLoadCover("https://c/2.jpg"))
        assertFalse(gate.shouldLoadCover("https://c/2.jpg"))
    }

    @Test
    fun `detail gate rebuilds chapters only when content changes`() {
        val gate = DetailRenderGate()
        val chapters = listOf(JmChapter("c1", "Chapter 1", 1), JmChapter("c2", "Chapter 2", 2))
        assertTrue(gate.shouldRenderChapters("100", chapters))
        assertFalse(gate.shouldRenderChapters("100", chapters.toList()))
        assertTrue(gate.shouldRenderChapters("100", chapters + JmChapter("c3", "Chapter 3", 3)))
        assertTrue(gate.shouldRenderChapters("100", listOf(JmChapter("c1", "Renamed", 1))))
        assertTrue(gate.shouldRenderChapters("200", listOf(JmChapter("c1", "Renamed", 1))))
    }

    @Test
    fun `detail gate loads resume history once per album`() {
        val gate = DetailRenderGate()
        assertFalse(gate.shouldLoadResume(""))
        assertTrue(gate.shouldLoadResume("100"))
        assertFalse(gate.shouldLoadResume("100"))
        assertTrue(gate.shouldLoadResume("200"))
    }
}
