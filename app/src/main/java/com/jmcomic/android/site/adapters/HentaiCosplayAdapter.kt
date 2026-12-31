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
import com.jmcomic.android.net.UserAgents
import com.jmcomic.android.site.BaseSiteAdapter
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * hentai-cosplay-xxx.com rule ported from hentaicosplay.ts.
 * The site has fixed list path ranks instead of tags; a detail article embeds
 * every original image in a[data-modal-gallery-image-item].
 */
class HentaiCosplayAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {
    override val id: String = "hentaicosplay"
    override val name: String = "HentaiCosplay"
    override val baseUrl: String = BASE
    override val capabilities = SiteCapabilities(detail = false, ratingFilters = emptyList())

    // The site serves a completely different (mobile) markup to WebView/mobile
    // UAs. The supplied rule targets its desktop layout, so keep desktop UA on
    // API and image requests even after WebLogin saved a mobile WebView UA.
    private val desktopHeaders = mapOf(
        "User-Agent" to UserAgents.DEFAULT,
        "Accept-Language" to UserAgents.LANGUAGE,
    )

    override fun mediaHeaders(): Map<String, String> = desktopHeaders

    private data class Detail(val title: String, val tags: List<String>, val items: List<MediaItem>)
    private val cache = ConcurrentHashMap<String, Detail>()

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val keyword = normalizeTags(query.tags)
        val suffix = if (page > 1) "page/$page/" else ""
        val ranks = keyword.split(Regex("\\s+")).filter { it.isNotBlank() }
            .map { rankPathOf(it) }
        val url = when {
            ranks.isNotEmpty() && ranks.all { it != null } -> BASE + ranks.last() + suffix
            keyword.isNotBlank() -> "$BASE/search/keyword/${encode(keyword)}/$suffix"
            else -> "$BASE/search/$suffix"
        }
        val html = http.getText(
            siteId = id, url = url, headers = desktopHeaders, referer = "$BASE/",
            timeoutSec = 28, retries = 1, limiterIntervalSec = 0.6,
        )
        val doc = Jsoup.parse(html, BASE)
        val posts = mutableListOf<Post>()
        doc.select(".image-list-item").forEach { card ->
            val link = card.selectFirst("a[href^='/image/']") ?: card.selectFirst("a[href*='/image/']")
                ?: return@forEach
            val rawHref = link.attr("href")
            val href = link.absUrl("href").ifBlank { TextUtils.resolve(BASE, rawHref) }
            val img = card.selectFirst("img") ?: return@forEach
            val rawImage = img.attr("data-src").ifBlank { img.attr("src") }
            val preview = TextUtils.resolve(BASE, rawImage)
            if (preview.isBlank()) return@forEach
            val slug = sharedRegex("^/image/([^/]+)/?$").find(rawHref)?.groupValues?.get(1)
                ?: href.substringAfter("/image/").trimEnd('/')
            if (slug.isBlank()) return@forEach
            val title = card.selectFirst(".image-list-item-title")?.text()?.trim().orEmpty()
            posts.add(
                Post(
                    site = id,
                    id = slug,
                    title = title.ifBlank { "HentaiCosplay $slug" },
                    previewUrl = preview.replace(sharedRegex("/p=[^/]+/"), "/p=700/"),
                    sampleUrl = preview.replace(sharedRegex("/p=[^/]+/"), "/p=700/"),
                    width = 1280,
                    height = 1707,
                    ext = "webp",
                    rating = "e",
                    pageUrl = href,
                    source = href,
                ),
            )
        }
        return GalleryPage(posts = posts, page = page, hasMore = posts.isNotEmpty())
    }

    override suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent {
        val detail = cache[post.id] ?: loadDetail(post).also { if (it.items.isNotEmpty()) cache[post.id] = it }
        if (detail.items.isEmpty()) throw ParseException("HentaiCosplay 详情页没有可用图片")
        onPartial(detail.items.toList())
        return AlbumContent(postKey = post.key, postId = post.id, title = detail.title, items = detail.items)
    }

    private suspend fun loadDetail(post: Post): Detail {
        val detailUrl = "$BASE/image/${encode(post.id)}/"
        val html = http.getText(
            siteId = id, url = detailUrl, headers = desktopHeaders,
            referer = post.pageUrl.ifBlank { "$BASE/" },
            timeoutSec = 28, retries = 1, limiterIntervalSec = 0.6,
        )
        val doc = Jsoup.parse(html, BASE)
        val seen = mutableSetOf<String>()
        val items = mutableListOf<MediaItem>()
        doc.select("a[data-modal-gallery-image-item][href]").forEach { anchor ->
            val raw = anchor.attr("href").trim()
            val file = TextUtils.resolve(BASE, raw)
            if (file.isBlank() || !seen.add(file)) return@forEach
            val preview = thumbOf(file, "p=700")
            items.add(
                MediaItem(
                    id = TextUtils.sha1(file),
                    url = file,
                    previewUrl = preview,
                    sampleUrl = preview,
                    width = 1280,
                    height = 1707,
                    ext = TextUtils.extFromUrl(file, "webp"),
                    pageUrl = detailUrl,
                ),
            )
        }
        val title = doc.selectFirst("#title h2")?.text()?.trim().orEmpty()
            .ifBlank { doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim().orEmpty() }
            .ifBlank { doc.title().trim() }
            .ifBlank { post.displayTitle }
        val tags = doc.select("#detail_tag a[href*='/search/tag/']")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        return Detail(title, tags, items)
    }

    private fun thumbOf(url: String, size: String): String {
        val withSize = url.replace(sharedRegex("/p=[^/]+/"), "/$size/")
        if (withSize != url) return withSize
        return url.replace(sharedRegex("/([^/]+)$"), "/$size/$1")
    }

    private fun rankPathOf(token: String): String? {
        val term = token.trim().lowercase()
        return RANKS.firstOrNull { it.first.equals(term, true) || it.second.any { a -> a == term } }?.third
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        private const val BASE = "https://hentai-cosplay-xxx.com"
        private val RANKS = listOf(
            Triple("最新", listOf("new", "latest"), "/search/"),
            Triple("最近浏览", listOf("recent", "recently"), "/recently/"),
            Triple("排行", listOf("rank", "ranking"), "/ranking/"),
            Triple("下载榜", listOf("download", "dl"), "/ranking-download/"),
            Triple("喜欢榜", listOf("like", "likes"), "/ranking-like/"),
            Triple("收藏榜", listOf("bookmark", "fav"), "/ranking-bookmark/"),
        )
    }
}
