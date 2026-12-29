package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.ParseException
import com.jmcomic.android.core.ChallengeException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.net.WebHtmlFetcher
import com.jmcomic.android.site.BaseSiteAdapter
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.net.URLEncoder

/** danbooru.donmai.us JSON API (`gallery/adapters/danbooru.py`). */
class DanbooruAdapter(
    http: HttpEngine,
    settings: Settings,
    private val webFetcher: WebHtmlFetcher? = null,
) : BaseSiteAdapter(http, settings) {

    override val id: String = "danbooru"
    override val name: String = "Danbooru"
    override val baseUrl: String = "https://danbooru.donmai.us"

    override val handlesWebChallenge: Boolean
        get() = webFetcher != null

    override val capabilities = SiteCapabilities(
        detail = false,
        tagSuggest = true,
    )

    override suspend fun search(query: SearchQuery): GalleryPage {
        val tags = buildTags(query)
        val data = getJsonWithFallback(
            url = "$baseUrl/posts.json",
            params = linkedMapOf(
                "tags" to tags,
                "page" to query.page.toString(),
                "limit" to "40",
            ),
            timeoutSec = 20,
        )
        val array = data as? JSONArray ?: throw ParseException("Danbooru 返回了异常数据")
        val posts = (0 until array.length()).mapNotNull { parse(array.optJSONObject(it)) }
        val hasMore = posts.size >= 40 && query.page < 1000
        return GalleryPage(posts = posts, page = query.page, hasMore = hasMore)
    }

    override suspend fun popular(query: SearchQuery): GalleryPage {
        val period = query.period.ifBlank { "week" }
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val result = runCatching {
            getJsonWithFallback(
                url = "$baseUrl/explore/posts/popular.json",
                params = mapOf("date" to date, "scale" to period),
                timeoutSec = 22,
            )
        }.getOrNull()
        val array: JSONArray = (result as? JSONArray) ?: (
            getJsonWithFallback(
                url = "$baseUrl/posts.json",
                params = mapOf("tags" to "order:rank", "limit" to "40"),
                timeoutSec = 22,
            ) as? JSONArray ?: throw ParseException("Danbooru 榜单不可用")
            )
        val posts = (0 until array.length()).mapNotNull { parse(array.optJSONObject(it)) }
        return GalleryPage(posts = posts, page = 1, hasMore = false)
    }

    override suspend fun suggestTags(prefix: String, limit: Int): List<String> {
        if (prefix.isBlank()) return emptyList()
        return runCatching {
            val data = getJsonWithFallback(
                url = "$baseUrl/tags.json",
                params = mapOf("search[name_matches]" to "$prefix*", "limit" to limit.toString()),
                timeoutSec = 12,
            ) as? JSONArray ?: return emptyList()
            (0 until data.length()).mapNotNull {
                data.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank)
            }
        }.getOrDefault(emptyList())
    }

    private fun buildTags(query: SearchQuery): String {
        val parts = normalizeTags(query.tags).split(' ').filter { it.isNotBlank() }.toMutableList()
        if (effectiveRating(query) == "safe" && parts.none { it.startsWith("rating:") }) {
            parts.add("rating:g")
        }
        return parts.joinToString(" ")
    }

    /**
     * Danbooru fronts its JSON API with a Cloudflare challenge that WebView
     * passes using its browser fingerprint without issuing cf_clearance; the
     * same cookies therefore keep failing in OkHttp. Fall back to reading the
     * API response through the shared WebView engine after a challenge.
     */
    private suspend fun getJsonWithFallback(
        url: String,
        params: Map<String, String>,
        timeoutSec: Long,
    ): Any {
        return try {
            http.getJson(
                siteId = id,
                url = url,
                params = params,
                referer = referer,
                timeoutSec = timeoutSec,
                limiterIntervalSec = 0.3,
            )
        } catch (challenge: ChallengeException) {
            val fetcher = webFetcher ?: throw challenge
            val fullUrl = buildUrl(url, params)
            val text = fetcher.fetchText(id, fullUrl, timeoutMs = 30_000) ?: throw challenge
            http.parseJson(text)
        }
    }

    private fun buildUrl(url: String, params: Map<String, String>): String {
        if (params.isEmpty()) return url
        fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        return url + (if (url.contains('?')) "&" else "?") +
            params.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
    }

    private fun parse(item: JSONObject?): Post? {
        if (item == null) return null
        val postId = item.optLong("id", 0L)
        if (postId <= 0) return null
        val fileUrl = item.optString("file_url").ifBlank { item.optString("large_file_url") }
        if (fileUrl.isBlank()) return null
        val ext = item.optString("file_ext").ifBlank { TextUtils.extFromUrl(fileUrl) }
        val tags = mutableListOf<String>()
        val tagTypes = linkedMapOf<String, String>()
        fun add(group: String, type: String) {
            TextUtils.splitTags(item.optString(group)).forEach {
                if (it !in tags) tags.add(it)
                tagTypes[it] = type
            }
        }
        add("tag_string_artist", "artist")
        add("tag_string_copyright", "copyright")
        add("tag_string_character", "character")
        add("tag_string_general", "general")
        add("tag_string_meta", "meta")
        if (tags.isEmpty()) TextUtils.splitTags(item.optString("tag_string")).forEach { tags.add(it) }
        return Post(
            site = id,
            id = postId.toString(),
            previewUrl = item.optString("preview_file_url"),
            sampleUrl = item.optString("large_file_url"),
            fileUrl = fileUrl,
            width = item.optInt("image_width"),
            height = item.optInt("image_height"),
            ext = ext,
            tags = tags,
            tagTypes = tagTypes,
            score = item.optInt("score"),
            rating = TextUtils.normalizeRating(item.optString("rating", "s")),
            pageUrl = "$baseUrl/posts/$postId",
            source = item.optString("source"),
            kindHint = if (TextUtils.isVideoExt(ext)) MediaKind.VIDEO else MediaKind.IMAGE,
            extra = mapOf("file_size" to item.optLong("file_size", 0L).toString()),
        )
    }
}
