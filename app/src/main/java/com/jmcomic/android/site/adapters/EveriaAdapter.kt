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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder

/**
 * everia.club rule ported from everia.ts.
 * 日本/韩国/中国/角色扮演/泰国 are site category paths; unmatched text is a WP
 * search. Article images are read in one request from WP REST content.rendered.
 */
class EveriaAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {
    override val id: String = "everia"
    override val name: String = "Everia"
    override val baseUrl: String = BASE
    override val capabilities = SiteCapabilities(detail = false, ratingFilters = emptyList())

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val keyword = normalizeTags(query.tags)
        val suffix = if (page > 1) "page/$page/" else ""
        val url = buildString {
            val category = resolveCategoryPath(keyword)
            when {
                category != null -> append(BASE).append(category).append(suffix)
                keyword.isNotBlank() -> append(BASE).append('/').append(suffix)
                    .append("?s=").append(encode(keyword))
                else -> append(BASE).append('/').append(suffix)
            }
        }
        val html = http.getText(
            siteId = id, url = url, referer = "$BASE/",
            timeoutSec = 28, retries = 1, limiterIntervalSec = 0.6,
        )
        val doc = Jsoup.parse(html, BASE)
        val posts = mutableListOf<Post>()
        val grid = doc.select(".rt-grid-item")
        if (grid.isNotEmpty()) {
            grid.forEach { card ->
                val link = card.selectFirst("a.tpg-post-link[href]")
                    ?: card.selectFirst("a[href]") ?: return@forEach
                val href = link.absUrl("href").ifBlank { TextUtils.resolve(BASE, link.attr("href")) }
                val img = card.selectFirst("img.rt-img-responsive, img") ?: return@forEach
                val preview = TextUtils.resolve(BASE, img.attr("data-src").ifBlank { img.attr("src") })
                if (href.isBlank() || preview.isBlank()) return@forEach
                val id = card.attr("data-id").ifBlank { href }
                val title = card.selectFirst(".entry-title")?.text()?.trim().orEmpty()
                posts.add(
                    Post(
                        site = this.id, id = id,
                        title = title.ifBlank { "Everia $id" },
                        previewUrl = preview, sampleUrl = preview,
                        width = img.attr("width").toIntOrNull() ?: 1000,
                        height = img.attr("height").toIntOrNull() ?: 1500,
                        ext = "webp", rating = "e", pageUrl = href, source = href,
                    ),
                )
            }
        } else {
            doc.select("article[id^=post-]").forEach { article ->
                val link = article.selectFirst("a.thumbnail-link[href]") ?: return@forEach
                val href = link.absUrl("href").ifBlank { TextUtils.resolve(BASE, link.attr("href")) }
                val img = article.selectFirst("img.wp-post-image, img") ?: return@forEach
                val preview = TextUtils.resolve(BASE, img.attr("data-src").ifBlank { img.attr("src") })
                if (href.isBlank() || preview.isBlank()) return@forEach
                val id = article.id().removePrefix("post-").ifBlank { href }
                val title = article.selectFirst(".search-entry-title a, h2")?.text()?.trim().orEmpty()
                posts.add(
                    Post(
                        site = this.id, id = id,
                        title = title.ifBlank { "Everia $id" },
                        previewUrl = preview, sampleUrl = preview,
                        width = img.attr("width").toIntOrNull() ?: 1000,
                        height = img.attr("height").toIntOrNull() ?: 1500,
                        ext = "webp", rating = "e", pageUrl = href, source = href,
                    ),
                )
            }
        }
        return GalleryPage(posts = posts, page = page, hasMore = posts.isNotEmpty())
    }

    override suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent {
        val slug = articleSlug(post)
        val text = http.getText(
            siteId = id,
            url = "$BASE/wp-json/wp/v2/posts?slug=${encode(slug)}&_fields=id,title,content",
            headers = mapOf("Accept" to "application/json,text/plain,*/*"),
            referer = post.pageUrl.ifBlank { "$BASE/" },
            timeoutSec = 30, retries = 1, limiterIntervalSec = 0.6,
            accept = "application/json,text/plain,*/*",
        )
        val rows = runCatching { JSONArray(text) }.getOrElse {
            throw ParseException("Everia REST 返回了异常数据")
        }
        val obj = rows.optJSONObject(0) ?: throw ParseException("Everia 未找到文章")
        val titleHtml = obj.optJSONObject("title")?.optString("rendered").orEmpty()
        val title = Jsoup.parse(titleHtml).text().trim().ifBlank { post.displayTitle }
        val content = obj.optJSONObject("content")?.optString("rendered").orEmpty()
        val doc = Jsoup.parse(content, BASE)
        val seen = mutableSetOf<String>()
        val items = mutableListOf<MediaItem>()
        doc.select("img[src]").forEach { img ->
            val src = TextUtils.resolve(BASE, img.attr("src").trim())
            if (!src.startsWith("http")) return@forEach
            if (!sharedRegex("(?i)\\.(webp|jpe?g|png|gif)(\\?|$)").containsMatchIn(src)) return@forEach
            if (!seen.add(src)) return@forEach
            val size = sizeOf(src)
            items.add(
                MediaItem(
                    id = TextUtils.sha1(src), url = src, previewUrl = src, sampleUrl = src,
                    width = size.first, height = size.second, ext = TextUtils.extFromUrl(src, "webp"),
                    pageUrl = post.pageUrl,
                ),
            )
        }
        if (items.isEmpty()) throw ParseException("Everia 正文没有可用图片")
        onPartial(items.toList())
        return AlbumContent(postKey = post.key, postId = post.id, title = title, items = items)
    }

    private fun articleSlug(post: Post): String {
        val path = runCatching { URI(post.pageUrl).path }.getOrNull()
            ?: post.pageUrl.substringBefore('?').substringAfter("://").substringAfter('/')
        val segments = path.split('/').filter { it.isNotBlank() }
        val raw = segments.getOrNull(3) ?: post.id
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }

    private fun sizeOf(url: String): Pair<Int, Int> {
        val host = runCatching { URI(url).host }.getOrNull()?.lowercase().orEmpty()
        val width = when {
            host.endsWith("karubox.top") -> 1000
            host.endsWith("remu.airibox.top") -> 1060
            host.endsWith("miya.fujibox.top") -> 1128
            else -> 1000
        }
        return width to 1500
    }

    private fun resolveCategoryPath(keyword: String): String? {
        val tokens = keyword.trim().split(sharedRegex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null
        val paths = tokens.map { token ->
            val term = token.lowercase()
            if (term in HOME_ALIASES) "/" else CATEGORIES.firstOrNull {
                it.first.equals(term, true) || it.second == term || it.third == term
            }?.let { "/${it.second}/" }
        }
        return if (paths.all { it != null }) paths.last() else null
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        private const val BASE = "https://everia.club"
        private val CATEGORIES = listOf(
            Triple("日本", "japan-gallery", "japan"),
            Triple("韩国", "korea-gallery", "korea"),
            Triple("中国", "china-gallery", "china"),
            Triple("角色扮演", "cosplay-gallery", "cosplay"),
            Triple("泰国", "thailand-gallery", "thailand"),
        )
        private val HOME_ALIASES = setOf("首页", "home", "all")
    }
}
