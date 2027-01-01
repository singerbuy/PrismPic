package com.jmcomic.android

import android.content.Context
import com.jmcomic.android.core.PageDiskCache
import com.jmcomic.android.core.Settings
import com.jmcomic.android.download.DownloadManager
import com.jmcomic.android.download.DownloadPlanner
import com.jmcomic.android.download.DownloadRequest
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.JmLocalStore
import com.jmcomic.android.data.EhLocalStore
import com.jmcomic.android.media.ImageEngine
import com.jmcomic.android.net.CookieStore
import com.jmcomic.android.net.HttpEngine
import com.jmcomic.android.net.ProxyController
import com.jmcomic.android.repo.GalleryRepository
import com.jmcomic.android.site.SiteRegistry
import com.jmcomic.android.site.adapters.JmAdapter

/**
 * Manual dependency container. Kept small on purpose: one process-wide graph
 * shared by activities, fragments and the download service.
 */
class AppContainer internal constructor(
    context: Context,
    onWarmRequestsIdle: (() -> Unit)? = null,
) {

    constructor(context: Context) : this(context, null)

    val appContext: Context = context.applicationContext

    val settings = Settings(appContext)
    val jmLocal = JmLocalStore(appContext)
    val ehLocal = EhLocalStore(appContext)
    val proxy = ProxyController(settings)
    val cookies = CookieStore(appContext)
    val http = HttpEngine(settings, cookies, proxy)
    val registry = SiteRegistry(appContext, http, settings, onWarmRequestsIdle)
    val repository = GalleryRepository(registry, settings, PageDiskCache(appContext))

    val images = ImageEngine(appContext, http, settings) { siteId -> imageHeaders(siteId) }
    val downloads = DownloadManager(appContext, http, settings, registry)

    init {
        proxy.refresh()
        cookies.registerSiteHost("jm", "https://www.cdnutc.club/")
    }

    fun imageHeaders(siteId: String): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        val adapter = registry.get(siteId)
        if (adapter != null) {
            headers.putAll(adapter.mediaHeaders())
            if (adapter.referer.isNotBlank()) headers["Referer"] = adapter.referer
        }
        headers.putIfAbsent("User-Agent", settings.userAgent(siteId))
        return headers
    }

    fun refererFor(siteId: String): String = registry.get(siteId)?.referer.orEmpty()

    fun reloadRules(): Int {
        val count = registry.reloadRules()
        repository.invalidate()
        return count
    }

    fun jmAdapter(): JmAdapter? = registry.get("jm") as? JmAdapter

    fun enqueuePost(post: Post): List<DownloadRequest> {
        val site = registry.get(post.site) ?: return emptyList()
        return DownloadPlanner.forPost(site, post, settings.groupBySite)
    }

    fun enqueueAlbum(post: Post, items: List<MediaItem>): List<DownloadRequest> {
        val site = registry.get(post.site) ?: return emptyList()
        return DownloadPlanner.forPostItems(site, post, items, settings.groupBySite)
    }

    fun enqueueItem(post: Post, item: MediaItem, index: Int): DownloadRequest? {
        val site = registry.get(post.site) ?: return null
        if (item.url.isBlank()) return null
        return DownloadPlanner.forItem(site, post, item, index, settings.groupBySite)
    }
}
