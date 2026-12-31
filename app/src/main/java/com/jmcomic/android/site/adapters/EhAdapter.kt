package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.NetworkException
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * E-Hentai / ExHentai browser module.
 *
 * Listing/detail are parsed from the public HTML pages; page images are
 * resolved through E-Hentai's documented showpage API after reading the
 * per-page showkey. Cookies (including ExHentai login cookies) are shared by
 * HttpEngine's CookieStore.
 */
class EhAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {

    override val id: String = "eh"
    override val name: String = "EH"
    override val baseUrl: String
        get() = if (settings.ehSite == "ex") "https://exhentai.org" else "https://e-hentai.org"

    override val capabilities = SiteCapabilities(
        search = true,
        popularOptions = listOf(
            com.jmcomic.android.data.model.PopularOption("latest", "最新", listOf("week")),
        ),
        sortOptions = emptyList(),
        ratingFilters = emptyList(),
        detail = true,
    )

    override val referer: String get() = "$baseUrl/"

    override fun extraHeaders(): Map<String, String> = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
    )

    override fun safeMode(): Boolean = false

    fun hasSession(): Boolean {
        val header = http.cookies.cookieHeader("https://forums.e-hentai.org/")
        return header.contains("ipb_member_id=") && header.contains("ipb_pass_hash=")
    }

    fun accountId(): String =
        IPB_MEMBER.find(
            http.cookies.cookieHeader("https://forums.e-hentai.org/"),
        )?.groupValues?.get(1).orEmpty()

    fun logout() {
        http.cookies.clearSite(id)
        settings.ehAccountName = ""
    }

    /** EhViewer's ProfileParser reads #profilename from the forums front page. */
    suspend fun accountName(): String {
        if (!hasSession()) return ""
        return runCatching {
            val html = http.getText(
                siteId = id,
                url = "https://forums.e-hentai.org/",
                headers = mapOf("Accept" to "text/html,application/xhtml+xml,*/*;q=0.8"),
                referer = "https://e-hentai.org/",
                timeoutSec = 20,
                retries = 0,
                limiterIntervalSec = 0.8,
            )
            val doc = Jsoup.parse(html)
            val node = doc.getElementById("profilename")
            val name = node?.selectFirst("a")?.text()?.trim()
                ?: node?.text()?.trim().orEmpty()
            if (name.ifBlank { "" }.length in 1..64) name else ""
        }.getOrDefault("")
    }

    private val cursorLock = Any()
    private val nextCursors = mutableMapOf<String, String>()

    private data class AlbumCacheEntry(val at: Long, val items: List<MediaItem>)
    private val albumCache = ConcurrentHashMap<String, AlbumCacheEntry>()

    /** EH flags some galleries "Offensive For Everyone" and serves a warning
     *  interstitial instead of the gallery HTML until the nw=1 cookie is set. */
    private fun ensureWarningBypass(host: String) {
        val domain = host.removePrefix("https://").removePrefix("http://").substringBefore('/')
        if (!NW_COOKIE.containsMatchIn(http.cookies.cookieHeader("$host/"))) {
            http.cookies.put(id, "nw", "1", domain = domain, path = "/")
        }
    }

    private fun isWarningPage(html: String): Boolean =
        html.contains("Content Warning", ignoreCase = true) &&
            html.contains("nw=session", ignoreCase = true)

    private fun cursorKey(searchTerm: String, included: Int, site: String): String =
        "$site|$included|${settings.ehUseAdvanced}|${settings.ehAdvancedTitle}|" +
            "${settings.ehAdvancedTags}|${settings.ehUploader}|${settings.ehMinPages}|" +
            "${settings.ehMinRating}|$searchTerm"

    private fun cursorFrom(doc: Document): String {
        val href = doc.selectFirst("a#dnext")?.attr("href").orEmpty()
        return NEXT_PARAM.find(href)?.groupValues?.get(1).orEmpty()
    }

    override suspend fun search(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val keyword = query.tags.trim()
        val searchTerm = listOf(
            keyword,
            settings.ehSearchTags.trim(),
            if (settings.ehUseAdvanced) settings.ehAdvancedTitle.trim() else "",
            if (settings.ehUseAdvanced) settings.ehAdvancedTags.trim() else "",
        )
            .filter { it.isNotBlank() }.joinToString(" ")
        val included = settings.ehIncludedCategories.split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .fold(0) { acc, value -> acc or value }
        val excluded = 0x3ff and included.inv()
        val key = cursorKey(searchTerm, included, baseUrl)
        val cursor = if (page <= 1) {
            synchronized(cursorLock) { nextCursors.remove(key) }
            ""
        } else {
            synchronized(cursorLock) { nextCursors[key] }.orEmpty()
        }
        val url = buildString {
            append(baseUrl).append("/")
            append("?")
            if (cursor.isNotBlank()) {
                append("next=").append(cursor).append("&")
            } else if (page > 1) {
                append("page=").append(page - 1).append("&")
            }
            if (searchTerm.isNotBlank()) {
                append("f_search=")
                append(URLEncoder.encode(searchTerm, "UTF-8"))
                append("&")
            }
            if (excluded != 0) {
                append("f_cats=").append(excluded).append("&")
            }
            if (settings.ehUseAdvanced) {
                append("advsearch=1&")
                if (settings.ehAdvancedTitle.isNotBlank()) {
                    append("f_sname=on&f_stags=on&")
                }
                if (settings.ehUploader.isNotBlank()) append("f_sh=on&")
                append("f_sr=on&f_srdd=").append(settings.ehMinRating.coerceAtLeast(1))
                append("&f_sp=on&f_spf=").append(settings.ehMinPages).append("&")
            }
            if (endsWith("&")) setLength(length - 1)
        }
        return loadList(url, page, key)
    }

    override suspend fun popular(query: SearchQuery): GalleryPage {
        val page = query.page.coerceAtLeast(1)
        val key = cursorKey("__popular__", 0, baseUrl)
        val cursor = if (page <= 1) {
            synchronized(cursorLock) { nextCursors.remove(key) }
            ""
        } else {
            synchronized(cursorLock) { nextCursors[key] }.orEmpty()
        }
        val url = buildString {
            append(baseUrl).append("/?")
            if (cursor.isNotBlank()) append("next=").append(cursor)
            else if (page > 1) append("page=").append(page - 1)
        }
        return loadList(url, page, key)
    }

    private fun languageCode(tags: List<String>, title: String): String {
        tags.firstOrNull { it.startsWith("language:", ignoreCase = true) }?.let { tag ->
            LANGUAGE_CODES[tag.substringAfter(':').trim().lowercase()]?.let { return it }
        }
        val lower = title.lowercase()
        return when {
            lower.contains("[chinese]") || lower.contains("[中文]") || lower.contains("(chinese)") -> "ZH"
            lower.contains("[english]") || lower.contains("(english)") -> "EN"
            lower.contains("[japanese]") || lower.contains("[日本語]") || lower.contains("(japanese)") -> "JA"
            lower.contains("[korean]") || lower.contains("[한국어]") -> "KO"
            else -> ""
        }
    }

    private suspend fun loadList(url: String, page: Int, key: String): GalleryPage {
        val galleryHost = baseUrl
        val html = http.getText(
            siteId = id,
            url = url,
            headers = extraHeaders(),
            referer = referer,
            timeoutSec = 25,
            retries = 1,
            limiterIntervalSec = 0.6,
        )
        val doc = Jsoup.parse(html, url)
        val posts = mutableListOf<Post>()
        doc.select("table.itg tr").forEach { row ->
            val link = row.selectFirst("td.gl3c a[href*='/g/']") ?: return@forEach
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            val match = GALLERY_LINK.find(href) ?: return@forEach
            val gid = match.groupValues[1]
            val token = match.groupValues[2]
            val title = row.selectFirst(".glink")?.text()
                ?: row.selectFirst(".glname a")?.text()
                ?: "EH $gid"
            val img = row.selectFirst("img[data-src]") ?: row.selectFirst("img[src]")
            val cover = img?.attr("data-src")?.takeIf { it.startsWith("http") }
                ?: img?.attr("src").orEmpty()
            val tags = row.select(".gt").mapNotNull { tag ->
                tag.attr("title").ifBlank { tag.text() }.takeIf { it.isNotBlank() }
            }
            val category = row.selectFirst(".cn")?.text().orEmpty()
            val uploader = row.selectFirst("td.gl4c a")?.text().orEmpty()
            val posted = (row.selectFirst("[id^=posted_]")?.text()
                ?: row.selectFirst("td.gl2c")?.text().orEmpty())
                .replace(WHITESPACE, " ").trim()
            val language = languageCode(tags, title)
            val pageText = row.select("td.gl4c div").lastOrNull()?.text().orEmpty()
            val pages = PAGES_TEXT.find(pageText)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            posts.add(
                Post(
                    site = id,
                    id = "$gid/$token",
                    title = title,
                    previewUrl = cover,
                    sampleUrl = cover,
                    fileUrl = "",
                    tags = tags,
                    author = uploader,
                    pageUrl = "$galleryHost/g/$gid/$token/",
                    rating = "e",
                    itemCount = pages,
                    extra = mapOf(
                        "category" to category,
                        "gid" to gid,
                        "token" to token,
                        "posted" to posted,
                        "language" to language,
                    ),
                ),
            )
        }
        val nextCursor = cursorFrom(doc)
        synchronized(cursorLock) {
            if (nextCursor.isNotBlank()) {
                if (nextCursors.size >= MAX_CURSORS && !nextCursors.containsKey(key)) nextCursors.clear()
                nextCursors[key] = nextCursor
            } else {
                nextCursors.remove(key)
            }
        }
        return GalleryPage(
            posts = posts,
            page = page,
            hasMore = posts.isNotEmpty() && nextCursor.isNotBlank(),
            total = 0,
        )
    }

    override suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent {
        val match = GALLERY_URL.find(post.pageUrl.ifBlank { post.id })
            ?: throw NetworkException("无效的 EH 画廊地址")
        val gid = match.groupValues[1]
        val token = match.groupValues[2]
        val host = when {
            post.pageUrl.contains("exhentai.org") -> "https://exhentai.org"
            post.pageUrl.contains("e-hentai.org") -> "https://e-hentai.org"
            else -> baseUrl
        }
        val cacheKey = "$host|$gid|$token"
        val cached = albumCache[cacheKey]
        if (cached != null && System.currentTimeMillis() - cached.at <= ALBUM_CACHE_TTL_MS && cached.items.isNotEmpty()) {
            onPartial(cached.items)
            return AlbumContent(post.key, post.id, post.displayTitle, cached.items)
        }
        albumCache.remove(cacheKey)

        ensureWarningBypass(host)
        val galleryUrl = "$host/g/$gid/$token/"
        var first = http.getText(
            siteId = id,
            url = galleryUrl,
            headers = extraHeaders(),
            referer = referer,
            timeoutSec = 25,
            retries = 1,
            limiterIntervalSec = 0.45,
        )
        if (isWarningPage(first)) {
            // The nw=always redirect issues a persistent nw=1 cookie; retry once.
            first = http.getText(
                siteId = id,
                url = galleryUrl,
                params = mapOf("nw" to "always"),
                headers = extraHeaders(),
                referer = referer,
                timeoutSec = 25,
                retries = 0,
                limiterIntervalSec = 0.45,
            )
        }
        val warning = isWarningPage(first)
        val pageCount = parsePageCount(first) ?: post.itemCount
        if (pageCount <= 0) {
            throw NetworkException(if (warning) "EH 画廊触发内容警告，请重试" else "EH 画廊没有页面")
        }
        val tokens = mutableMapOf<Int, String>()
        collectPageTokens(Jsoup.parse(first, galleryUrl), gid, tokens)
        var pageDir = 1
        val maxGalleryPages = (pageCount + ITEMS_PER_GALLERY_PAGE - 1) / ITEMS_PER_GALLERY_PAGE
        while (tokens.size < pageCount && pageDir <= maxGalleryPages) {
            val pageUrl = "$galleryUrl?p=$pageDir"
            val html = runCatching {
                http.getText(
                    siteId = id,
                    url = pageUrl,
                    headers = extraHeaders(),
                    referer = galleryUrl,
                    timeoutSec = 25,
                    retries = 0,
                    limiterIntervalSec = 0.45,
                )
            }.getOrNull() ?: break
            val before = tokens.size
            collectPageTokens(Jsoup.parse(html, pageUrl), gid, tokens)
            if (tokens.size == before) break
            pageDir++
        }
        val firstToken = tokens[1]
            ?: throw NetworkException(if (warning) "EH 画廊触发内容警告，请重试" else "EH 第一页令牌缺失")
        val firstPageUrl = "$host/s/$firstToken/$gid-1"
        val firstPageHtml = http.getText(
            siteId = id,
            url = firstPageUrl,
            headers = extraHeaders(),
            referer = galleryUrl,
            timeoutSec = 25,
            retries = 1,
            limiterIntervalSec = 0.45,
        )
        val showKey = SHOWKEY.find(firstPageHtml)?.groupValues?.get(1)
            ?: throw NetworkException("EH showkey 获取失败")
        // The first /s/ page already carries the resolved image URL; reuse it
        // instead of spending an extra showpage API call on page 1.
        val firstImage = Jsoup.parse(firstPageHtml, firstPageUrl)
            .selectFirst("img#img")?.attr("src").orEmpty()

        val imageUrls = arrayOfNulls<String>(pageCount + 1)
        imageUrls[1] = firstImage.ifBlank { null }
        val items = mutableListOf<MediaItem>()
        val emitLock = Mutex()
        suspend fun record(index: Int, url: String?) {
            if (url.isNullOrBlank()) return
            emitLock.withLock {
                imageUrls[index] = url
                var changed = false
                while (items.size < pageCount) {
                    val next = imageUrls[items.size + 1] ?: break
                    val pageNo = items.size + 1
                    val pToken = tokens[pageNo].orEmpty()
                    items.add(
                        MediaItem(
                            id = "$gid-$pageNo",
                            url = next,
                            previewUrl = next,
                            sampleUrl = next,
                            ext = TextUtils.extFromUrl(next),
                            pageUrl = "$host/s/$pToken/$gid-$pageNo",
                        ),
                    )
                    changed = true
                }
                if (changed && (items.size == 1 || items.size % 4 == 0 || items.size == pageCount)) {
                    onPartial(items.toList())
                }
            }
        }
        record(1, firstImage)

        // Resolve the remaining pages with bounded concurrency. EH's showpage
        // API is the dominant latency of the detail page (one call per page),
        // so serial requests made a 28-page gallery take ~25s.
        val apiUrl = "$host/api.php"
        val pages = Channel<Int>(Channel.UNLIMITED)
        (2..pageCount).forEach { pages.trySend(it) }
        pages.close()
        coroutineScope {
            // Start a fixed number of workers instead of one coroutine per page:
            // a 1000-page gallery would otherwise allocate ~1000 suspended jobs.
            repeat(BoundedWorkers.workerCount(pageCount)) {
                launch(Dispatchers.IO) {
                    for (index in pages) {
                        val pToken = tokens[index] ?: continue
                        val url = runCatching {
                            resolvePageImage(gid, index, pToken, showKey, firstPageUrl, apiUrl)
                        }.getOrNull()
                        record(index, url)
                    }
                }
            }
        }
        if (items.isEmpty()) throw NetworkException("EH 页面图片解析失败")
        if (albumCache.size >= MAX_ALBUM_CACHE) albumCache.clear()
        albumCache[cacheKey] = AlbumCacheEntry(System.currentTimeMillis(), items.toList())
        return AlbumContent(
            postKey = post.key,
            postId = post.id,
            title = post.displayTitle,
            items = items,
        )
    }

    private fun parsePageCount(html: String): Int? {
        PAGE_COUNT_LENGTH.find(html)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        PAGE_COUNT_SHOWING.find(html)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }

    private fun collectPageTokens(
        doc: Document,
        gid: String,
        into: MutableMap<Int, String> = mutableMapOf(),
    ): MutableMap<Int, String> {
        // Single static pattern: group 1 = token, group 2 = gid, group 3 = page.
        // The old code compiled a gid-specific regex on every call.
        val linkPattern = PAGE_LINK
        // Gallery markup uses #gdt a[href*='/s/']; fall back to a raw scan for
        // relative or mirror-hosted links.
        val anchors = doc.select("a[href*='/s/']")
        if (anchors.isNotEmpty()) {
            anchors.forEach { anchor ->
                val m = linkPattern.find(anchor.attr("href")) ?: return@forEach
                if (m.groupValues[2] != gid) return@forEach
                val index = m.groupValues[3].toIntOrNull() ?: return@forEach
                into.putIfAbsent(index, m.groupValues[1])
            }
        } else {
            linkPattern.findAll(doc.html()).forEach { m ->
                if (m.groupValues[2] != gid) return@forEach
                val index = m.groupValues[3].toIntOrNull() ?: return@forEach
                into.putIfAbsent(index, m.groupValues[1])
            }
        }
        return into
    }

    private suspend fun resolvePageImage(
        gid: String,
        index: Int,
        pToken: String,
        showKey: String,
        refererUrl: String,
        apiUrl: String,
    ): String {
        val body = JSONObject()
            .put("method", "showpage")
            .put("gid", gid.toLong())
            .put("page", index)
            .put("imgkey", pToken)
            .put("showkey", showKey)
            .toString()
        val response = http.postJson(
            siteId = id,
            url = apiUrl,
            json = body,
            headers = mapOf("Accept" to "application/json"),
            referer = refererUrl,
            timeoutSec = 25,
            retries = 1,
            limiterKey = "eh_api",
            limiterIntervalSec = 0.12,
        )
        val obj = JSONObject(response)
        val i3 = obj.optString("i3")
        val src = Jsoup.parse(i3).selectFirst("img#img")?.attr("src").orEmpty()
        if (src.isBlank()) throw NetworkException("EH 第 $index 页图片地址为空")
        return src
    }

    private companion object {
        const val ITEMS_PER_GALLERY_PAGE = 20
        const val ALBUM_CACHE_TTL_MS = 10 * 60 * 1000L
        const val MAX_ALBUM_CACHE = 32
        const val MAX_CURSORS = 64

        val IPB_MEMBER = Regex("ipb_member_id=([^;\\s]+)")
        val NW_COOKIE = Regex("(?:^|;\\s*)nw=1(?:;|$)")
        val NEXT_PARAM = Regex("[?&]next=([^&]+)")
        val GALLERY_LINK = Regex("/g/(\\d+)/([0-9a-fA-F]+)/?")
        val GALLERY_URL = Regex("/g/(\\d+)/([0-9a-fA-F]+)")
        val PAGE_LINK = Regex("/s/([0-9a-fA-F]+)/(\\d+)-(\\d+)")
        val WHITESPACE = Regex("\\s+")
        val PAGES_TEXT = Regex("(\\d+)\\s*pages")
        val SHOWKEY = Regex("var showkey=\"([0-9a-z]+)\";")
        val PAGE_COUNT_LENGTH = Regex("Length:</td><td[^>]*>(\\d+)\\s*pages")
        val PAGE_COUNT_SHOWING = Regex("Showing\\s+\\d+\\s*-\\s*\\d+\\s+of\\s+(\\d+)\\s+images")

        val LANGUAGE_CODES = mapOf(
            "english" to "EN", "chinese" to "ZH", "japanese" to "JA", "spanish" to "ES",
            "korean" to "KO", "russian" to "RU", "french" to "FR", "portuguese" to "PT",
            "thai" to "TH", "vietnamese" to "VI", "german" to "DE", "italian" to "IT",
            "polish" to "PL", "dutch" to "NL", "hungarian" to "HU",
        )
    }
}
