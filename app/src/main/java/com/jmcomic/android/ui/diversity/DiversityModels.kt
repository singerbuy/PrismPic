package com.jmcomic.android.ui.diversity

import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.MediaItem

object DiversityConst {
    const val SITE_ID = "gyno"
    const val BASE = "https://gynodiversity.com"
    const val GALLERY_URL = "$BASE/gallery"
    const val THUMB_URL = "$BASE/images/thumb/"
    const val VIEW_URL = "$BASE/images/view/"

    val VIEW_CODES = listOf("VA", "VF", "VP")
    val VIEW_LABELS = linkedMapOf("VA" to "躺式", "VF" to "站立", "VP" to "前厅")
    val VIEW_NAMES = mapOf("VA" to "Recumbent", "VF" to "Standing", "VP" to "Vestibule")
    val SIZES = listOf(12, 24, 48, 96)
    val SORTS = linkedMapOf("newest" to "最新发布", "oldest" to "最早发布", "random" to "随机选择")
    val THUMBS = linkedMapOf("small" to "小", "medium" to "中等", "large" to "大")
    val THUMB_TARGETS = mapOf("small" to 120, "medium" to 168, "large" to 240)
}

data class DiversityShot(
    val key: String,
    val view: String,
) {
    val thumbUrl: String get() = DiversityConst.THUMB_URL + key
    val imageUrl: String get() = DiversityConst.VIEW_URL + key

    fun media(preview: Boolean = false): MediaItem = MediaItem(
        id = key,
        url = if (preview) thumbUrl else imageUrl,
        previewUrl = thumbUrl,
        sampleUrl = imageUrl,
        ext = TextUtils.extFromUrl(key).ifBlank { "webp" },
        pageUrl = DiversityConst.GALLERY_URL,
    )
}

data class DiversityPost(
    val key: String,
    val contributor: String,
    val primaryView: String,
    val shots: List<DiversityShot>,
) {
    val primaryShot: DiversityShot get() = shots.firstOrNull { it.key == key } ?: shots.first()
    val availableViews: List<String> get() = shots.map { it.view }.distinct().sortedBy {
        DiversityConst.VIEW_CODES.indexOf(it).let { i -> if (i < 0) 99 else i }
    }

    fun labelFor(shot: DiversityShot): String {
        val base = DiversityConst.VIEW_LABELS[shot.view] ?: "照片"
        val same = shots.filter { it.view == shot.view }
        return if (same.size > 1) "$base ${same.indexOf(shot) + 1}" else base
    }
}

data class DiversityPage(
    val posts: List<DiversityPost> = emptyList(),
    val page: Int = 1,
    val total: Int = 0,
    val contributors: Int = 0,
    val hasMore: Boolean = false,
)

data class DiversityUiState(
    val view: String = "VA",
    val requires: Set<String> = emptySet(),
    val sort: String = "newest",
    val size: Int = 24,
    val thumb: String = "medium",
    val seed: Long = 0,
    val page: Int = 1,
    val posts: List<DiversityPost> = emptyList(),
    val total: Int = 0,
    val contributors: Int = 0,
    val loading: Boolean = false,
    val error: String = "",
    val challengeUrl: String = "",
) {
    val pageCount: Int
        get() = if (total <= 0) 1 else ((total + size - 1) / size).coerceAtLeast(1)
    val hasMore: Boolean get() = page < pageCount
}
