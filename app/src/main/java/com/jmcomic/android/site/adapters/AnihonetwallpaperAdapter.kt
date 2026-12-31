package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.sharedRegex

import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.site.BaseSiteAdapter
import org.jsoup.Jsoup
import java.net.URLEncoder

/**
 * anihonetwallpaper.com rule ported from anihonetwallpaper.ts.
 * Unlike the first three cosplay-style list sites, this one keeps the regular
 * waterfall card display: each post is a single image/link.
 */
class AnihonetwallpaperAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {
    override val id: String = "anihonetwallpaper"
    override val name: String = "Anihonetwallpaper"
    override val baseUrl: String = BASE
    override val capabilities = SiteCapabilities(detail = false, ratingFilters = emptyList())

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val keyword = normalizeTags(query.tags)
        val url = buildString {
            append(BASE).append("/page/").append(page)
            if (keyword.isNotBlank()) {
                append("?s=").append(URLEncoder.encode(keyword, "UTF-8").replace("+", "%20"))
            }
        }
        val html = http.getText(
            siteId = id, url = url, referer = "$BASE/",
            timeoutSec = 28, retries = 1, limiterIntervalSec = 0.6,
        )
        val doc = Jsoup.parse(html, BASE)
        val posts = mutableListOf<Post>()
        doc.select("main .post_box").forEach { el ->
            val a = el.selectFirst(".posttitle a") ?: return@forEach
            val href = a.absUrl("href").ifBlank { TextUtils.resolve(BASE, a.attr("href")) }
            val img = el.selectFirst(".thumbnail-image") ?: return@forEach
            val preview = TextUtils.resolve(BASE, img.attr("data-src").ifBlank { img.attr("src") })
            if (href.isBlank() || preview.isBlank()) return@forEach
            val postId = sharedRegex("(\\d+)").find(href)?.groupValues?.get(1) ?: return@forEach
            val file = originalUrl(preview)
            val width = TextUtils.toInt(img.attr("width"), 0)
            val height = TextUtils.toInt(img.attr("height"), 0)
            val tags = el.select(".itiran a[rel*=tag]").map { it.text().trim() }
                .filter { it.isNotBlank() }
            posts.add(
                Post(
                    site = this@AnihonetwallpaperAdapter.id,
                    id = postId,
                    title = a.text().trim().ifBlank { "Anihonetwallpaper $postId" },
                    previewUrl = preview,
                    sampleUrl = preview,
                    fileUrl = file,
                    width = width,
                    height = height,
                    ext = TextUtils.extFromUrl(file, "jpg"),
                    tags = tags,
                    rating = "e",
                    pageUrl = href,
                    source = href,
                    itemCount = 1,
                ),
            )
        }
        return GalleryPage(posts = posts, page = page, hasMore = posts.isNotEmpty())
    }

    private fun originalUrl(preview: String): String {
        return if (sharedRegex("i\\d+\\.wp\\.com/").containsMatchIn(preview)) {
            preview.replace(sharedRegex("i\\d+\\.wp\\.com/"), "")
                .replace(sharedRegex("\\?fit=\\d+,\\d+"), "")
        } else {
            preview.replace(sharedRegex("(?i)-\\d+x\\d+\\.(jpg|jpeg|png|webp)"), ".$1")
        }
    }

    companion object {
        private const val BASE = "https://anihonetwallpaper.com"
    }
}
