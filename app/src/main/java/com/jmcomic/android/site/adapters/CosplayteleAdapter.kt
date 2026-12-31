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
import com.jmcomic.android.net.JmCrypto
import com.jmcomic.android.site.BaseSiteAdapter
import org.jsoup.Jsoup
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * cosplaytele.com WordPress REST adapter. The list endpoint already embeds the
 * full content, so images and videos are available before opening layer 2.
 * `cossora.stream` iframes are decrypted to a playable HLS URL on demand.
 */
class CosplayteleAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {

    override val id: String = "cosplaytele"
    override val name: String = "Cosplaytele"
    override val baseUrl: String = BASE

    override val capabilities = SiteCapabilities(detail = false)

    private val videoCache = ConcurrentHashMap<String, String>()

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val params = linkedMapOf(
            "page" to page.toString(),
            "per_page" to PAGE_SIZE.toString(),
            "_embed" to "1",
        )
        val tags = normalizeTags(query.tags)
        if (tags.isNotEmpty()) params["search"] = tags
        val data = http.getJson(
            siteId = id,
            url = "$API",
            params = params,
            referer = referer,
            timeoutSec = 28,
            limiterIntervalSec = 0.6,
        ) as? org.json.JSONArray ?: throw com.jmcomic.android.core.ParseException("Cosplaytele 返回了异常数据")
        val posts = mutableListOf<Post>()
        for (i in 0 until data.length()) {
            val post = parse(data.optJSONObject(i)) ?: continue
            posts.add(post)
        }
        return GalleryPage(
            posts = posts,
            page = page,
            hasMore = data.length() >= PAGE_SIZE,
        )
    }

    override suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent {
        val items = post.images.ifEmpty { singleItemAlbum(post).items }
        onPartial(items)
        return AlbumContent(
            postKey = post.key,
            postId = post.id,
            title = post.displayTitle,
            items = items,
        )
    }

    override suspend fun resolveVideo(item: MediaItem): String {
        if (item.embedUrl.isBlank()) return item.url
        videoCache[item.embedUrl]?.let { return it }
        val html = http.getText(
            siteId = id,
            url = item.embedUrl,
            referer = "$BASE/",
            timeoutSec = 30,
            retries = 2,
        )
        val encrypted = sharedRegex("const\\s+videoURL\\s*=\\s*['\"]([^'\"]+)['\"]").find(html)
        val keyMatch = sharedRegex("decryptLink\\s*\\(\\s*videoURL\\s*,\\s*['\"]([0-9a-fA-F]+)['\"]\\s*\\)")
            .find(html)
        if (encrypted == null || keyMatch == null) {
            sharedRegex("https?://[^'\"\\s]+\\.m3u8(?:\\?[^'\"\\s]*)?").find(html)?.let {
                videoCache[item.embedUrl] = it.value
                return it.value
            }
            throw com.jmcomic.android.core.UnsupportedCapabilityException("无法解析 Cosplaytele 视频地址")
        }
        val streamUrl = JmCrypto.decryptAesCbcBase64(
            encrypted.groupValues[1],
            keyMatch.groupValues[1],
        )
        val playlist = http.getText(
            siteId = id,
            url = streamUrl,
            referer = item.embedUrl,
            timeoutSec = 30,
            retries = 2,
        )
        val variant = playlist.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
        val resolved = if (variant != null) TextUtils.resolve(streamUrl, variant) else streamUrl
        videoCache[item.embedUrl] = resolved
        return resolved
    }

    private fun parse(item: JSONObject?): Post? {
        if (item == null) return null
        val postId = item.optString("id")
        val link = item.optString("link")
        if (postId.isBlank() || link.isBlank()) return null
        val content = item.optJSONObject("content")?.optString("rendered").orEmpty()
        val doc = Jsoup.parse(content, BASE)
        val items = mutableListOf<MediaItem>()

        doc.select("img").forEach { image ->
            val value = image.attr("data-src").ifBlank { image.attr("src") }
            if (value.isBlank() || value.startsWith("data:", ignoreCase = true)) return@forEach
            val url = TextUtils.resolve(BASE, value)
            if (items.none { it.url == url }) {
                items.add(
                    MediaItem(
                        id = TextUtils.sha1(url),
                        url = url,
                        previewUrl = url,
                        sampleUrl = url,
                        ext = TextUtils.extFromUrl(url, "webp"),
                        kind = MediaKind.IMAGE,
                        pageUrl = link,
                    )
                )
            }
        }

        doc.select("video").forEach { video ->
            val source = video.selectFirst("source[src]")
            val fileUrl = (source?.attr("src") ?: video.attr("src")).trim()
            if (fileUrl.isBlank()) return@forEach
            val url = TextUtils.resolve(BASE, fileUrl)
            val poster = TextUtils.resolve(BASE, video.attr("poster"))
            items.add(
                MediaItem(
                    id = TextUtils.sha1(url),
                    url = url,
                    previewUrl = poster,
                    sampleUrl = poster,
                    ext = TextUtils.extFromUrl(url, "mp4"),
                    kind = MediaKind.VIDEO,
                    pageUrl = link,
                )
            )
        }

        val fallbackPoster = items.firstOrNull()?.previewUrl.orEmpty()
        doc.select("iframe").forEach { iframe ->
            val src = iframe.attr("src").ifBlank { iframe.attr("data-src") }.trim()
            if (src.isBlank()) return@forEach
            val embed = TextUtils.resolve(BASE, src)
            if (!embed.contains("cossora.stream") && !embed.contains("/embed/")) return@forEach
            items.add(
                MediaItem(
                    id = TextUtils.sha1(embed),
                    url = embed,
                    previewUrl = fallbackPoster,
                    sampleUrl = fallbackPoster,
                    ext = "mp4",
                    kind = MediaKind.VIDEO,
                    embedUrl = embed,
                    pageUrl = link,
                )
            )
        }

        val embedded = item.optJSONObject("_embedded")
        val featured = embedded?.optJSONArray("wp:featuredmedia")?.optJSONObject(0)
        if (items.isEmpty() && featured != null) {
            val url = TextUtils.resolve(BASE, featured.optString("source_url"))
            if (url.isNotEmpty()) {
                items.add(
                    MediaItem(
                        id = TextUtils.sha1(url),
                        url = url,
                        previewUrl = url,
                        sampleUrl = url,
                        ext = TextUtils.extFromUrl(url, "webp"),
                        kind = MediaKind.IMAGE,
                        pageUrl = link,
                    )
                )
            }
        }
        if (items.isEmpty()) return null

        val tags = mutableListOf<String>()
        val tagTypes = mutableMapOf<String, String>()
        var adult = false
        embedded?.optJSONArray("wp:term")?.let { groups ->
            for (g in 0 until groups.length()) {
                val group = groups.optJSONArray(g) ?: continue
                for (t in 0 until group.length()) {
                    val term = group.optJSONObject(t) ?: continue
                    val name = term.optString("name").trim()
                    if (name.isEmpty() || name in tags) continue
                    tags.add(name)
                    val taxonomy = term.optString("taxonomy")
                    tagTypes[name] = if (taxonomy == "category") "copyright" else "general"
                    if (taxonomy == "category" &&
                        (name.contains("nude", true) || name.contains("adult", true))
                    ) {
                        adult = true
                    }
                }
            }
        }
        val first = items.first()
        return Post(
            site = id,
            id = postId,
            previewUrl = first.previewUrl.ifBlank { first.url },
            sampleUrl = first.sampleUrl.ifBlank { first.url },
            fileUrl = first.url,
            width = 0,
            height = 0,
            ext = first.ext,
            tags = tags,
            tagTypes = tagTypes,
            rating = if (adult) "e" else "q",
            pageUrl = link,
            source = link,
            images = items,
            itemCount = items.size,
            kindHint = first.kind,
        )
    }

    companion object {
        private const val BASE = "https://cosplaytele.com"
        private const val API = "$BASE/wp-json/wp/v2/posts"
        private const val PAGE_SIZE = 40
    }
}
