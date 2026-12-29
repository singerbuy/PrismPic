package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.ParseException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.PopularOption
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.site.BaseSiteAdapter
import org.json.JSONArray
import org.json.JSONObject

/**
 * yande.re / konachan (Moebooru JSON API), ported from
 * `gallery/adapters/moebooru.py`. Anonymous yande limits a query to 6 tags.
 */
class MoebooruAdapter(
    http: HttpEngine,
    settings: Settings,
    private val key: String,
) : BaseSiteAdapter(http, settings) {

    override val id: String = key
    override val name: String = if (key == "konachan") "Konachan" else "yande.re"
    override val baseUrl: String = if (key == "konachan") "https://konachan.com" else "https://yande.re"

    override val capabilities = SiteCapabilities(
        popularOptions = listOf(
            PopularOption("popular", "热门", listOf("day", "week", "month")),
        ),
        detail = true,
        tagSuggest = true,
    )

    override suspend fun search(query: SearchQuery): GalleryPage {
        val tags = buildTags(query)
        val data = http.getJson(
            siteId = id,
            url = "$baseUrl/post.json",
            params = linkedMapOf(
                "tags" to tags,
                "page" to query.page.toString(),
                "limit" to "40",
            ),
            referer = referer,
            timeoutSec = 20,
            limiterIntervalSec = 0.9,
        )
        val array = data as? JSONArray ?: throw ParseException("$name 返回了异常数据")
        val posts = (0 until array.length()).mapNotNull { parse(array.optJSONObject(it)) }
        return GalleryPage(posts = posts, page = query.page, hasMore = posts.size >= 40)
    }

    override suspend fun popular(query: SearchQuery): GalleryPage {
        val period = query.period.ifBlank { "week" }.let {
            if (it == "all") "week" else it
        }
        val data = http.getJson(
            siteId = id,
            url = "$baseUrl/post/popular_by_$period.json",
            params = mapOf("limit" to "40"),
            referer = referer,
            timeoutSec = 22,
            limiterIntervalSec = 0.9,
        )
        val array = data as? JSONArray ?: throw ParseException("$name 榜单不可用")
        val posts = (0 until array.length()).mapNotNull { parse(array.optJSONObject(it)) }
        return GalleryPage(posts = posts, page = 1, hasMore = false)
    }

    override suspend fun detail(post: Post): Post {
        val text = http.postForm(
            siteId = id,
            url = "$baseUrl/post.json?api_version=2&tags=id:${post.id}&include_tags=1&include_votes=1",
            form = emptyMap(),
            referer = referer,
            timeoutSec = 20,
        )
        val array = runCatching { JSONArray(text) }.getOrNull() ?: return post
        val item = array.optJSONObject(0) ?: return post
        val tags = item.opt("tags")
        val tagList = mutableListOf<String>()
        val tagTypes = mutableMapOf<String, String>()
        if (tags is JSONObject) {
            tags.keys().forEach { name ->
                tagList.add(name)
                val value = tags.opt(name)
                if (value is JSONObject) {
                    tagTypes[name] = value.optString("type", "general")
                }
            }
        } else if (tags != null) {
            tagList.addAll(TextUtils.splitTags(tags.toString()))
        }
        val parsed = parse(item) ?: return post
        return post.copy(
            tags = tagList.ifEmpty { post.tags },
            tagTypes = tagTypes,
            fileUrl = parsed.fileUrl.ifBlank { post.fileUrl },
            sampleUrl = parsed.sampleUrl.ifBlank { post.sampleUrl },
            previewUrl = parsed.previewUrl.ifBlank { post.previewUrl },
            width = parsed.width.takeIf { it > 0 } ?: post.width,
            height = parsed.height.takeIf { it > 0 } ?: post.height,
            ext = parsed.ext,
            score = parsed.score,
            rating = parsed.rating,
            source = item.optString("source"),
        )
    }

    override suspend fun suggestTags(prefix: String, limit: Int): List<String> {
        if (prefix.isBlank()) return emptyList()
        return runCatching {
            val data = http.getJson(
                siteId = id,
                url = "$baseUrl/tag.json",
                params = mapOf("name" to "$prefix*", "limit" to limit.toString()),
                referer = referer,
                timeoutSec = 12,
            ) as? JSONArray ?: return emptyList()
            (0 until data.length()).mapNotNull {
                data.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank)
            }
        }.getOrDefault(emptyList())
    }

    private fun buildTags(query: SearchQuery): String {
        val base = normalizeTags(query.tags)
        val parts = base.split(' ').filter { it.isNotBlank() }.toMutableList()
        if (effectiveRating(query) == "safe" && parts.none { it.startsWith("rating:") }) {
            parts.add("rating:safe")
        }
        return parts.joinToString(" ")
    }

    private fun parse(item: JSONObject?): Post? {
        if (item == null) return null
        val postId = item.optInt("id", 0)
        if (postId <= 0) return null
        val fileUrl = item.optString("file_url")
        val ext = item.optString("file_ext").ifBlank { TextUtils.extFromUrl(fileUrl) }
        val tagsRaw = item.opt("tags")
        val tagList = when (tagsRaw) {
            is JSONObject -> tagsRaw.keys().asSequence().toList()
            else -> TextUtils.splitTags(tagsRaw?.toString().orEmpty())
        }
        val tagTypes = mutableMapOf<String, String>()
        if (tagsRaw is JSONObject) {
            tagsRaw.keys().forEach { name ->
                (tagsRaw.opt(name) as? JSONObject)?.optString("type")?.let { tagTypes[name] = it }
            }
        }
        val sample = item.optString("sample_url").ifBlank {
            item.optString("jpeg_url")
        }
        return Post(
            site = id,
            id = postId.toString(),
            previewUrl = if (settings.highQualityThumb && sample.isNotBlank()) {
                sample
            } else {
                item.optString("preview_url")
            },
            sampleUrl = sample,
            fallbackCoverUrl = item.optString("preview_url"),
            fileUrl = fileUrl,
            width = item.optInt("width"),
            height = item.optInt("height"),
            ext = ext,
            tags = tagList,
            tagTypes = tagTypes,
            score = item.optInt("score"),
            rating = TextUtils.normalizeRating(item.optString("rating", "s")),
            pageUrl = "$baseUrl/post/show/$postId",
            source = item.optString("source"),
            author = item.optString("author"),
            kindHint = if (TextUtils.isVideoExt(ext)) MediaKind.VIDEO else MediaKind.IMAGE,
        )
    }
}
