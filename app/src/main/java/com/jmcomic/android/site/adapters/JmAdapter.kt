package com.jmcomic.android.site.adapters

import com.jmcomic.android.core.CancelledException
import com.jmcomic.android.core.ChallengeException
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.NetworkException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.AlbumContent
import com.jmcomic.android.data.model.Descramble
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.PopularOption
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.net.JmCrypto
import com.jmcomic.android.net.UserAgents
import com.jmcomic.android.site.BaseSiteAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * JMComic (18comic) mobile API adapter, ported from jmcomic 2.7.x.
 *
 * The API is AES encrypted, requests carry `token`/`tokenparam`, and images are
 * returned as vertically cut strips. The layer-2 contract (album -> media list)
 * is fulfilled by flattening every chapter and streaming partial snapshots.
 */
class JmAdapter(
    http: HttpEngine,
    settings: Settings,
) : BaseSiteAdapter(http, settings) {

    override val id: String = "jm"
    override val name: String = "JM"
    override val baseUrl: String
        get() = "https://${JmDomainManager.htmlHosts(settings).firstOrNull() ?: "18comic.vip"}"

    override val capabilities = SiteCapabilities(
        popularOptions = listOf(
            PopularOption("ranking", "排行", listOf("day", "week", "month", "all")),
        ),
        detail = true,
    )

    /**
     * JM signs every request with a timestamp (token/tokenparam) and derives the
     * response decryption key from the same timestamp, so it must be computed
     * per request instead of once at construction (a long-lived process would
     * otherwise keep sending an expired timestamp).
     */
    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    @Volatile
    private var apiIndex: Int = 0
    @Volatile
    private var preferredApiHost: String? = null
    private val hostFailures = ConcurrentHashMap<String, Int>()

    @Volatile
    private var cookiesSeeded: Boolean = false

    private val imgHost: String
        get() = JmDomainManager.imageHosts(settings).random()
    private val scrambleCache = ConcurrentHashMap<String, Int>()
    @Volatile private var catalogCache: JmFilterCatalog? = null
    @Volatile private var catalogAt: Long = 0L

    override val referer: String
        get() = "https://${JmDomainManager.apiHosts(settings).let { it[apiIndex % it.size] }}/"

    override fun extraHeaders(): Map<String, String> = apiHeaders()

    override fun mediaHeaders(): Map<String, String> = mapOf(
        "User-Agent" to UserAgents.JM_APP,
        "Accept" to "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
        "X-Requested-With" to "com.JMComic3.app",
        "Accept-Language" to UserAgents.LANGUAGE,
    )

    // -- protocol --------------------------------------------------------
    private fun apiHeaders(ts: Long = nowSeconds()): Map<String, String> = mapOf(
        "User-Agent" to UserAgents.JM_APP,
        "Accept" to "*/*",
        "token" to JmCrypto.token(ts),
        "tokenparam" to JmCrypto.tokenParam(ts),
    )

    private fun apiUrl(path: String): String =
        "https://${JmDomainManager.apiHosts(settings).let { it[apiIndex % it.size] }}$path"

    private suspend fun ensureCookies() {
        if (cookiesSeeded) return
        if (http.cookies.countForSite(id) == 0) {
            // The mobile API expects a cookie session even for anonymous calls.
            runCatching {
                http.getText(
                    siteId = id,
                    url = apiUrl("/setting"),
                    headers = apiHeaders(),
                    referer = referer,
                    timeoutSec = 10,
                    retries = 0,
                    limiterIntervalSec = 0.25,
                )
            }.onFailure { Logx.w("JM", "cookie seed failed", it) }
        }
        cookiesSeeded = true
    }

    private suspend fun api(
        path: String,
        params: Map<String, String>,
        limiterIntervalSec: Double = 0.5,
        limiterKey: String = id,
    ): JSONObject = JSONObject(apiRaw(path, params, limiterIntervalSec, limiterKey))

    private suspend fun apiArray(path: String, params: Map<String, String>): JSONArray =
        JSONArray(apiRaw(path, params))

    private suspend fun apiRaw(
        path: String,
        params: Map<String, String>,
        limiterIntervalSec: Double = 0.25,
        limiterKey: String = id,
    ): String {
        ensureCookies()
        var last: Exception? = null
        var attempts = 0
        val hosts = JmDomainManager.apiHosts(settings)
        while (attempts < maxOf(6, hosts.size * 2)) {
            val host = preferredApiHost?.takeIf { it in hosts }
                ?: hosts.minByOrNull { hostFailures[it] ?: 0 }
                ?: hosts[0]
            val url = "https://$host$path"
            val ts = nowSeconds()
            try {
                val text = http.getText(
                    siteId = id,
                    url = url,
                    params = params,
                    headers = apiHeaders(ts),
                    referer = "https://$host/",
                    timeoutSec = 15,
                    retries = 0,
                    limiterKey = limiterKey,
                    limiterIntervalSec = limiterIntervalSec,
                )
                hostFailures.remove(host)
                preferredApiHost = host
                val envelope = JSONObject(text)
                val code = envelope.optInt("code", -1)
                if (code != 200) {
                    throw NetworkException("JM 接口返回 code=$code")
                }
                return JmCrypto.decryptResponse(envelope.optString("data"), ts)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                last = error
                if (preferredApiHost == host) preferredApiHost = null
                hostFailures[host] = (hostFailures[host] ?: 0) + 1
                apiIndex = (apiIndex + 1) % hosts.size
                attempts++
                Logx.w("JM", "api $path via $host failed: ${error.message}")
            }
        }
        throw NetworkException("JM 接口暂时不可用：${last?.message ?: "未知错误"}", last)
    }

    private suspend fun apiPostRaw(path: String, form: Map<String, String>): String {
        ensureCookies()
        var last: Exception? = null
        var attempts = 0
        val hosts = JmDomainManager.apiHosts(settings)
        while (attempts < maxOf(6, hosts.size * 2)) {
            val host = hosts.minByOrNull { hostFailures[it] ?: 0 } ?: hosts[0]
            val url = "https://$host$path"
            val ts = nowSeconds()
            try {
                val text = http.postForm(
                    siteId = id,
                    url = url,
                    form = form,
                    headers = apiHeaders(ts),
                    referer = "https://$host/",
                    timeoutSec = 25,
                    retries = 0,
                )
                hostFailures.remove(host)
                val envelope = JSONObject(text)
                val code = envelope.optInt("code", -1)
                if (code != 200) throw NetworkException("JM 接口返回 code=$code")
                return JmCrypto.decryptResponse(envelope.optString("data"), ts)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                last = error
                hostFailures[host] = (hostFailures[host] ?: 0) + 1
                apiIndex = (apiIndex + 1) % hosts.size
                attempts++
                Logx.w("JM", "post $path via $host failed: ${error.message}")
            }
        }
        throw NetworkException("JM 接口暂时不可用：${last?.message ?: "未知错误"}", last)
    }

    private suspend fun apiPost(path: String, form: Map<String, String>): JSONObject =
        JSONObject(apiPostRaw(path, form))

    /** Post that preserves non-200 envelopes so callers can read error messages. */
    private suspend fun apiPostEnvelope(
        path: String,
        form: Map<String, String>,
        ts: Long = nowSeconds(),
    ): JSONObject {
        ensureCookies()
        var last: Exception? = null
        val hosts = JmDomainManager.apiHosts(settings)
        for (attempt in 0 until maxOf(6, hosts.size * 2)) {
            val host = hosts.minByOrNull { hostFailures[it] ?: 0 } ?: hosts[0]
            try {
                val text = http.postForm(
                    siteId = id,
                    url = "https://$host$path",
                    form = form,
                    headers = apiHeaders(ts),
                    referer = "https://$host/",
                    timeoutSec = 25,
                    retries = 0,
                )
                hostFailures.remove(host)
                return JSONObject(text)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                last = error
                hostFailures[host] = (hostFailures[host] ?: 0) + 1
                apiIndex = (apiIndex + 1) % hosts.size
            }
        }
        throw NetworkException("JM 接口暂时不可用：${last?.message ?: "未知错误"}", last)
    }

    // -- layer 1 ---------------------------------------------------------
    override suspend fun search(query: SearchQuery): GalleryPage {
        val raw = normalizeTags(query.tags)
        TextUtils.parseJmId(raw)?.let { albumId ->
            return GalleryPage(posts = listOf(albumPost(albumId)), page = 1, hasMore = false)
        }
        val clientPage = query.page.coerceAtLeast(1)
        // JM's API returns 80 summaries per server page; expose it as two
        // 40-item client pages so the home grid renders half as many cards and
        // thumbnails on first paint without making extra network requests.
        val serverPage = (clientPage + 1) / 2
        val tags = query.jmTag.split(',').map { it.trim() }.filter { it.isNotBlank() }
        val categorySlug = query.jmCategorySlug.trim()
        val unfiltered = raw.isBlank() && tags.isEmpty() && categorySlug.isBlank()
        val data = when {
            raw.isNotBlank() -> api(
                "/search",
                mapOf(
                    "main_tag" to "0",
                    "search_query" to raw,
                    "page" to serverPage.toString(),
                    "o" to "mr",
                    "t" to "a",
                ),
            )

            tags.isNotEmpty() -> {
                val params = linkedMapOf(
                    "main_tag" to "0",
                    "search_query" to tags.joinToString(" "),
                    "page" to serverPage.toString(),
                    "o" to "mr",
                    "t" to "a",
                )
                // /search accepts `c=<slug>` for server-side category+tag filtering.
                // Without it, 80 mixed results leave only ~2-4 items of the chosen
                // category per page, so the combined filter appeared to have no results.
                if (categorySlug.isNotBlank()) params["c"] = categorySlug
                api("/search", params)
            }

            categorySlug.isNotBlank() -> api(
                "/categories/filter",
                mapOf(
                    "page" to serverPage.toString(),
                    "order" to "",
                    "c" to categorySlug,
                    "o" to "mr",
                ),
            )

            else -> api(
                "/categories/filter",
                mapOf(
                    "page" to serverPage.toString(),
                    "order" to "",
                    "c" to "0",
                    "o" to "mr",
                ),
            )
        }
        val result = pageFrom(data, clientPage, trustTotal = unfiltered)
        if (raw.isBlank() && tags.isNotEmpty() && query.jmCategoryName.isNotBlank() &&
            result.posts.any { it.extra["category"].orEmpty() != query.jmCategoryName }
        ) {
            // Only filter locally when a mirror ignores `c` and returns mixed categories.
            return result.copy(
                posts = result.posts.filter { it.extra["category"] == query.jmCategoryName },
            )
        }
        return result
    }

    override suspend fun popular(query: SearchQuery): GalleryPage {
        val clientPage = query.page.coerceAtLeast(1)
        val serverPage = (clientPage + 1) / 2
        val suffix = when (query.period) {
            "day" -> "_t"
            "week" -> "_w"
            "month" -> "_m"
            else -> ""
        }
        val data = api(
            "/categories/filter",
            mapOf(
                "page" to serverPage.toString(),
                "order" to "",
                "c" to "0",
                "o" to "mv$suffix",
            ),
        )
        return pageFrom(data, clientPage)
    }

    private suspend fun pageFrom(
        data: JSONObject,
        clientPage: Int,
        trustTotal: Boolean = true,
    ): GalleryPage {
        val redirect = data.optString("redirect_aid")
        if (redirect.isNotBlank()) {
            return GalleryPage(posts = listOf(albumPost(redirect)), page = 1, hasMore = false)
        }
        val content = data.optJSONArray("content") ?: JSONArray()
        // Only parse the 40 summaries belonging to this client page.
        val start = if (clientPage % 2 == 1) 0 else CLIENT_PAGE_SIZE
        val end = minOf(content.length(), start + CLIENT_PAGE_SIZE)
        val posts = (start until end).mapNotNull { parseSummary(content.optJSONObject(it)) }
        val total = if (trustTotal) TextUtils.toInt(data.opt("total")) else 0
        val hasMore = when {
            posts.isEmpty() -> false
            !trustTotal -> {
                // /search and /categories/filter return a smaller page than the
                // unfiltered /categories/filter listing (44 instead of 80).
                // Comparing against PAGE_SIZE wrongly marked the first page as
                // the last one, so "单本全彩" stopped at 44 items.
                // Keep paging until the endpoint returns an empty page.
                true
            }
            total > 0 -> clientPage * CLIENT_PAGE_SIZE < total
            else -> clientPage % 2 == 1 && content.length() > CLIENT_PAGE_SIZE ||
                clientPage % 2 == 0 && content.length() >= PAGE_SIZE
        }
        return GalleryPage(posts = posts, page = clientPage, hasMore = hasMore, total = total)
    }

    override suspend fun detail(post: Post): Post {
        val album = api("/album", mapOf("id" to post.id))
        val resolved = resolveAlbum(album)
        return parseAlbum(resolved, post)
    }

    /** Album + chapter metadata for the dedicated JM detail screen. */
    suspend fun albumInfo(albumId: String): JmAlbumInfo {
        val album = resolveAlbum(api("/album", mapOf("id" to albumId)))
        val id = album.optString("id", albumId)
        val chapters = chapterList(album, id).mapIndexed { index, entry ->
            JmChapter(id = entry.first, name = entry.second, index = index + 1)
        }
        val authors = stringArray(album.optJSONArray("authors"))
        val tags = stringArray(album.optJSONArray("tags"))
            .ifEmpty { TextUtils.splitTags(album.optString("tags")) }
        return JmAlbumInfo(
            id = id,
            title = album.optString("name", "JM $id"),
            author = authors.firstOrNull() ?: album.optString("author"),
            tags = tags,
            coverUrl = coverUrl(id),
            description = TextUtils.stripHtml(album.optString("description")),
            pageCount = TextUtils.toInt(album.opt("total_photos")),
            chapters = chapters,
        )
    }

    /** All original pages of one chapter, with strip-descramble metadata. */
    suspend fun chapterItems(chapterId: String, chapterName: String): List<MediaItem> {
        val photo = api("/chapter", mapOf("id" to chapterId))
        val images = photo.optJSONArray("images") ?: return emptyList()
        if (images.length() == 0) return emptyList()
        val scramble = scrambleFor(chapterId)
        val items = mutableListOf<MediaItem>()
        for (i in 0 until images.length()) {
            val fileName = images.optString(i)
            if (fileName.isBlank()) continue
            val ext = TextUtils.extFromUrl(fileName, "jpg")
            val url = "https://$imgHost/media/photos/$chapterId/$fileName"
            items.add(
                MediaItem(
                    id = "$chapterId-$i",
                    url = url,
                    previewUrl = url,
                    sampleUrl = url,
                    ext = ext,
                    kind = if (TextUtils.isVideoExt(ext)) MediaKind.VIDEO else MediaKind.IMAGE,
                    chapter = chapterName,
                    title = chapterName,
                    pageUrl = "$baseUrl/photo/$chapterId",
                    descramble = Descramble(
                        aid = chapterId,
                        scrambleId = scramble,
                        fileName = fileName.substringBeforeLast('.'),
                    ),
                )
            )
        }
        return items
    }

    override suspend fun suggestTags(prefix: String, limit: Int): List<String> = emptyList()

    // -- layer 2 ---------------------------------------------------------
    override suspend fun album(post: Post, onPartial: (List<MediaItem>) -> Unit): AlbumContent {
        val album = resolveAlbum(api("/album", mapOf("id" to post.id)))
        val albumId = album.optString("id", post.id)
        val title = album.optString("name").ifBlank { post.displayTitle }
        val chapters = chapterList(album, albumId)
        val items = mutableListOf<MediaItem>()
        if (chapters.isEmpty()) {
            onPartial(emptyList())
            return AlbumContent(
                postKey = post.key,
                postId = post.id,
                title = title,
                items = emptyList(),
                note = "没有可用的章节",
            )
        }
        chapters.forEachIndexed { index, chapter ->
            val pages = runCatching { chapterItems(chapter.first, chapter.second) }
                .getOrElse { error ->
                    if (error is CancellationException) throw error else emptyList()
                }
            items.addAll(pages)
            onPartial(items.toList())
            Logx.d("JM", "album ${post.id} chapter ${index + 1}/${chapters.size} -> ${items.size} items")
        }
        return AlbumContent(
            postKey = post.key,
            postId = post.id,
            title = title,
            items = items,
            complete = true,
        )
    }

    private fun chapterList(album: JSONObject, albumId: String): List<Pair<String, String>> {
        val series = album.optJSONArray("series") ?: JSONArray()
        val chapters = mutableListOf<Pair<Int, Pair<String, String>>>()
        for (i in 0 until series.length()) {
            val item = series.optJSONObject(i) ?: continue
            val chapterId = item.optString("id")
            if (chapterId.isBlank()) continue
            val sort = TextUtils.toInt(item.opt("sort"), i + 1)
            val name = item.optString("name").ifBlank { "第${sort}话" }
            chapters.add(sort to (chapterId to name))
        }
        if (chapters.isEmpty()) {
            return listOf(albumId to album.optString("name", "第1话"))
        }
        return chapters.sortedBy { it.first }.map { it.second }
    }

    private suspend fun scrambleFor(chapterId: String): Int =
        runCatching { getScrambleId(chapterId) }
            .getOrElse { error ->
                if (error is CancellationException) throw error else DEFAULT_SCRAMBLE
            }

    private fun stringArray(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull {
            array.optString(it).takeIf(String::isNotBlank)
        }
    }

    private suspend fun getScrambleId(photoId: String): Int {
        scrambleCache[photoId]?.let { return it }
        val html = http.getText(
            siteId = id,
            url = apiUrl("/chapter_view_template"),
            params = mapOf(
                "id" to photoId,
                "mode" to "vertical",
                "page" to "0",
                "app_img_shunt" to "1",
                "express" to "off",
                "v" to (System.currentTimeMillis() / 1000).toString(),
            ),
            headers = apiHeaders(),
            referer = referer,
            timeoutSec = 22,
            retries = 1,
            limiterIntervalSec = 0.5,
        )
        val match = SCRAMBLE_REGEX.find(html)
        val value = match?.groupValues?.get(1)?.toIntOrNull() ?: DEFAULT_SCRAMBLE
        if (scrambleCache.size >= MAX_CACHE_ENTRIES) scrambleCache.clear()
        scrambleCache[photoId] = value
        return value
    }

    // -- auth ------------------------------------------------------------
    /** One-shot login: credentials are never persisted, only the AVS cookie. */
    suspend fun login(username: String, password: String): String {
        ensureCookies()
        // Use the same host list as apiUrl() so a custom domain logs in on the right host.
        val hosts = JmDomainManager.apiHosts(settings)
        val host = hosts[apiIndex % hosts.size]
        val ts = nowSeconds()
        val text = http.postForm(
            siteId = id,
            url = "https://$host/login",
            form = mapOf("username" to username, "password" to password),
            headers = apiHeaders(ts),
            referer = "https://$host/",
            timeoutSec = 25,
            retries = 1,
        )
        val envelope = JSONObject(text)
        if (envelope.optInt("code", -1) != 200) {
            throw NetworkException("JM 登录失败（code=${envelope.optInt("code")}）")
        }
        val data = JSONObject(JmCrypto.decryptResponse(envelope.optString("data"), ts))
        val session = data.optString("s")
        if (session.isBlank()) {
            throw NetworkException("JM 登录未返回有效会话（AVS 为空）")
        }
        // Keep the session valid across API-host rotation; one batch write
        // instead of one full cookies.json rewrite per host.
        http.cookies.putAll(id, "AVS", session, hosts)
        val name = data.optString("username").ifBlank { username }
        settings.jmUsername = name
        settings.jmUserId = data.optString("uid")
        settings.jmProfile = data.toString()
        Logx.i("JM", "login ok uid=${data.optString("uid")} username=$name")
        return name
    }

    fun logout() {
        http.cookies.clearSite(id)
        cookiesSeeded = false
        settings.jmUsername = ""
        settings.jmUserId = ""
        settings.jmProfile = ""
    }

    fun hasSession(): Boolean = http.cookies.cookiesForSite(id)
        .any { it.name.equals("AVS", ignoreCase = true) && it.value.isNotBlank() }

    /** Categories + tag blocks from the JM mobile API, cached for 10 minutes. */
    suspend fun categories(): JmFilterCatalog {
        val cached = catalogCache
        if (cached != null && System.currentTimeMillis() - catalogAt < 10 * 60_000L) {
            return cached
        }
        val data = api("/categories", emptyMap())
        val categories = mutableListOf<JmCategory>()
        val categoryArray = data.optJSONArray("categories") ?: JSONArray()
        for (i in 0 until categoryArray.length()) {
            val item = categoryArray.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val name = item.optString("name")
            val slug = item.optString("slug")
            if (id == "0" || name.isBlank() || slug.isBlank()) continue
            categories.add(
                JmCategory(
                    id = id,
                    name = name,
                    slug = slug,
                    type = item.optString("type", "slug"),
                ),
            )
        }
        val groups = mutableListOf<JmTagGroup>()
        val blockArray = data.optJSONArray("blocks") ?: JSONArray()
        for (i in 0 until blockArray.length()) {
            val block = blockArray.optJSONObject(i) ?: continue
            val tagsArray = block.optJSONArray("content") ?: continue
            val tags = (0 until tagsArray.length()).mapNotNull {
                tagsArray.optString(it).takeIf(String::isNotBlank)
            }
            if (tags.isNotEmpty()) {
                groups.add(JmTagGroup(block.optString("title"), tags))
            }
        }
        val catalog = JmFilterCatalog(categories, groups)
        catalogCache = catalog
        catalogAt = System.currentTimeMillis()
        return catalog
    }

    // -- discovery -------------------------------------------------------
    suspend fun latestPage(page: Int): GalleryPage =
        parseLatestPayload(
            apiRaw("/latest", mapOf("page" to (page - 1).coerceAtLeast(0).toString())),
            page,
            coverUrl = ::coverUrl,
            baseUrl = baseUrl,
        )

    suspend fun ranking(period: String, page: Int): GalleryPage {
        val suffix = when (period) {
            "day" -> "_t"
            "month" -> "_m"
            else -> "_w"
        }
        return pageFrom(
            api(
                "/categories/filter",
                mapOf("page" to page.toString(), "order" to "", "c" to "0", "o" to "mv$suffix"),
            ),
            page,
        )
    }

    suspend fun randomPage(): GalleryPage {
        val raw = apiRaw("/random_recommend", emptyMap())
        return rawPage(raw, 1)
    }

    suspend fun weekPage(page: Int, type: String = "manga"): GalleryPage {
        val data = api(
            "/week/filter",
            mapOf("id" to "", "type" to type, "page" to page.toString()),
        )
        return pageFromList(data, page)
    }

    suspend fun hotTags(): List<String> {
        val raw = apiRaw("/hot_tags", emptyMap())
        val array = runCatching { JSONArray(raw) }.getOrNull()
            ?: runCatching { JSONObject(raw).optJSONArray("list") }.getOrNull()
            ?: JSONArray()
        return (0 until array.length()).mapNotNull { i ->
            array.optString(i).takeIf { it.isNotBlank() }
        }
    }

    // -- account ---------------------------------------------------------
    suspend fun accountFavorites(page: Int, folderId: String = "0"): GalleryPage {
        val data = api(
            "/favorite",
            mapOf("page" to page.toString(), "folder_id" to folderId, "o" to "favorite_time"),
        )
        return pageFromList(data, page)
    }

    suspend fun favoriteFolders(): List<Pair<String, String>> {
        val data = api(
            "/favorite",
            mapOf("page" to "1", "folder_id" to "0", "o" to "favorite_time"),
        )
        val array = data.optJSONArray("folder_list") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("FID").ifBlank { item.optString("id") }
            val name = item.optString("name")
            if (id.isBlank() || name.isBlank()) null else id to name
        }
    }

    suspend fun tracking(page: Int): GalleryPage {
        val data = apiPost("/album_tracking", mapOf("page" to page.toString()))
        return pageFromList(data, page)
    }

    suspend fun watchList(page: Int): GalleryPage {
        val data = api("/watch_list", mapOf("page" to page.toString()))
        return pageFromList(data, page)
    }

    suspend fun profile(): JSONObject {
        val uid = settings.jmUserId
        if (uid.isBlank()) {
            return cachedProfile() ?: throw NetworkException("登录信息不完整，请重新登录 JM 账号")
        }
        return runCatching { api("/useredit/$uid", emptyMap()) }
            .getOrElse { error ->
                cachedProfile() ?: throw error
            }
    }

    private fun cachedProfile(): JSONObject? =
        runCatching { JSONObject(settings.jmProfile) }.getOrNull()
            ?.takeIf { it.length() > 0 }

    suspend fun checkIn(date: String? = null): String {
        val uid = settings.jmUserId
        if (uid.isBlank()) throw NetworkException("请先登录 JM 账号")
        val daily = api("/daily", mapOf("user_id" to uid))
        val dailyId = daily.optString("daily_id")
        // Empty daily task list means there is no check-in available today.
        if (dailyId.isBlank()) return "已签到"
        val form = mutableMapOf("user_id" to uid, "daily_id" to dailyId)
        if (!date.isNullOrBlank()) form["date"] = date
        val ts = nowSeconds()
        val envelope = apiPostEnvelope("/daily_chk", form, ts)
        val code = envelope.optInt("code", -1)
        val encrypted = envelope.optString("data")
        val decrypted = if (encrypted.isBlank()) "" else
            runCatching { JmCrypto.decryptResponse(encrypted, ts) }.getOrDefault("")
        val msg = listOfNotNull(
            envelope.optString("msg").takeIf { it.isNotBlank() },
            envelope.optString("errorMsg").takeIf { it.isNotBlank() },
            runCatching { JSONObject(decrypted).optString("msg") }.getOrNull()?.takeIf { it.isNotBlank() },
            decrypted.takeIf { it.isNotBlank() && it.length <= 80 },
        ).firstOrNull().orEmpty()
        if (msg.contains("已签") || msg.contains("重复")) return "已签到"
        if (code == 200) {
            return if (msg.contains("成功")) "签到成功" else msg.ifBlank { "签到成功" }
        }
        throw NetworkException(msg.ifBlank { "JM 接口返回 code=$code" })
    }

    suspend fun toggleFavorite(albumId: String): String {
        val raw = apiPostRaw("/favorite", mapOf("aid" to albumId.trim()))
        return runCatching { JSONObject(raw).optString("msg") }.getOrDefault("") 
            .ifBlank { "收藏状态已更新" }
    }

    suspend fun likeAlbum(albumId: String): String {
        val raw = apiPostRaw("/like", mapOf("id" to albumId.trim()))
        return runCatching { JSONObject(raw).optString("msg") }.getOrDefault("")
            .ifBlank { "已点赞" }
    }

    suspend fun isTracked(albumId: String): Boolean {
        val raw = apiRaw("/album_sertracking", mapOf("id" to albumId.trim()))
        return raw.trim().trim('"') in listOf("true", "1")
    }

    suspend fun toggleTracking(albumId: String): String {
        val raw = apiPostRaw("/album_sertracking", mapOf("id" to albumId.trim()))
        return runCatching { JSONObject(raw).optString("msg") }.getOrDefault("")
            .ifBlank { "追更状态已更新" }
    }

    // -- comments --------------------------------------------------------
    suspend fun comments(albumId: String, page: Int): JSONObject = api(
        "/forum",
        mapOf("mode" to "all", "page" to page.toString(), "aid" to albumId.trim()),
    )

    suspend fun postComment(albumId: String, content: String, replyTo: String? = null): JSONObject {
        val form = mutableMapOf("comment" to content, "aid" to albumId.trim())
        if (!replyTo.isNullOrBlank()) form["comment_id"] = replyTo
        return apiPost("/comment", form)
    }

    suspend fun deleteComment(commentId: String, albumId: String): JSONObject =
        apiPost("/comment_delete", mapOf("comment_id" to commentId, "aid" to albumId.trim()))

    suspend fun favoriteTags(): List<String> {
        val raw = apiRaw("/tags_favorite", emptyMap())
        val array = runCatching { JSONArray(raw) }.getOrNull()
            ?: runCatching { JSONObject(raw).optJSONArray("list") }.getOrNull()
            ?: JSONArray()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i)
            if (item != null) {
                item.optString("tag").ifBlank { item.optString("name") }.takeIf { it.isNotBlank() }
            } else {
                array.optString(i).takeIf { it.isNotBlank() }
            }
        }
    }

    suspend fun updateFavoriteTags(tags: String, action: String): JSONObject =
        apiPost("/tags_favorite_update", mapOf("type" to action, "tags" to tags))

    suspend fun postsByIds(ids: List<String>): GalleryPage = coroutineScope {
        // Batch lookups used to fan out one /album request per id with no cap.
        val semaphore = Semaphore(MAX_BATCH_CONCURRENCY)
        val posts = ids.distinct().map { id ->
            async {
                semaphore.withPermit {
                    runCatching {
                        detail(Post(site = "jm", id = id))
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
        GalleryPage(posts = posts, page = 1, hasMore = false, total = posts.size)
    }

    // -- parsing ---------------------------------------------------------
    private suspend fun rawPage(raw: String, page: Int): GalleryPage {
        val trimmed = raw.trim()
        val data = when {
            trimmed.startsWith("[") -> JSONObject().put("content", JSONArray(trimmed))
            else -> JSONObject(trimmed)
        }
        return pageFrom(data, page)
    }

    private suspend fun pageFromList(data: JSONObject, page: Int): GalleryPage {
        val array = data.optJSONArray("content") ?: data.optJSONArray("list") ?: JSONArray()
        val posts = (0 until array.length()).mapNotNull { parseSummary(array.optJSONObject(it)) }
        val total = TextUtils.toInt(data.opt("total"))
        val hasMore = if (total > 0) page * PAGE_SIZE < total else posts.size >= PAGE_SIZE
        return GalleryPage(posts = posts, page = page, hasMore = hasMore, total = total)
    }

    private fun parseSummary(item: JSONObject?): Post? =
        parseSummary(item, site = id, baseUrl = baseUrl, coverUrl = ::coverUrl)

    private suspend fun albumPost(albumId: String): Post {
        val album = resolveAlbum(api("/album", mapOf("id" to albumId)))
        return parseAlbum(album, null)
    }

    private suspend fun resolveAlbum(album: JSONObject): JSONObject {
        val id = album.optString("id")
        val seriesId = album.optString("series_id")
        if (seriesId.isNotBlank() && seriesId != "0" && seriesId != id) {
            // A chapter id was supplied; the caller's album lives one level up.
            return runCatching { api("/album", mapOf("id" to seriesId)) }.getOrDefault(album)
        }
        return album
    }

    private fun parseAlbum(album: JSONObject, base: Post?): Post {
        val albumId = album.optString("id", base?.id.orEmpty())
        val tags = album.optJSONArray("tags")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        } ?: base?.tags ?: emptyList()
        val authors = album.optJSONArray("authors")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        } ?: emptyList()
        val author = authors.firstOrNull() ?: album.optString("author", base?.author.orEmpty())
        val series = album.optJSONArray("series") ?: JSONArray()
        val chapterCount = if (album.optString("series_id") in setOf("0", "")) 1 else series.length()
        return Post(
            site = id,
            id = albumId,
            title = album.optString("name", base?.title.orEmpty()),
            previewUrl = coverUrl(albumId),
            sampleUrl = coverUrl(albumId),
            fileUrl = "",
            width = 0,
            height = 0,
            ext = "jpg",
            tags = tags,
            author = author,
            score = TextUtils.toInt(album.opt("likes")),
            rating = "e",
            pageUrl = "$baseUrl/album/$albumId",
            source = coverUrl(albumId),
            itemCount = TextUtils.toInt(album.opt("total_photos")),
            extra = mapOf(
                "chapter_count" to chapterCount.toString(),
                "views" to album.optString("total_views"),
                "likes" to album.optString("likes"),
                "description" to TextUtils.stripHtml(album.optString("description")),
                "pub_date" to album.optString("addtime"),
            ),
        )
    }

    private fun coverUrl(albumId: String): String = "https://$imgHost/media/albums/${albumId}_3x4.jpg"

    companion object {
        /**
         * /latest is 0-based and returns either a bare JSONArray of summaries or
         * an object envelope carrying them. Each request is one full server page;
         * hasMore follows total when supplied, otherwise the returned page size.
         */
        internal fun parseLatestPayload(
            raw: String,
            page: Int,
            coverUrl: (String) -> String,
            baseUrl: String = "https://18comic.vip",
        ): GalleryPage {
            val trimmed = raw.trim()
            val array: JSONArray
            val total: Int
            if (trimmed.startsWith("[")) {
                array = JSONArray(trimmed)
                total = 0
            } else {
                val data = JSONObject(trimmed)
                array = data.optJSONArray("content")
                    ?: data.optJSONArray("list")
                    ?: data.optJSONArray("data")
                    ?: JSONArray()
                total = TextUtils.toInt(data.opt("total"))
            }
            val posts = (0 until array.length()).mapNotNull {
                parseSummary(array.optJSONObject(it), site = "jm", baseUrl = baseUrl, coverUrl = coverUrl)
            }
            val hasMore = when {
                posts.isEmpty() -> false
                total > 0 -> page * PAGE_SIZE < total
                else -> array.length() >= PAGE_SIZE
            }
            return GalleryPage(posts = posts, page = page, hasMore = hasMore, total = total)
        }

        private fun parseSummary(
            item: JSONObject?,
            site: String,
            baseUrl: String,
            coverUrl: (String) -> String,
        ): Post? {
            if (item == null) return null
            val albumId = item.optString("id")
            if (albumId.isBlank()) return null
            val tags = item.optJSONArray("tags")?.let { array ->
                (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
            } ?: TextUtils.splitTags(item.optString("tags"))
            val category = item.optJSONObject("category")?.optString("title").orEmpty()
            return Post(
                site = site,
                id = albumId,
                title = item.optString("name"),
                previewUrl = coverUrl(albumId),
                sampleUrl = coverUrl(albumId),
                fileUrl = "",
                ext = "jpg",
                tags = tags,
                author = item.optString("author"),
                pageUrl = "$baseUrl/album/$albumId",
                rating = "e",
                images = emptyList(),
                itemCount = 0,
                extra = mapOf(
                    "category" to category,
                    "description" to TextUtils.stripHtml(item.optString("description")),
                ),
            )
        }

        private const val PAGE_SIZE = 80
        private const val CLIENT_PAGE_SIZE = 40
        private const val DEFAULT_SCRAMBLE = 220980
        private const val MAX_CACHE_ENTRIES = 512
        private const val MAX_BATCH_CONCURRENCY = 5
        private val SCRAMBLE_REGEX = Regex("var\\s+scramble_id\\s*=\\s*(\\d+)")

        /** Public image hosts. */
        private val IMG_HOSTS = JmDomainManager.IMAGE_CANDIDATES
    }
}
