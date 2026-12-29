package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.ParseException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.PopularOption
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.site.BaseSiteAdapter
import org.json.JSONArray
import org.json.JSONObject

/** wallhaven.cc official JSON API (`gallery/adapters/wallhaven.py`). */
class WallhavenAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {

    override val id: String = "wallhaven"
    override val name: String = "Wallhaven"
    override val baseUrl: String = "https://wallhaven.cc"

    override val capabilities = SiteCapabilities(
        popularOptions = listOf(
            PopularOption("toplist", "热门", listOf("day", "week", "month", "all")),
            PopularOption("views", "浏览最多", listOf("all")),
            PopularOption("favorites", "收藏最多", listOf("all")),
        ),
        detail = true,
    )

    override suspend fun search(query: SearchQuery): GalleryPage {
        val params = baseParams(query)
        val data = http.getJson(
            siteId = id,
            url = "$baseUrl/api/v1/search",
            params = params,
            referer = referer,
            timeoutSec = 20,
            limiterIntervalSec = 0.45,
        )
        return page(data, query)
    }

    override suspend fun popular(query: SearchQuery): GalleryPage {
        val params = baseParams(query).toMutableMap()
        val period = when (query.period) {
            "day" -> "1d"
            "week" -> "1w"
            "month" -> "1M"
            else -> "1y"
        }
        params["sorting"] = if (query.sort in setOf("views", "favorites", "toplist", "random", "date_added")) {
            query.sort
        } else {
            "toplist"
        }
        if (params["sorting"] == "toplist") params["topRange"] = period
        val data = http.getJson(
            siteId = id,
            url = "$baseUrl/api/v1/search",
            params = params,
            referer = referer,
            timeoutSec = 22,
            limiterIntervalSec = 0.45,
        )
        return page(data, query)
    }

    override suspend fun detail(post: Post): Post {
        return runCatching {
            val data = http.getJson(
                siteId = id,
                url = "$baseUrl/api/v1/w/${post.id}",
                referer = referer,
                timeoutSec = 16,
            )
            val item = (data as? JSONObject)?.optJSONObject("data") ?: return post
            val tags = item.optJSONArray("tags")
            val tagList = mutableListOf<String>()
            if (tags != null) {
                for (i in 0 until tags.length()) {
                    val tag = tags.optJSONObject(i) ?: continue
                    tag.optString("name").takeIf { it.isNotBlank() }?.let { name ->
                        tagList.add(name)
                    }
                }
            }
            post.copy(
                tags = tagList.ifEmpty { post.tags },
                fileUrl = item.optString("path").ifBlank { post.fileUrl },
                width = item.optInt("dimension_x").takeIf { it > 0 } ?: post.width,
                height = item.optInt("dimension_y").takeIf { it > 0 } ?: post.height,
                ext = extFrom(item.optString("file_type"), post.ext),
                extra = mapOf("file_size" to item.optLong("file_size", 0L).toString()),
            )
        }.getOrDefault(post)
    }

    private fun baseParams(query: SearchQuery): MutableMap<String, String> {
        val params = linkedMapOf(
            "page" to query.page.toString(),
            "categories" to "111",
            "purity" to if (settings.safeMode && query.rating != "all") "100" else "111",
        )
        val tags = normalizeTags(query.tags)
        if (tags.isNotEmpty()) params["q"] = tags
        if (query.sort.isNotBlank()) params["sorting"] = query.sort
        return params
    }

    private fun page(data: Any, query: SearchQuery): GalleryPage {
        val root = data as? JSONObject ?: throw ParseException("Wallhaven 返回了异常数据")
        val array = root.optJSONArray("data") ?: JSONArray()
        val posts = (0 until array.length()).mapNotNull { parse(array.optJSONObject(it)) }
        val meta = root.optJSONObject("meta")
        val current = meta?.optInt("current_page", query.page) ?: query.page
        val last = meta?.optInt("last_page", 0) ?: 0
        val hasMore = if (last > 0) current < last else posts.size >= 24
        return GalleryPage(
            posts = posts,
            page = query.page,
            hasMore = hasMore,
            total = meta?.optInt("total", 0) ?: 0,
        )
    }

    private fun parse(item: JSONObject?): Post? {
        if (item == null) return null
        val postId = item.optString("id")
        if (postId.isBlank()) return null
        val thumbs = item.optJSONObject("thumbs")
        val fileUrl = item.optString("path")
        val ext = extFrom(item.optString("file_type"), TextUtils.extFromUrl(fileUrl))
        val purity = item.optString("purity")
        val rating = when (purity) {
            "sfw" -> "s"
            "sketchy" -> "q"
            "nsfw" -> "e"
            else -> "s"
        }
        // Wallhaven's `small` (300x200) and `large` (432x243) thumbs are
        // center-cropped to fixed aspect ratios, which cuts off portrait
        // wallpapers. `original` (/orig/) is a full-frame ~300px preview that
        // keeps the real aspect ratio; in high-quality mode use the full file
        // (typically 0.5-1.3 MB) so ImageEngine can decode a sharp ~720px
        // thumbnail without cropping, falling back to /orig/ on any error.
        val fullPreview = thumbs?.optString("original").orEmpty()
        val croppedPreview = thumbs?.optString("large").orEmpty()
            .ifBlank { thumbs?.optString("small").orEmpty() }
        val sharpPreview = fileUrl.ifBlank { fullPreview }
        return Post(
            site = id,
            id = postId,
            previewUrl = when {
                settings.highQualityThumb && sharpPreview.isNotBlank() -> sharpPreview
                else -> fullPreview.ifBlank { croppedPreview }
            },
            sampleUrl = fullPreview.ifBlank { sharpPreview },
            fallbackCoverUrl = fullPreview.ifBlank { croppedPreview },
            fileUrl = fileUrl,
            width = item.optInt("dimension_x"),
            height = item.optInt("dimension_y"),
            ext = ext,
            rating = rating,
            pageUrl = "$baseUrl/w/$postId",
            extra = mapOf(
                "file_size" to item.optLong("file_size", 0L).toString(),
                "views" to item.optInt("views", 0).toString(),
                "favorites" to item.optInt("favorites", 0).toString(),
            ),
        )
    }

    private fun extFrom(fileType: String, fallback: String): String {
        if (fileType.contains('/')) {
            val subtype = fileType.substringAfter('/').removePrefix("x-")
            return when (subtype) {
                "jpeg" -> "jpg"
                "svg+xml" -> "svg"
                else -> subtype
            }
        }
        return fallback
    }
}
