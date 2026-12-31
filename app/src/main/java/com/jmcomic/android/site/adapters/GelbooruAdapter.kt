package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.sharedRegex

import com.jmcomic.android.core.ParseException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.site.BaseSiteAdapter
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * gelbooru.com HTML listing (`gallery/adapters/gelbooru.py`). The site keeps a
 * `pid` offset of 42 and derives the original from the thumbnail path.
 */
class GelbooruAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {

    override val id: String = "gelbooru"
    override val name: String = "Gelbooru"
    override val baseUrl: String = "https://gelbooru.com"

    override val capabilities = SiteCapabilities(
        detail = true,
    )

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val params = linkedMapOf(
            "page" to "post",
            "s" to "list",
            "pid" to ((page - 1) * PER_PAGE).toString(),
        )
        val tags = buildTags(query)
        // Gelbooru redirects requests without `tags` to `tags=all`, dropping `pid`.
        // Always send a tags value so offset pagination survives redirects.
        params["tags"] = tags.ifBlank { "all" }
        val html = http.getText(
            siteId = id,
            url = "$baseUrl/index.php",
            params = params,
            referer = referer,
            timeoutSec = 22,
            limiterIntervalSec = 1.1,
        )
        val doc = Jsoup.parse(html, baseUrl)
        val cards = doc.select(".thumbnail-preview, article.thumbnail-preview")
        val posts = mutableListOf<Post>()
        for (card in cards) {
            parse(card)?.let { posts.add(it) }
        }
        val filtered = if (settings.safeMode && query.rating != "all") {
            posts.filter { it.rating in setOf("", "s") }
        } else {
            posts
        }
        return GalleryPage(
            posts = filtered,
            page = page,
            hasMore = posts.size >= PER_PAGE,
        )
    }

    override suspend fun popular(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val tags = buildList {
            val base = normalizeTags(query.tags)
            if (base.isNotEmpty()) add(base)
            add("sort:score:desc")
        }.joinToString(" ")
        val params = linkedMapOf(
            "page" to "post",
            "s" to "list",
            "pid" to ((page - 1) * PER_PAGE).toString(),
            "tags" to tags,
        )
        val html = http.getText(
            siteId = id,
            url = "$baseUrl/index.php",
            params = params,
            referer = referer,
            timeoutSec = 24,
            limiterIntervalSec = 1.1,
        )
        val doc = Jsoup.parse(html, baseUrl)
        val posts = doc.select(".thumbnail-preview, article.thumbnail-preview")
            .mapNotNull { parse(it) }
        val filtered = if (settings.safeMode && query.rating != "all") {
            posts.filter { it.rating in setOf("", "s") }
        } else {
            posts
        }
        return GalleryPage(posts = filtered, page = page, hasMore = posts.size >= PER_PAGE)
    }

    /**
     * Gelbooru thumbnails are always .jpg while originals can be png/gif/webp/mp4,
     * so the list cannot know the real file URL. Resolve the exact original from
     * the post detail page when opening or downloading a post.
     */
    override suspend fun detail(post: Post): Post {
        if (post.id.isBlank()) return post
        val html = http.getText(
            siteId = id,
            url = "$baseUrl/index.php",
            params = linkedMapOf("page" to "post", "s" to "view", "id" to post.id),
            referer = post.pageUrl.ifBlank { referer },
            timeoutSec = 22,
            limiterIntervalSec = 1.1,
        )
        val doc = Jsoup.parse(html, baseUrl)
        val section = doc.selectFirst("section.image-container[data-id]")
        val videoSrc = doc.selectFirst("video source")?.attr("src")
            ?.takeIf { TextUtils.isVideoExt(TextUtils.extFromUrl(it)) }
            ?: doc.selectFirst("video")?.attr("src")
                ?.takeIf { TextUtils.isVideoExt(TextUtils.extFromUrl(it)) }
        val ogImage = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.contains("/images/", true) }
        val originalLink = doc.select("a[href*=\"/images/\"]")
            .firstOrNull { it.text().contains("Original", ignoreCase = true) }
            ?.attr("href")
        val rawFileUrl = when {
            !videoSrc.isNullOrBlank() -> videoSrc
            !ogImage.isNullOrBlank() -> ogImage
            !originalLink.isNullOrBlank() -> originalLink
            else -> return post
        }
        val fileUrl = TextUtils.resolve(baseUrl, rawFileUrl)
        val sampleUrl = doc.getElementById("image")?.attr("src")
            ?.takeIf { it.contains("/samples/", true) }
            ?.let { TextUtils.resolve(baseUrl, it) }
            .orEmpty()
        val isVideo = !videoSrc.isNullOrBlank()
        val ext = section?.attr("data-file-ext")?.removePrefix(".")?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: TextUtils.extFromUrl(fileUrl, "jpg")
        val width = TextUtils.toInt(section?.attr("data-width"), post.width)
        val height = TextUtils.toInt(section?.attr("data-height"), post.height)
        val tags = section?.attr("data-tags")?.split(' ')
            ?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
            ?: post.tags
        val rating = section?.attr("data-rating")?.takeIf { it.isNotBlank() }
            ?.let { TextUtils.normalizeRating(it) } ?: post.rating
        val resolved = post.withDetails(
            fileUrl = fileUrl,
            sampleUrl = sampleUrl.ifBlank { post.sampleUrl },
            width = width,
            height = height,
            ext = ext,
            tags = tags,
        ).copy(
            rating = rating,
            kindHint = if (isVideo) MediaKind.VIDEO else MediaKind.IMAGE,
        )
        val item = MediaItem(
            id = post.id,
            url = resolved.fileUrl,
            previewUrl = resolved.previewUrl,
            sampleUrl = resolved.sampleUrl,
            width = resolved.width,
            height = resolved.height,
            ext = resolved.ext,
            kind = resolved.kindHint,
            pageUrl = resolved.pageUrl,
        )
        return resolved.copy(images = listOf(item))
    }

    private fun buildTags(query: SearchQuery): String {
        val parts = normalizeTags(query.tags).split(' ').filter { it.isNotBlank() }.toMutableList()
        if (effectiveRating(query) == "safe" && parts.none { it.startsWith("rating:") }) {
            parts.add("rating:general")
        }
        return parts.joinToString(" ")
    }

    private fun parse(card: Element): Post? {
        val anchor = card.selectFirst("a[href*=\"id=\"]") ?: card.selectFirst("a")
        val image = card.selectFirst("img")
        if (anchor == null || image == null) return null
        val href = anchor.attr("href")
        val rawId = anchor.id().ifBlank {
            sharedRegex("id=(\\d+)").find(href)?.groupValues?.get(1).orEmpty()
        }
        val postId = rawId.removePrefix("p")
        if (postId.isBlank()) return null
        var thumb = image.attr("src").ifBlank { image.attr("data-src") }
        if (thumb.isBlank()) return null
        thumb = TextUtils.resolve(baseUrl, thumb)
        val title = image.attr("title")
        val tokens = title.split(' ').filter { it.isNotBlank() }
        var rating = ""
        var score = 0
        val tags = mutableListOf<String>()
        for (token in tokens) {
            val lowered = token.lowercase()
            when {
                lowered.startsWith("rating:") -> rating = TextUtils.normalizeRating(token.substringAfter(':'))
                lowered.startsWith("score:") -> score = TextUtils.toInt(token.substringAfter(':'))
                else -> tags.add(token)
            }
        }
        // Thumbnails are always .jpg; the original may be png/gif/webp/video.
        // Leave fileUrl empty so detail() resolves the exact original on demand.
        val sampleUrl = thumb.replace("/thumbnails/", "/samples/")
            .replace(sharedRegex("/thumbnail_(?=[^/]+$)"), "/sample_")
            .takeIf { it != thumb }.orEmpty()
        val isVideo = title.contains("video", ignoreCase = true) ||
            card.selectFirst("video") != null
        return Post(
            site = id,
            id = postId,
            previewUrl = if (settings.highQualityThumb && sampleUrl.isNotBlank()) sampleUrl else thumb,
            sampleUrl = sampleUrl,
            fallbackCoverUrl = thumb,
            fileUrl = "",
            ext = if (isVideo) "mp4" else "jpg",
            tags = tags,
            score = score,
            rating = rating.ifBlank { if (settings.safeMode) "s" else "" },
            pageUrl = TextUtils.resolve(baseUrl, href),
            kindHint = if (isVideo) MediaKind.VIDEO else MediaKind.IMAGE,
        )
    }

    companion object {
        private const val PER_PAGE = 42
    }
}
