package com.jmcomic.android.ui.jm

import com.jmcomic.android.site.adapters.JmChapter

/**
 * Deduplicates the expensive side effects of [JmDetailFragment.render].
 *
 * The detail state flow re-emits for loading / error / favourite changes that
 * carry the same album snapshot; without this gate every emission rewrote the
 * album metadata, re-requested the cover, rebuilt all chapter rows and re-read
 * the whole history file.
 */
class DetailRenderGate {

    private var metadataKey = ""
    private var coverUrl = ""
    private var chaptersKey = ""
    private var resumeAlbumId = ""

    fun shouldWriteMetadata(albumId: String, title: String, author: String, coverUrl: String): Boolean {
        val key = "$albumId\u0000$title\u0000$author\u0000$coverUrl"
        if (key == metadataKey) return false
        metadataKey = key
        return true
    }

    fun shouldLoadCover(url: String): Boolean {
        if (url.isBlank() || url == coverUrl) return false
        coverUrl = url
        return true
    }

    fun shouldRenderChapters(albumId: String, chapters: List<JmChapter>): Boolean {
        val key = buildString {
            append(albumId)
            chapters.forEach { chapter ->
                append('\u0001').append(chapter.id)
                append('\u0002').append(chapter.name)
                append('\u0003').append(chapter.index)
            }
        }
        if (key == chaptersKey) return false
        chaptersKey = key
        return true
    }

    fun shouldLoadResume(albumId: String): Boolean {
        if (albumId.isBlank() || albumId == resumeAlbumId) return false
        resumeAlbumId = albumId
        return true
    }
}
