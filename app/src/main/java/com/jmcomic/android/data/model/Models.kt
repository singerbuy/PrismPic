package com.jmcomic.android.data.model

import com.jmcomic.android.core.TextUtils

enum class MediaKind { IMAGE, VIDEO }

/** JM images are stored as vertically cut strips; the decoder needs these ids. */
data class Descramble(val aid: String, val scrambleId: Int, val fileName: String)

/**
 * One image or video inside a post. Mirrors `gallery.models.GalleryImage` plus
 * Android-specific cache/playback hints.
 */
data class MediaItem(
    val id: String,
    val url: String,
    val previewUrl: String = "",
    val sampleUrl: String = "",
    /** Optional low-resolution fallback when the primary thumbnail URL is unavailable. */
    val fallbackUrl: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val ext: String = "jpg",
    val kind: MediaKind = MediaKind.IMAGE,
    val embedUrl: String = "",
    val pageUrl: String = "",
    val chapter: String = "",
    val title: String = "",
    val sizeBytes: Long = 0L,
    val descramble: Descramble? = null,
) {
    val isVideo: Boolean get() = kind == MediaKind.VIDEO

    /** Best URL for a grid/thumbnail strip cell. */
    val thumbUrl: String
        get() = previewUrl.ifBlank { sampleUrl.ifBlank { url } }

    /** Whether a still frame must be extracted with MediaMetadataRetriever. */
    val needsFrame: Boolean get() = isVideo && thumbUrl == url

    val aspect: Float
        get() = if (width > 0 && height > 0) {
            (width.toFloat() / height).coerceIn(0.35f, 3.2f)
        } else {
            0.75f
        }

    val displayExt: String
        get() {
            val candidate = ext.ifBlank { TextUtils.extFromUrl(url) }
            return candidate.lowercase().removePrefix(".")
        }
}

/**
 * A gallery post: either a single image/video or an album (multi media).
 * Mirrors `gallery.models.GalleryPost` with a derived title for booru sites.
 */
data class Post(
    val site: String,
    val id: String,
    val title: String = "",
    val previewUrl: String = "",
    val sampleUrl: String = "",
    val fileUrl: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val ext: String = "jpg",
    val tags: List<String> = emptyList(),
    val tagTypes: Map<String, String> = emptyMap(),
    val score: Int = 0,
    val rating: String = "s",
    val pageUrl: String = "",
    val source: String = "",
    val author: String = "",
    val itemCount: Int = 0,
    val images: List<MediaItem> = emptyList(),
    val kindHint: MediaKind = MediaKind.IMAGE,
    val extra: Map<String, String> = emptyMap(),
    /** Low-resolution preview retained when [previewUrl] is upgraded to a larger sample. */
    val fallbackCoverUrl: String = "",
) {
    val key: String get() = "$site:$id"

    val isVideo: Boolean
        get() = kindHint == MediaKind.VIDEO ||
            TextUtils.isVideoExt(ext) ||
            images.any { it.isVideo }

    val videoCount: Int get() = images.count { it.isVideo }
    val imageCount: Int get() = images.count { !it.isVideo }

    val albumSize: Int
        get() = when {
            images.isNotEmpty() -> images.size
            itemCount > 0 -> itemCount
            else -> 1
        }

    val isAlbum: Boolean get() = albumSize > 1 || images.size > 1

    val aspect: Float
        get() = if (width > 0 && height > 0) {
            (width.toFloat() / height).coerceIn(0.4f, 2.8f)
        } else {
            0.75f
        }

    /** Booru posts have no title: surface the most meaningful tags instead. */
    val displayTitle: String
        get() = title.ifBlank {
            tags.take(4).joinToString(" ") { com.jmcomic.android.core.GlobalTagTranslator.translate(it) }
                .ifBlank { "#$id" }
        }

    val coverUrl: String
        get() = previewUrl.ifBlank { sampleUrl.ifBlank { fileUrl } }

    fun withDetails(
        fileUrl: String = this.fileUrl,
        sampleUrl: String = this.sampleUrl,
        previewUrl: String = this.previewUrl,
        width: Int = this.width,
        height: Int = this.height,
        ext: String = this.ext,
        tags: List<String> = this.tags,
        tagTypes: Map<String, String> = this.tagTypes,
        images: List<MediaItem> = this.images,
        title: String = this.title,
    ): Post = copy(
        fileUrl = fileUrl,
        sampleUrl = sampleUrl,
        previewUrl = previewUrl,
        width = width,
        height = height,
        ext = ext,
        tags = tags,
        tagTypes = tagTypes,
        images = images,
        title = title,
    )

    /** A synthetic post describing one media item (downloads/viewer sidebar). */
    fun asSingleItem(item: MediaItem): Post = copy(
        id = if (item.id.isBlank()) id else "$id-${item.id}",
        title = title,
        fileUrl = item.url,
        sampleUrl = item.sampleUrl,
        previewUrl = item.previewUrl,
        width = item.width,
        height = item.height,
        ext = item.ext,
        kindHint = item.kind,
        images = emptyList(),
        itemCount = 1,
    )
}

data class GalleryPage(
    val posts: List<Post> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
    val total: Int = 0,
)

data class SearchQuery(
    val tags: String = "",
    val page: Int = 1,
    val rating: String = "safe",
    val sort: String = "",
    val period: String = "week",
    val jmCategorySlug: String = "",
    val jmCategoryName: String = "",
    val jmTag: String = "",
)

data class PopularOption(
    val key: String,
    val label: String,
    val periods: List<String> = emptyList(),
)

data class SiteCapabilities(
    val search: Boolean = true,
    val popularOptions: List<PopularOption> = emptyList(),
    val sortOptions: List<Pair<String, String>> = emptyList(),
    val ratingFilters: List<String> = listOf("safe", "all"),
    val maxPage: Int? = null,
    val tagSuggest: Boolean = false,
    val detail: Boolean = false,
) {
    val popularPeriods: List<String>
        get() = popularOptions.flatMap { it.periods }.distinct()
}

/** Result of a layer-2 album resolution; `items` may be updated progressively. */
data class AlbumContent(
    val postKey: String,
    val postId: String,
    val title: String = "",
    val items: List<MediaItem> = emptyList(),
    val note: String = "",
    val complete: Boolean = true,
)

/** Result of one layer-1 batch (at most [BATCH_SIZE] cards, plus next adapter page). */
data class BatchResult(
    val posts: List<Post> = emptyList(),
    val nextPage: Int = 1,
    val hasMore: Boolean = false,
    val total: Int = 0,
    val error: String = "",
    val challenge: Boolean = false,
    val challengedUrl: String = "",
    val capability: Boolean = false,
    val suggestProxy: Boolean = false,
)

const val BATCH_SIZE = 40

val PERIOD_LABELS: Map<String, String> = linkedMapOf(
    "day" to "日榜",
    "week" to "周榜",
    "month" to "月榜",
    "all" to "总榜",
)

val RATING_LABELS: Map<String, String> = linkedMapOf(
    "safe" to "安全",
    "all" to "全部",
)
