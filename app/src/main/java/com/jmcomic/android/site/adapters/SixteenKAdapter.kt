package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.sharedRegex

import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.AlbumContent
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.net.WebHtmlFetcher
import com.jmcomic.android.core.Logx
import com.jmcomic.android.site.BaseSiteAdapter
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * 16knote.com / 16k.club server-rendered waterfall. A post can hold a video or
 * a sequence of images; the media list is only available on the detail page.
 */
class SixteenKAdapter(
    http: HttpEngine,
    settings: Settings,
    private val key: String,
    private val webFetcher: WebHtmlFetcher? = null,
) : BaseSiteAdapter(http, settings) {

    private data class SiteConfig(
        val id: String,
        val displayName: String,
        val host: String,
        val pageSize: Int,
        val cardSelector: String,
        val linkSelector: String,
        val mediaSelector: String,
        val badgeSelector: String,
        val rating: String,
        val proxiedThumb: Boolean,
        val keepEmptyCards: Boolean = false,
    )

    private val config: SiteConfig = CONFIGS[key] ?: CONFIGS.getValue("16knote")

    override val id: String = config.id
    override val name: String = config.displayName
    override val baseUrl: String = "https://${config.host}"

    override val capabilities = SiteCapabilities(detail = true)

    override val handlesWebChallenge: Boolean
        get() = id == "16kclub" && webFetcher != null

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        if (settings.safeMode && query.rating != "all" && config.rating == "e") {
            return GalleryPage(posts = emptyList(), page = page, hasMore = false)
        }
        val listUrl = "$baseUrl/?p=$page&size=${config.pageSize}"
        val html = try {
            http.getText(
                siteId = id,
                url = "$baseUrl/",
                params = mapOf("p" to page.toString(), "size" to config.pageSize.toString()),
                referer = referer,
                timeoutSec = 22,
                limiterIntervalSec = 0.6,
            )
        } catch (error: Exception) {
            webFallback(listUrl) ?: throw error
        }
        val doc = Jsoup.parse(html, baseUrl)
        val posts = doc.select(config.cardSelector).mapNotNull { card ->
            parseList(card)
        }
        return GalleryPage(
            posts = posts,
            page = page,
            hasMore = posts.size >= config.pageSize,
        )
    }

    override suspend fun detail(post: Post): Post {
        return runCatching {
            val detailUrl = "$baseUrl/post/${post.id}/"
            val html = try {
                http.getText(
                    siteId = id,
                    url = detailUrl,
                    referer = referer,
                    timeoutSec = 22,
                    limiterIntervalSec = 0.6,
                )
            } catch (error: Exception) {
                webFallback(detailUrl) ?: throw error
            }
            val doc = Jsoup.parse(html, baseUrl)
            val media = doc.select(config.mediaSelector)
            if (media.isEmpty()) return post
            val items = media.mapNotNull { element -> parseMedia(element, post) }
            if (items.isEmpty()) return post
            val first = items.first()
            post.copy(
                images = items,
                fileUrl = first.url,
                width = first.width.takeIf { it > 0 } ?: post.width,
                height = first.height.takeIf { it > 0 } ?: post.height,
                ext = first.ext,
                kindHint = first.kind,
                itemCount = items.size,
            )
        }.getOrDefault(post)
    }

    override suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent {
        if (post.images.isNotEmpty()) {
            onPartial(post.images)
            return AlbumContent(
                postKey = post.key,
                postId = post.id,
                title = post.displayTitle,
                items = post.images,
            )
        }
        val detailed = detail(post)
        val items = detailed.images.ifEmpty {
            singleItemAlbum(detailed).items
        }
        onPartial(items)
        return AlbumContent(
            postKey = post.key,
            postId = post.id,
            title = detailed.displayTitle,
            items = items,
        )
    }

    private fun parseList(card: Element): Post? {
        val link = card.selectFirst(config.linkSelector) ?: return null
        val image = card.selectFirst("img") ?: return null
        val href = link.attr("href")
        val postId = sharedRegex("(\\d+)/?$").find(href)?.groupValues?.get(1) ?: return null
        val direct = image.attr("data-src").ifBlank { image.attr("src") }
        if (direct.isBlank() && !config.keepEmptyCards) return null
        // A few cards (usually a deleted/video-only post) have an empty lazy
        // image. Keep the card so the page count stays equal to `size`; the
        // detail page can still resolve its media.
        val preview = direct.takeIf { it.isNotBlank() }?.let { thumbUrl(it) }.orEmpty()
        val badge = card.selectFirst(config.badgeSelector)?.text()?.lowercase().orEmpty()
        val isVideo = badge.contains("mp4") || badge.contains("video")
        return Post(
            site = id,
            id = postId,
            previewUrl = TextUtils.resolve(baseUrl, preview),
            width = TextUtils.toInt(image.attr("width")),
            height = TextUtils.toInt(image.attr("height")),
            ext = if (isVideo) "mp4" else "jpg",
            rating = config.rating,
            pageUrl = "$baseUrl/post/$postId/",
            kindHint = if (isVideo) MediaKind.VIDEO else MediaKind.IMAGE,
        )
    }

    private fun parseMedia(element: Element, post: Post): MediaItem? {
        val video = element.selectFirst("video")
        if (video != null) {
            val source = video.selectFirst("source[src]")
            val fileUrl = (source?.attr("src") ?: video.attr("src")).trim()
            if (fileUrl.isBlank()) return null
            val absolute = TextUtils.resolve(baseUrl, fileUrl)
            val poster = TextUtils.resolve(
                baseUrl,
                video.attr("poster").ifBlank { post.previewUrl },
            )
            return MediaItem(
                id = TextUtils.sha1(absolute),
                url = absolute,
                previewUrl = poster,
                sampleUrl = poster,
                width = TextUtils.toInt(video.attr("width"), post.width),
                height = TextUtils.toInt(video.attr("height"), post.height),
                ext = "mp4",
                kind = MediaKind.VIDEO,
                pageUrl = post.pageUrl,
            )
        }
        val image = element.selectFirst("img") ?: return null
        val fileUrl = image.attr("data-src").ifBlank { image.attr("src") }
        if (fileUrl.isBlank()) return null
        val absolute = TextUtils.resolve(baseUrl, fileUrl)
        val ext = TextUtils.extFromUrl(absolute, post.ext.ifBlank { "jpg" })
        return MediaItem(
            id = TextUtils.sha1(absolute),
            url = absolute,
            previewUrl = TextUtils.resolve(baseUrl, thumbUrl(absolute)),
            sampleUrl = absolute,
            width = TextUtils.toInt(image.attr("width"), post.width),
            height = TextUtils.toInt(image.attr("height"), post.height),
            ext = ext,
            kind = if (TextUtils.isVideoExt(ext)) MediaKind.VIDEO else MediaKind.IMAGE,
            pageUrl = post.pageUrl,
        )
    }

    private fun thumbUrl(url: String): String {
        var value = url
        if (config.proxiedThumb) {
            if (value.startsWith("https://img.16knote.com/")) {
                value = "https://i3.wp.com/" + value.removePrefix("https://")
            }
            if (value.isNotEmpty()) value += if (value.contains('?')) "&w=400" else "?w=400"
        }
        return value
    }

    private suspend fun webFallback(url: String): String? {
        if (id != "16kclub" || webFetcher == null) return null
        Logx.w("16K", "native request challenged; rendering $url in WebView")
        return webFetcher.fetch(id, url)
    }

    companion object {
        private val CONFIGS = mapOf(
            "16knote" to SiteConfig(
                id = "16knote",
                displayName = "16K Note",
                host = "16knote.com",
                pageSize = 90,
                cardSelector = ".waterfall-item",
                linkSelector = "a.waterfall-card",
                mediaSelector = ".post-media-list > figure.post-media",
                badgeSelector = ".waterfall-tag",
                rating = "s",
                proxiedThumb = true,
                keepEmptyCards = false,
            ),
            "16kclub" to SiteConfig(
                id = "16kclub",
                displayName = "16K Club",
                host = "16k.club",
                pageSize = 30,
                cardSelector = ".grid-item",
                linkSelector = "a[href^=\"/post/\"]",
                mediaSelector = "div.text-center[style*=\"margin-bottom:0.5rem\"]",
                badgeSelector = ".badge.text-bg-dark",
                rating = "e",
                proxiedThumb = false,
                keepEmptyCards = true,
            ),
        )
    }
}
