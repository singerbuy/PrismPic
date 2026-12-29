package com.jmcomic.android.site.rule

import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.ParseException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.AlbumContent
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.PopularOption
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.site.BaseSiteAdapter
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * Declarative adapter. Two modes:
 * - `json`: GET an endpoint, select items with a restricted JSONPath, map fields.
 * - `html`: GET a listing page, select cards with a CSS selector, map attrs.
 *
 * The rule file is data, never code: only http(s) URLs, no template functions.
 */
class RuleAdapter(
    http: HttpEngine,
    settings: Settings,
    private val rule: JSONObject,
    val sourcePath: String = "",
) : BaseSiteAdapter(http, settings) {

    override val id: String = rule.optString("id")
    override val name: String = rule.optString("name").ifBlank { id }
    override val baseUrl: String = rule.optString("base_url").trimEnd('/')

    override val capabilities: SiteCapabilities = buildCapabilities()
    override val referer: String = rule.optString("referer").ifBlank { "$baseUrl/" }

    val overrideBuiltin: Boolean = rule.optBoolean("override", false)

    private val searchSpec: JSONObject = rule.optJSONObject("search") ?: JSONObject()
    private val searchRequest: JSONObject = searchSpec.optJSONObject("request") ?: JSONObject()
    private val requestQuery: JSONObject = searchRequest.optJSONObject("query") ?: JSONObject()
    private val fields: JSONObject = searchSpec.optJSONObject("fields") ?: JSONObject()
    private val mode: String = searchSpec.optString("mode", "json").lowercase()
    private val listPath: String = searchSpec.optString("list_path", "\$")
    private val totalPath: String = searchSpec.optString("total_path", "")
    private val pageSize: Int = searchSpec.optInt("page_size", 0)
    private val listSelector: String = searchSpec.optString("list_selector", "")

    private val popularOptions: List<JSONObject> =
        (0 until (rule.optJSONArray("popular")?.length() ?: 0)).mapNotNull {
            rule.optJSONArray("popular")?.optJSONObject(it)
        }

    init {
        http.cookies.registerSiteHost(id, baseUrl)
        val interval = rule.optDouble("rate_limit", 0.0)
        if (interval > 0) Logx.d("Rule", "$id rate limit ${interval}s")
    }

    override fun extraHeaders(): Map<String, String> {
        val headers = rule.optJSONObject("headers") ?: return emptyMap()
        val result = mutableMapOf<String, String>()
        headers.keys().forEach { key -> result[key] = headers.optString(key) }
        return result
    }

    override suspend fun search(query: SearchQuery): GalleryPage {
        if (searchSpec.length() == 0) {
            throw com.jmcomic.android.core.UnsupportedCapabilityException("$name 规则缺少 search 配置")
        }
        return loadPage(
            request = searchRequest,
            query = query,
            page = query.page.coerceAtLeast(1),
            listPath = listPath,
            pageSize = pageSize,
            totalPath = totalPath,
            selector = listSelector,
        )
    }

    override suspend fun popular(query: SearchQuery): GalleryPage {
        if (popularOptions.isEmpty()) {
            throw com.jmcomic.android.core.UnsupportedCapabilityException("$name 规则没有声明榜单")
        }
        val key = query.sort.ifBlank { popularOptions.first().optString("key") }
        val option = popularOptions.firstOrNull { it.optString("key") == key } ?: popularOptions.first()
        val request = option.optJSONObject("request") ?: searchRequest
        return loadPage(
            request = request,
            query = query,
            page = query.page.coerceAtLeast(1),
            listPath = option.optString("list_path").ifBlank { listPath },
            pageSize = option.optInt("page_size", 0).takeIf { it > 0 } ?: pageSize,
            totalPath = option.optString("total_path").ifBlank { totalPath },
            selector = option.optString("list_selector").ifBlank { listSelector },
        )
    }

    override suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent {
        val items = post.images.ifEmpty { singleItemAlbum(post).items }
        onPartial(items)
        return AlbumContent(postKey = post.key, postId = post.id, title = post.displayTitle, items = items)
    }

    // -- requests --------------------------------------------------------
    private suspend fun loadPage(
        request: JSONObject,
        query: SearchQuery,
        page: Int,
        listPath: String,
        pageSize: Int,
        totalPath: String,
        selector: String,
    ): GalleryPage {
        val path = request.optString("path").ifBlank { request.optString("url", "/") }
        val url = TextUtils.buildUrl(baseUrl, path)
        require(url.startsWith("http://") || url.startsWith("https://")) {
            "规则请求地址必须使用 http(s)"
        }
        val method = request.optString("method", "GET").uppercase()
        if (method != "GET") {
            throw com.jmcomic.android.core.UnsupportedCapabilityException("声明式规则目前只支持 GET 请求")
        }
        val params = renderParams(requestQuery, query, page)
        val referer = this.referer
        val headers = extraHeaders()
        return if (mode == "html") {
            val html = http.getText(
                siteId = id,
                url = url,
                params = params,
                headers = headers,
                referer = referer,
                timeoutSec = 25,
                retries = 3,
                limiterIntervalSec = rateLimit(),
            )
            val doc = Jsoup.parse(html, baseUrl)
            val elements = if (selector.isBlank()) emptyList() else doc.select(selector)
            val posts = elements.mapNotNull { parseHtmlCard(it) }
            GalleryPage(
                posts = posts,
                page = page,
                hasMore = pageSize > 0 && elements.size >= pageSize,
                total = 0,
            )
        } else {
            val data = http.getJson(
                siteId = id,
                url = url,
                params = params,
                headers = headers,
                referer = referer,
                timeoutSec = 25,
                retries = 3,
                limiterIntervalSec = rateLimit(),
            )
            val items = JsonPath.array(data, listPath)
            val posts = items.mapNotNull { (it as? JSONObject)?.let { item -> parseJsonPost(item) } }
            val total = totalPath.takeIf { it.isNotBlank() }
                ?.let { TextUtils.toInt(JsonPath.first(data, it)) } ?: 0
            GalleryPage(
                posts = posts,
                page = page,
                hasMore = pageSize > 0 && items.size >= pageSize,
                total = total,
            )
        }
    }

    private fun rateLimit(): Double? =
        rule.optDouble("rate_limit", 0.0).takeIf { it > 0 }

    private fun renderParams(source: JSONObject, query: SearchQuery, page: Int): Map<String, String> {
        val values = mapOf(
            "@tags" to normalizeTags(query.tags),
            "@page" to page.toString(),
            "@offset" to (page - 1).coerceAtLeast(0).toString(),
            "@limit" to (pageSize.takeIf { it > 0 } ?: 100).toString(),
            "@period" to query.period,
            "@rating" to query.rating,
            "@sort" to query.sort,
        )
        val result = linkedMapOf<String, String>()
        source.keys().forEach { key ->
            var value = source.optString(key)
            values.forEach { (token, replacement) -> value = value.replace(token, replacement) }
            result[key] = value
        }
        return result
    }

    // -- JSON parsing ----------------------------------------------------
    private fun parseJsonPost(item: JSONObject): Post? {
        val postId = text(item, "id")
        if (postId.isBlank()) return null
        val fileUrl = absolute(text(item, "file"))
        val images = parseImages(item)
        val firstImage = images.firstOrNull()
        val resolvedFile = fileUrl.ifBlank { firstImage?.url.orEmpty() }
        var preview = absolute(text(item, "preview"))
        if (preview.isBlank()) {
            preview = absolute(text(item, "sample"))
        }
        if (preview.isBlank()) preview = firstImage?.previewUrl.orEmpty()
        var sample = absolute(text(item, "sample"))
        if (sample.isBlank()) sample = resolvedFile
        if (sample.isBlank()) sample = firstImage?.sampleUrl.orEmpty()
        val ext = text(item, "ext").ifBlank {
            firstImage?.ext ?: TextUtils.extFromUrl(resolvedFile)
        }.removePrefix(".")
        val tags = parseTags(item)
        val rating = when (text(item, "rating").lowercase()) {
            "general", "safe", "s" -> "s"
            "sensitive", "questionable", "q" -> "q"
            "explicit", "e" -> "e"
            else -> "s"
        }
        return Post(
            site = id,
            id = postId,
            title = text(item, "title"),
            previewUrl = preview.ifBlank { sample.ifBlank { resolvedFile } },
            sampleUrl = sample,
            fileUrl = resolvedFile,
            width = TextUtils.toInt(value(item, "width")),
            height = TextUtils.toInt(value(item, "height")),
            ext = ext.ifBlank { "jpg" },
            tags = tags,
            score = TextUtils.toInt(value(item, "score")),
            rating = rating,
            pageUrl = absolute(text(item, "page_url")).ifBlank { baseUrl },
            source = text(item, "source"),
            images = images,
            itemCount = images.size,
            kindHint = if (images.any { it.isVideo } || TextUtils.isVideoExt(ext)) {
                MediaKind.VIDEO
            } else {
                MediaKind.IMAGE
            },
        )
    }

    private fun parseImages(item: JSONObject): List<MediaItem> {
        var expression = ""
        for (name in listOf("images", "media", "media_items")) {
            expression = fields.optString(name)
            if (expression.isNotBlank()) break
        }
        if (expression.isBlank()) return emptyList()
        val values = JsonPath.array(item, expression)
        val result = mutableListOf<MediaItem>()
        val seen = mutableSetOf<String>()
        for (value in values) {
            val media = when (value) {
                is JSONObject -> {
                    val file = listOf("file_url", "file", "url", "src", "video_url", "content")
                        .map { value.optString(it) }
                        .firstOrNull { it.isNotBlank() }
                        .orEmpty()
                    val image = listOf("preview_url", "preview", "thumbnail", "thumb", "poster", "image")
                        .map { value.optString(it) }
                        .firstOrNull { it.isNotBlank() }
                        .orEmpty()
                    val sample = listOf("sample_url", "sample", "large", "medium")
                        .map { value.optString(it) }
                        .firstOrNull { it.isNotBlank() }
                        .orEmpty()
                    val embed = listOf("embed_url", "embed", "iframe", "video_embed_url")
                        .map { value.optString(it) }
                        .firstOrNull { it.isNotBlank() }
                        .orEmpty()
                    val url = absolute(file).ifBlank { absolute(sample) }
                        .ifBlank { absolute(image) }
                        .ifBlank { absolute(embed) }
                    if (url.isBlank() || !seen.add(url)) continue
                    var ext = value.optString("file_ext").ifBlank { value.optString("ext") }
                        .removePrefix(".").lowercase()
                    var mediaType = value.optString("media_type")
                        .ifBlank { value.optString("type") }
                        .ifBlank { value.optString("kind") }
                        .lowercase()
                    if (mediaType.contains('/')) {
                        val subtype = mediaType.substringAfter('/', "")
                        mediaType = mediaType.substringBefore('/')
                        if (ext.isBlank()) ext = subtype.removePrefix(".")
                    }
                    if (ext.isBlank()) ext = TextUtils.extFromUrl(url)
                    val kind = when {
                        mediaType == "video" -> MediaKind.VIDEO
                        mediaType == "image" -> MediaKind.IMAGE
                        TextUtils.isVideoExt(ext) -> MediaKind.VIDEO
                        else -> MediaKind.IMAGE
                    }
                    MediaItem(
                        id = value.optString("id").ifBlank { url },
                        url = url,
                        previewUrl = absolute(image).ifBlank { url },
                        sampleUrl = absolute(sample).ifBlank { url },
                        width = TextUtils.toInt(value.opt("width"), TextUtils.toInt(value.opt("w"))),
                        height = TextUtils.toInt(value.opt("height"), TextUtils.toInt(value.opt("h"))),
                        ext = ext,
                        kind = kind,
                        embedUrl = absolute(embed),
                    )
                }
                is String -> {
                    val url = absolute(value)
                    if (url.isBlank() || !seen.add(url)) continue
                    val ext = TextUtils.extFromUrl(url)
                    MediaItem(
                        id = url,
                        url = url,
                        previewUrl = url,
                        sampleUrl = url,
                        ext = ext,
                        kind = if (TextUtils.isVideoExt(ext)) MediaKind.VIDEO else MediaKind.IMAGE,
                    )
                }
                else -> continue
            }
            result.add(media)
        }
        return result
    }

    private fun parseTags(item: JSONObject): List<String> {
        val expression = fields.optString("tags")
        if (expression.isBlank()) return emptyList()
        val values = JsonPath.select(item, expression)
        if (values.size == 1) {
            val value = values[0]
            if (value is JSONArray) {
                return (0 until value.length()).mapNotNull {
                    value.optString(it).takeIf(String::isNotBlank)
                }
            }
            val text = value?.toString().orEmpty()
            if (text.contains(',') && !text.contains(' ')) {
                return text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            }
            return TextUtils.splitTags(text)
        }
        return values.mapNotNull { it?.toString()?.takeIf(String::isNotEmpty) }
    }

    private fun text(item: JSONObject, name: String): String {
        val expression = fields.optString(name)
        if (expression.isBlank()) return ""
        return JsonPath.first(item, expression)?.toString().orEmpty()
    }

    private fun value(item: JSONObject, name: String): Any? {
        val expression = fields.optString(name)
        if (expression.isBlank()) return null
        return JsonPath.first(item, expression)
    }

    // -- HTML parsing ----------------------------------------------------
    private fun parseHtmlCard(card: Element): Post? {
        val postId = htmlField(card, "id")
        if (postId.isBlank()) return null
        val file = absolute(htmlField(card, "file"))
        var preview = absolute(htmlField(card, "preview"))
        val sample = absolute(htmlField(card, "sample"))
        if (preview.isBlank()) preview = sample.ifBlank { file }
        val ext = htmlField(card, "ext").ifBlank { TextUtils.extFromUrl(file.ifBlank { preview }) }
            .removePrefix(".").lowercase()
        val tags = htmlField(card, "tags")
        val tagList = if (tags.isBlank()) emptyList() else TextUtils.splitTags(tags)
        val rating = when (htmlField(card, "rating").lowercase()) {
            "general", "safe", "s" -> "s"
            "sensitive", "questionable", "q" -> "q"
            "explicit", "e" -> "e"
            else -> "s"
        }
        return Post(
            site = id,
            id = postId,
            title = htmlField(card, "title"),
            previewUrl = preview,
            sampleUrl = sample.ifBlank { file },
            fileUrl = file,
            width = htmlNumber(card, "width"),
            height = htmlNumber(card, "height"),
            ext = ext.ifBlank { "jpg" },
            tags = tagList,
            score = htmlNumber(card, "score"),
            rating = rating,
            pageUrl = absolute(htmlField(card, "page_url")).ifBlank { baseUrl },
            kindHint = if (TextUtils.isVideoExt(ext)) MediaKind.VIDEO else MediaKind.IMAGE,
        )
    }

    private fun htmlField(card: Element, name: String): String {
        val spec = fields.optJSONObject(name) ?: return ""
        val selector = spec.optString("selector")
        val node = if (selector.isBlank()) card else card.selectFirst(selector) ?: return ""
        var value = if (spec.optString("attr").isNotBlank()) {
            node.attr(spec.optString("attr"))
        } else {
            node.text()
        }
        val regex = spec.optString("regex")
        if (regex.isNotBlank()) {
            value = Regex(regex).find(value)?.let { match ->
                match.groupValues.getOrNull(1) ?: ""
            } ?: ""
        }
        val replace = spec.optJSONArray("replace")
        if (replace != null && replace.length() >= 2) {
            value = value.replace(replace.optString(0), replace.optString(1))
        }
        return value.trim()
    }

    private fun htmlNumber(card: Element, name: String): Int {
        val spec = fields.optJSONObject(name) ?: return 0
        val raw = htmlField(card, name)
        val number = raw.toDoubleOrNull() ?: return 0
        val scale = spec.optDouble("scale", 1.0)
        return (number * scale).toInt()
    }

    private fun buildCapabilities(): SiteCapabilities {
        val options = mutableListOf<PopularOption>()
        val array = rule.optJSONArray("popular")
        if (array != null) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val key = item.optString("key")
                if (key.isBlank()) continue
                val periods = mutableListOf<String>()
                item.optJSONArray("periods")?.let { p ->
                    for (j in 0 until p.length()) periods.add(p.optString(j))
                }
                options.add(PopularOption(key, item.optString("label").ifBlank { key }, periods))
            }
        }
        return SiteCapabilities(
            popularOptions = options,
            detail = false,
            tagSuggest = false,
        )
    }
}
