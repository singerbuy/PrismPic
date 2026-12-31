package com.jmcomic.android.site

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
import org.json.JSONArray
import org.json.JSONObject

private val WHITESPACE = Regex("\\s+")

/** Uniform site protocol (desktop `SiteAdapter`). All calls happen on IO threads. */
interface SiteAdapter {
    val id: String
    val name: String
    val baseUrl: String
    val capabilities: SiteCapabilities

    val referer: String get() = "$baseUrl/"

    /** True when the adapter renders challenged HTML in a WebView itself. */
    val handlesWebChallenge: Boolean get() = false

    /** Extra headers applied to metadata requests (cookies are handled by the jar). */
    fun extraHeaders(): Map<String, String> = emptyMap()

    /** Extra headers for image/video fetches (JM needs X-Requested-With). */
    fun mediaHeaders(): Map<String, String> = emptyMap()

    suspend fun search(query: SearchQuery): GalleryPage

    suspend fun popular(query: SearchQuery): GalleryPage =
        throw com.jmcomic.android.core.UnsupportedCapabilityException("$name 暂不支持榜单")

    suspend fun detail(post: Post): Post = post

    /**
     * Resolve every media item in a post. Implementations may invoke [onPartial]
     * with growing snapshots so the layer-2 grid fills in progressively.
     */
    suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent = albumContent(post)

    suspend fun suggestTags(prefix: String, limit: Int = 10): List<String> = emptyList()

    suspend fun resolveVideo(item: MediaItem): String = item.url

    fun normalizeTags(text: String): String =
        text.trim().replace(WHITESPACE, " ")

    fun safeMode(): Boolean

    fun singleItemAlbum(post: Post): AlbumContent {
        val ext = post.ext.ifBlank { TextUtils.extFromUrl(post.fileUrl) }
        val kind = if (TextUtils.isVideoExt(ext) || post.kindHint == MediaKind.VIDEO) {
            MediaKind.VIDEO
        } else {
            MediaKind.IMAGE
        }
        val item = MediaItem(
            id = "0",
            url = post.fileUrl.ifBlank { post.sampleUrl.ifBlank { post.previewUrl } },
            previewUrl = post.previewUrl,
            sampleUrl = post.sampleUrl,
            width = post.width,
            height = post.height,
            ext = ext,
            kind = kind,
            pageUrl = post.pageUrl,
        )
        return AlbumContent(
            postKey = post.key,
            postId = post.id,
            title = post.displayTitle,
            items = if (item.url.isBlank()) emptyList() else listOf(item),
        )
    }

    fun albumContent(post: Post): AlbumContent = singleItemAlbum(post)
}

abstract class BaseSiteAdapter(
    protected val http: HttpEngine,
    protected val settings: Settings,
) : SiteAdapter {

    override fun safeMode(): Boolean = settings.safeMode

    protected fun absolute(value: String): String = TextUtils.resolve(baseUrl, value)

    protected fun effectiveRating(query: SearchQuery): String {
        if (query.rating == "all") return ""
        return if (settings.safeMode) "safe" else ""
    }

    protected fun jsonObject(value: Any?): JSONObject? = value as? JSONObject

    protected fun jsonArray(value: Any?): JSONArray? = value as? JSONArray

    /** Build a MediaItem from loose JSON fields used by rule-driven sites. */
    protected fun mediaFromJson(value: JSONObject, base: String = baseUrl): MediaItem? {
        fun pick(vararg keys: String): String {
            keys.forEach { key ->
                val raw = value.opt(key)
                if (raw != null && raw != JSONObject.NULL && raw !is JSONObject && raw !is JSONArray) {
                    val text = raw.toString().trim()
                    if (text.isNotEmpty()) return text
                }
            }
            return ""
        }

        val fileUrl = TextUtils.resolve(base, pick("file_url", "file", "url", "src", "video_url", "content"))
        val preview = TextUtils.resolve(base, pick("preview_url", "preview", "thumbnail", "thumb", "poster", "image"))
        val sample = TextUtils.resolve(base, pick("sample_url", "sample", "large", "medium"))
        val embed = TextUtils.resolve(base, pick("embed_url", "embed", "iframe", "video_embed_url"))
        val url = fileUrl.ifBlank { sample.ifBlank { preview.ifBlank { embed } } }
        if (url.isBlank()) return null
        var ext = pick("file_ext", "ext").removePrefix(".").lowercase()
        var mediaType = pick("media_type", "type", "kind").lowercase()
        if (mediaType.contains('/')) {
            val parts = mediaType.split('/', limit = 2)
            mediaType = parts[0]
            if (ext.isEmpty()) ext = parts.getOrElse(1) { "" }.removePrefix(".")
        }
        if (ext.isEmpty()) ext = TextUtils.extFromUrl(url)
        val kind = when {
            mediaType == "video" -> MediaKind.VIDEO
            mediaType == "image" -> MediaKind.IMAGE
            TextUtils.isVideoExt(ext) -> MediaKind.VIDEO
            else -> MediaKind.IMAGE
        }
        return MediaItem(
            id = pick("id").ifBlank { url },
            url = url,
            previewUrl = preview.ifBlank { sample.ifBlank { url } },
            sampleUrl = sample.ifBlank { url },
            width = TextUtils.toInt(value.opt("width"), TextUtils.toInt(value.opt("w"))),
            height = TextUtils.toInt(value.opt("height"), TextUtils.toInt(value.opt("h"))),
            ext = ext,
            kind = kind,
            embedUrl = embed,
        )
    }
}
