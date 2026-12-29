package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.ParseException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.site.BaseSiteAdapter
import android.net.Uri
import org.json.JSONObject

/**
 * anime-pictures.net public JSON API. The original host needs the long-lived
 * `kira=2` cookie, installed on first use (`gallery/adapters/animepictures.py`).
 */
class AnimePicturesAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {

    override val id: String = "animepictures"
    override val name: String = "Anime Pictures"
    override val baseUrl: String = "https://anime-pictures.net"

    override val capabilities = SiteCapabilities(detail = true)

    init {
        if (http.cookies.countForSite(id) == 0) {
            http.cookies.put(id, "kira", "2", domain = ".anime-pictures.net", secure = true)
        }
    }

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val params = linkedMapOf(
            "page" to (page - 1).toString(),
            "lang" to "zh_CN",
            "ldate" to "0",
        )
        val realTags = mutableListOf<String>()
        var order: String? = null
        normalizeTags(query.tags).split(' ').filter { it.isNotBlank() }.forEach { token ->
            if (token.startsWith("order_by:")) {
                order = token.substringAfter(':')
            } else {
                realTags.add(token)
            }
        }
        if (realTags.isNotEmpty()) params["search_tag"] = realTags.joinToString(" ")
        order?.let { params["order_by"] = it }
        val data = http.getJson(
            siteId = id,
            url = "$API/posts",
            params = params,
            referer = referer,
            timeoutSec = 20,
            limiterIntervalSec = 0.6,
        ) as? JSONObject ?: throw ParseException("Anime Pictures 返回了异常数据")
        val array = data.optJSONArray("posts") ?: throw ParseException("Anime Pictures 返回了异常数据")
        val posts = mutableListOf<Post>()
        for (i in 0 until array.length()) {
            val post = parse(array.optJSONObject(i)) ?: continue
            if (settings.safeMode && query.rating != "all" && post.rating != "s") continue
            posts.add(post)
        }
        val maxPages = data.optInt("max_pages", 0)
        return GalleryPage(
            posts = posts,
            page = page,
            hasMore = maxPages > 0 && page < maxPages,
            total = data.optInt("posts_count", 0),
        )
    }

    override suspend fun detail(post: Post): Post {
        return runCatching {
            val data = http.getJson(
                siteId = id,
                url = "$API/posts/${post.id}",
                referer = referer,
                timeoutSec = 18,
            ) as? JSONObject ?: return post
            val apiPost = data.optJSONObject("post") ?: JSONObject()
            val md5 = apiPost.optString("md5")
            val rawExt = apiPost.optString("ext", post.ext)
            val tags = mutableListOf<String>()
            val tagTypes = mutableMapOf<String, String>()
            val tagArray = data.optJSONArray("tags")
            if (tagArray != null) {
                for (i in 0 until tagArray.length()) {
                    val wrapper = tagArray.optJSONObject(i) ?: continue
                    val tag = wrapper.optJSONObject("tag") ?: continue
                    val name = tag.optString("tag").trim()
                    if (name.isEmpty()) continue
                    val jp = tag.optString("tag_jp").trim()
                    val label = if (jp.isNotEmpty()) "$name[$jp]" else name
                    tags.add(label)
                    tagTypes[label] = TAG_TYPES[tag.optInt("type", 5)] ?: "general"
                }
            }
            // The original is behind the official `pictures/get_image` endpoint.
            // It is Cloudflare-gated, so the WebView verification + large-preview
            // fallback cover failures.
            val remoteFile = data.optString("file_url").ifBlank {
                apiPost.optString("file_url")
            }
            val fileUrl = if (remoteFile.isNotBlank()) {
                "$ORIGINAL_API/pictures/get_image/${Uri.encode(remoteFile)}"
            } else if (md5.isNotBlank()) {
                "$ORIGINAL/${md5.take(3)}/$md5$rawExt"
            } else {
                post.fileUrl
            }
            post.copy(
                tags = tags.ifEmpty { post.tags },
                tagTypes = tagTypes,
                fileUrl = fileUrl,
                width = apiPost.optInt("width", post.width).takeIf { it > 0 } ?: post.width,
                height = apiPost.optInt("height", post.height).takeIf { it > 0 } ?: post.height,
                ext = normalizeExt(rawExt, post.ext),
                extra = post.extra + ("file_size" to apiPost.optLong("size", 0L).toString()),
            )
        }.getOrDefault(post)
    }

    private fun parse(item: JSONObject?): Post? {
        if (item == null) return null
        val postId = item.optString("id")
        val md5 = item.optString("md5")
        if (postId.isBlank() || md5.isBlank()) return null
        val rawExt = item.optString("ext", ".jpg")
        val ext = normalizeExt(rawExt, "jpg")
        val erotics = item.optInt("erotics", 0)
        val smallPreview = "$PREVIEW/${md5.take(3)}/${md5}_cp.avif"
        val bigPreview = "$PREVIEW/${md5.take(3)}/${md5}_bp.avif"
        return Post(
            site = id,
            id = postId,
            previewUrl = if (settings.highQualityThumb) bigPreview else smallPreview,
            sampleUrl = bigPreview,
            fallbackCoverUrl = smallPreview,
            // Resolved on detail: the list JSON does not expose file_url.
            fileUrl = "",
            width = item.optInt("width"),
            height = item.optInt("height"),
            ext = ext,
            score = item.optInt("score_number"),
            rating = if (erotics == 0) "s" else "q",
            pageUrl = "$baseUrl/posts/$postId",
            extra = mapOf("file_size" to item.optLong("size", 0L).toString()),
        )
    }

    private fun normalizeExt(raw: String, fallback: String): String {
        var ext = raw.trim().removePrefix(".").lowercase()
        if (ext == "jpeg") ext = "jpg"
        return if (ext in setOf("jpg", "png", "gif", "webp", "bmp", "avif")) ext else fallback
    }

    companion object {
        private const val API = "https://api.anime-pictures.net/api/v3"
        private const val PREVIEW = "https://opreviews.anime-pictures.net"
        private const val ORIGINAL_API = "https://api.anime-pictures.net"
        private const val ORIGINAL = "https://oimages.anime-pictures.net"
        private val TAG_TYPES = mapOf(
            1 to "character",
            2 to "reference",
            3 to "copyright",
            4 to "artist",
            5 to "general",
            6 to "copyright",
            7 to "meta",
        )
    }
}
