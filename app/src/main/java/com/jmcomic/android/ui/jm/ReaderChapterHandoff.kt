package com.jmcomic.android.ui.jm

import com.jmcomic.android.site.adapters.JmChapter

/**
 * In-process handoff for large chapter lists that would overflow the Binder
 * transaction limit (1 MB) if serialised into the reader's arguments Bundle.
 * Keeps only the most recent album; after process death the reader falls back
 * to JmReaderViewModel.loadFromAlbum(), which re-fetches the album info.
 */
object ReaderChapterHandoff {

    /** Above this many chapters the Bundle handoff is skipped. */
    const val MAX_BUNDLE_CHAPTERS: Int = 80

    @Volatile
    private var albumId: String = ""

    @Volatile
    private var chapters: List<JmChapter> = emptyList()

    fun shouldStash(list: List<JmChapter>): Boolean = list.size > MAX_BUNDLE_CHAPTERS

    fun stash(id: String, list: List<JmChapter>) {
        albumId = id
        chapters = list
    }

    fun take(id: String): List<JmChapter> =
        if (id.isNotBlank() && id == albumId) chapters else emptyList()

    fun clear() {
        albumId = ""
        chapters = emptyList()
    }
}
