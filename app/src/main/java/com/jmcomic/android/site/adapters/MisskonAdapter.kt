package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.sharedRegex

import com.jmcomic.android.core.ParseException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.AlbumContent
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.site.BaseSiteAdapter
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

/**
 * misskon.com rule ported from the supplied misskon.ts.
 * Lists are WordPress article cards; a post's full image set comes from the
 * WP REST content.rendered field (detail pages are split across pages).
 */
class MisskonAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {
    override val id: String = "misskon"
    override val name: String = "Misskon"
    override val baseUrl: String = BASE
    override val capabilities = SiteCapabilities(detail = false, ratingFilters = emptyList())

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val keyword = normalizeTags(query.tags)
        val url = buildString {
            append(BASE).append('/')
            if (page > 1) append("page/").append(page).append('/')
            if (keyword.isNotBlank()) {
                append("?s=").append(URLEncoder.encode(keyword, "UTF-8").replace("+", "%20"))
            }
        }
        val html = http.getText(
            siteId = id,
            url = url,
            referer = "$BASE/",
            timeoutSec = 28,
            retries = 1,
            limiterIntervalSec = 0.6,
        )
        val doc = Jsoup.parse(html, BASE)
        val posts = mutableListOf<Post>()
        doc.select("article.item-list").forEach { article ->
            val link = article.selectFirst(".post-thumbnail a[href], h2.post-box-title a[href]")
                ?: return@forEach
            val href = link.absUrl("href").ifBlank { TextUtils.resolve(BASE, link.attr("href")) }
            val idMatch = sharedRegex("/(\\d+)-").find(href) ?: return@forEach
            val postId = idMatch.groupValues[1]
            val img = article.selectFirst(".post-thumbnail img") ?: return@forEach
            val raw = img.attr("data-src").ifBlank {
                img.attr("data-srcset").substringBefore(',').trim().substringBefore(' ')
            }
            val preview = TextUtils.resolve(BASE, raw)
            if (!preview.startsWith("http")) return@forEach
            val title = article.selectFirst("h2.post-box-title a")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: "Misskon $postId"
            val tags = article.select(".post-cats a").mapNotNull { it.text().trim().takeIf(String::isNotBlank) }
            val count = sharedRegex("(?i)\\((\\d+)\\s*photos?\\)")
                .find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            posts.add(
                Post(
                    site = this@MisskonAdapter.id,
                    id = postId,
                    title = title,
                    previewUrl = preview,
                    sampleUrl = preview,
                    width = 600,
                    height = 315,
                    ext = "webp",
                    tags = tags,
                    rating = "e",
                    pageUrl = href,
                    source = href,
                    itemCount = count,
                    extra = mapOf("media_count" to count.toString()),
                ),
            )
        }
        return GalleryPage(posts = posts, page = page, hasMore = posts.isNotEmpty())
    }

    override suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent {
        val text = http.getText(
            siteId = id,
            url = "$BASE/wp-json/wp/v2/posts/${post.id}?_fields=id,title,content,link,date",
            headers = mapOf("Accept" to "application/json,text/plain,*/*"),
            referer = post.pageUrl.ifBlank { "$BASE/" },
            timeoutSec = 30,
            retries = 1,
            limiterIntervalSec = 0.6,
            accept = "application/json,text/plain,*/*",
        )
        val data = JSONObject(text)
        val html = data.optJSONObject("content")?.optString("rendered").orEmpty()
        val doc = Jsoup.parse(html, BASE)
        val dimension = sharedRegex("(?i)Dimensions:</strong>\\s*(\\d+)\\s*(?:&#215;|×|x)\\s*(\\d+)")
            .find(html)
        val width = dimension?.groupValues?.get(1)?.toIntOrNull() ?: 2000
        val height = dimension?.groupValues?.get(2)?.toIntOrNull() ?: 3000
        val link = data.optString("link").ifBlank { post.pageUrl.ifBlank { "$BASE/${post.id}/" } }
        val seen = mutableSetOf<String>()
        val items = mutableListOf<MediaItem>()
        doc.select("img").forEach { img ->
            val raw = img.attr("src").ifBlank { img.attr("data-src") }
            val src = TextUtils.resolve(BASE, raw)
            if (!sharedRegex("(?i)^https?://[^/]*misskon\\.com/").containsMatchIn(src)) return@forEach
            if (!seen.add(src)) return@forEach
            items.add(
                MediaItem(
                    id = TextUtils.sha1(src),
                    url = src,
                    previewUrl = src,
                    sampleUrl = src,
                    width = width,
                    height = height,
                    ext = TextUtils.extFromUrl(src, "webp"),
                    pageUrl = link,
                ),
            )
        }
        if (items.isEmpty()) throw ParseException("Misskon 正文没有可用图片")
        onPartial(items.toList())
        return AlbumContent(postKey = post.key, postId = post.id, title = post.displayTitle, items = items)
    }

    companion object {
        private const val BASE = "https://misskon.com"
    }
}
