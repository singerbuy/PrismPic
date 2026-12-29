package com.jmcomic.android.site.adapters

/** One JM chapter (a `/photo` page group). */
data class JmChapter(
    val id: String,
    val name: String,
    val index: Int,
)

/** Album metadata used by the JM detail page. */
data class JmAlbumInfo(
    val id: String,
    val title: String,
    val author: String = "",
    val tags: List<String> = emptyList(),
    val coverUrl: String = "",
    val description: String = "",
    val pageCount: Int = 0,
    val chapters: List<JmChapter> = emptyList(),
)

data class JmCategory(
    val id: String,
    val name: String,
    val slug: String,
    val type: String = "slug",
)

data class JmTagGroup(
    val title: String,
    val tags: List<String>,
)

data class JmFilterCatalog(
    val categories: List<JmCategory> = emptyList(),
    val tagGroups: List<JmTagGroup> = emptyList(),
)
