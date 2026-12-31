package com.jmcomic.android.ui.jm

/**
 * Suppresses duplicate reading-progress writes.
 *
 * The reader state flow re-emits for loading / error / toolbar changes that
 * keep the same chapter and page; each write used to rewrite the whole local
 * history JSON. Only a real (chapter, page) change is persisted, while
 * [reset] lets lifecycle hooks force a final save.
 */
class ReaderProgressGate {

    private var lastChapterId: String = ""
    private var lastPage: Int = -1

    fun shouldRecord(chapterId: String, page: Int): Boolean {
        if (chapterId.isBlank()) return false
        val normalized = page.coerceAtLeast(0)
        if (chapterId == lastChapterId && normalized == lastPage) return false
        lastChapterId = chapterId
        lastPage = normalized
        return true
    }

    fun reset() {
        lastChapterId = ""
        lastPage = -1
    }
}
