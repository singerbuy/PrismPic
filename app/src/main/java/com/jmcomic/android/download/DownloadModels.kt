package com.jmcomic.android.download

import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.core.TextUtils
import java.util.UUID

enum class DownloadStatus {
    QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED, SKIPPED;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED || this == SKIPPED
}

/** Resolved download intent (before it becomes a queued job). */
data class DownloadRequest(
    val site: String,
    val siteName: String,
    val title: String,
    val url: String,
    val referer: String,
    val relativeDir: String,
    val fileName: String,
    val mime: String,
    val kind: MediaKind,
    val sizeBytes: Long = 0L,
)

data class DownloadJob(
    val id: String = UUID.randomUUID().toString().replace("-", ""),
    val site: String,
    val siteName: String,
    val title: String,
    val url: String,
    val referer: String,
    val relativeDir: String,
    val fileName: String,
    val mime: String,
    val kind: MediaKind,
    val expectedSize: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val bytes: Long = 0L,
    val total: Long = 0L,
    val speed: Long = 0L,
    val error: String = "",
    val savedUri: String = "",
    val savedPath: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long = 0L,
) {
    val key: String get() = "$site|$url|$relativeDir|$fileName"
    val progress: Int
        get() = when {
            status == DownloadStatus.COMPLETED || status == DownloadStatus.SKIPPED -> 100
            total > 0 -> ((bytes * 100) / total).toInt().coerceIn(0, 100)
            else -> 0
        }
    val sizeText: String
        get() = if (total > 0) "${TextUtils.formatBytes(bytes)} / ${TextUtils.formatBytes(total)}"
        else TextUtils.formatBytes(bytes)
}

/** Planner mirrors the desktop storage rules (gallery flat / JM album tree). */
object DownloadPlanner {

    fun forPost(
        site: com.jmcomic.android.site.SiteAdapter,
        post: Post,
        groupBySite: Boolean,
    ): List<DownloadRequest> {
        val url = post.fileUrl.ifBlank { post.sampleUrl.ifBlank { post.previewUrl } }
        if (url.isBlank()) return emptyList()
        val ext = post.ext.ifBlank { TextUtils.extFromUrl(url) }
        val kind = if (TextUtils.isVideoExt(ext) || post.isVideo) MediaKind.VIDEO else MediaKind.IMAGE
        val dir = if (groupBySite) site.id else ""
        return listOf(
            DownloadRequest(
                site = site.id,
                siteName = site.name,
                title = post.displayTitle,
                url = url,
                referer = site.referer,
                relativeDir = dir,
                fileName = "${TextUtils.safePostId(post.id)}.$ext",
                mime = mimeFor(ext, kind),
                kind = kind,
                sizeBytes = post.extra["file_size"]?.toLongOrNull() ?: 0L,
            )
        )
    }

    fun forPostItems(
        site: com.jmcomic.android.site.SiteAdapter,
        post: Post,
        items: List<com.jmcomic.android.data.model.MediaItem>,
        groupBySite: Boolean,
    ): List<DownloadRequest> {
        if (items.isEmpty()) return forPost(site, post, groupBySite)
        val base = buildString {
            if (groupBySite) append(site.id)
            if (site.id == "jm") {
                if (isNotEmpty()) append('/')
                append(TextUtils.safeName(post.title.ifBlank { "JM ${post.id}" }, 72))
            } else {
                if (isNotEmpty()) append('/')
                append(TextUtils.safePostId(post.id))
            }
        }
        val requests = mutableListOf<DownloadRequest>()
        items.forEachIndexed { index, item ->
            // An unresolved iframe page is not a media file; skip it for bulk downloads.
            if (item.embedUrl.isNotBlank() && item.url == item.embedUrl) return@forEachIndexed
            val ext = item.ext.ifBlank { TextUtils.extFromUrl(item.url) }
            val chapter = item.chapter.takeIf { it.isNotBlank() }
                ?.let { TextUtils.safeName(it, 60) }
            val dir = if (chapter != null) "$base/$chapter" else base
            requests.add(
                DownloadRequest(
                    site = site.id,
                    siteName = site.name,
                    title = post.title.ifBlank { post.displayTitle },
                    url = item.url,
                    referer = site.referer,
                    relativeDir = dir,
                    fileName = String.format("%05d.%s", index + 1, ext),
                    mime = mimeFor(ext, item.kind),
                    kind = item.kind,
                    sizeBytes = item.sizeBytes,
                )
            )
        }
        return requests
    }

    /** Single item download used by the viewer (keeps album/chapter folders). */
    fun forItem(
        site: com.jmcomic.android.site.SiteAdapter,
        post: Post,
        item: com.jmcomic.android.data.model.MediaItem,
        index: Int,
        groupBySite: Boolean,
    ): DownloadRequest {
        val base = buildString {
            if (groupBySite) append(site.id)
            if (site.id == "jm") {
                if (isNotEmpty()) append('/')
                append(TextUtils.safeName(post.title.ifBlank { "JM ${post.id}" }, 72))
            } else {
                if (isNotEmpty()) append('/')
                append(TextUtils.safePostId(post.id))
            }
        }
        val dir = item.chapter.takeIf { it.isNotBlank() }
            ?.let { "$base/${TextUtils.safeName(it, 60)}" }
            ?: base
        val ext = item.ext.ifBlank { TextUtils.extFromUrl(item.url) }
        return DownloadRequest(
            site = site.id,
            siteName = site.name,
            title = post.title.ifBlank { post.displayTitle },
            url = item.url,
            referer = site.referer,
            relativeDir = dir,
            fileName = String.format("%05d.%s", index + 1, ext),
            mime = mimeFor(ext, item.kind),
            kind = item.kind,
            sizeBytes = item.sizeBytes,
        )
    }

    fun mimeFor(ext: String, kind: MediaKind): String {
        return when (ext.lowercase().removePrefix(".")) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "m4v" -> "video/x-m4v"
            "mkv" -> "video/x-matroska"
            else -> if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg"
        }
    }
}
