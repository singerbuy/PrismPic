package com.jmcomic.android.repo

import com.jmcomic.android.core.GalleryException
import com.jmcomic.android.core.PageDiskCache
import com.jmcomic.android.core.Settings
import com.jmcomic.android.core.UnsupportedCapabilityException
import com.jmcomic.android.data.model.AlbumContent
import com.jmcomic.android.data.model.BATCH_SIZE
import com.jmcomic.android.data.model.BatchResult
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.core.ChallengeException
import com.jmcomic.android.core.NetworkException
import com.jmcomic.android.site.SiteRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import android.util.LruCache

/**
 * Service facade (desktop `GalleryService`): TTL page/detail caches plus the
 * batch/album orchestration used by the three UI layers.
 */
class GalleryRepository(
    private val registry: SiteRegistry,
    private val settings: Settings,
    private val diskCache: PageDiskCache? = null,
) {

    private data class Entry<T>(val at: Long, val value: T)

    private val pageCache = LruCache<String, Entry<GalleryPage>>(96)
    private val detailCache = LruCache<String, Entry<Post>>(256)
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshing = ConcurrentHashMap.newKeySet<String>()

    suspend fun fetch(
        siteId: String,
        mode: String,
        query: SearchQuery,
        force: Boolean = false,
    ): GalleryPage {
        val key = cacheKey(siteId, mode, query)
        val now = System.currentTimeMillis()
        val ttl = settings.pageCacheTtl * 1000L
        if (!force) {
            val cached = pageCache.get(key)
            if (cached != null && ttl > 0 && now - cached.at <= ttl) {
                return cached.value
            }
            // In-memory cache dies with the process; disk cache lets a restarted
            // app paint the home grid immediately instead of waiting on the API.
            // File IO + JSON parsing must never run on the main thread.
            val disk = withContext(Dispatchers.IO) { diskCache?.read(key) }
            if (disk != null) {
                val maxAge = if (siteId == "jm" && query.page <= 2) {
                    JM_DISK_TTL_MS
                } else {
                    maxOf(ttl, OTHER_DISK_TTL_MS)
                }
                val age = now - disk.savedAt
                if (age in 0..maxAge) {
                    pageCache.put(key, Entry(now, disk.page))
                    if (age > FRESH_MS && refreshing.add(key)) {
                        refreshScope.launch {
                            try {
                                fetch(siteId, mode, query, force = true)
                            } catch (_: Exception) {
                                // Keep serving the cached page if refresh fails.
                            } finally {
                                refreshing.remove(key)
                            }
                        }
                    }
                    return disk.page
                }
            }
        }
        val adapter = registry.get(siteId) ?: throw UnsupportedCapabilityException("站点不存在：$siteId")
        return withContext(Dispatchers.IO) {
            val page = if (mode == "popular") adapter.popular(query) else adapter.search(query)
            pageCache.put(key, Entry(System.currentTimeMillis(), page))
            diskCache?.write(key, page)
            page
        }
    }

    /**
     * One waterfall batch: fetch up to 4 adapter pages to fill [BATCH_SIZE].
     * Errors never escape; the UI decides whether to show a banner.
     */
    suspend fun fetchBatch(
        siteId: String,
        mode: String,
        query: SearchQuery,
        startPage: Int,
        force: Boolean = false,
    ): BatchResult {
        val adapter = registry.get(siteId)
            ?: return BatchResult(error = "站点不存在：$siteId", nextPage = startPage)
        val posts = mutableListOf<Post>()
        var page = startPage.coerceAtLeast(1)
        var hasMore = false
        var total = 0
        var capability = false
        try {
            // JM's tag+category filter is applied client-side after /search.
            // A single API page may contain no item of the selected category;
            // keep scanning until this batch has cards or the API truly ends.
            val maxRounds = if (siteId == "jm") 24 else 4
            for (round in 0 until maxRounds) {
                if (posts.size >= BATCH_SIZE) break
                val result = fetch(siteId, mode, query.copy(page = page), force = force)
                total = maxOf(total, result.total)
                posts.addAll(result.posts)
                hasMore = result.hasMore
                page = maxOf(page, result.page) + 1
                if (!result.hasMore || posts.size >= BATCH_SIZE) break
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (challenge: ChallengeException) {
            return BatchResult(
                posts = posts,
                nextPage = page,
                hasMore = false,
                total = total,
                error = challenge.message.orEmpty(),
                challenge = true,
                challengedUrl = challenge.challengedUrl,
                suggestProxy = true,
            )
        } catch (network: NetworkException) {
            return BatchResult(
                posts = posts,
                nextPage = page,
                hasMore = false,
                total = total,
                error = network.message.orEmpty(),
                suggestProxy = true,
            )
        } catch (unsupported: UnsupportedCapabilityException) {
            capability = true
            return BatchResult(
                posts = posts,
                nextPage = page,
                hasMore = false,
                total = total,
                error = unsupported.message.orEmpty(),
                capability = true,
            )
        } catch (error: GalleryException) {
            return BatchResult(
                posts = posts,
                nextPage = page,
                hasMore = false,
                total = total,
                error = error.message.orEmpty(),
            )
        } catch (error: Exception) {
            return BatchResult(
                posts = posts,
                nextPage = page,
                hasMore = false,
                total = total,
                error = "加载失败：${error.message}",
                suggestProxy = true,
            )
        }
        return BatchResult(
            posts = posts,
            nextPage = page,
            hasMore = hasMore,
            total = total,
            capability = capability,
        )
    }

    suspend fun detail(post: Post): Post {
        val key = "${post.site}:${post.id}"
        val cached = detailCache.get(key)
        val ttl = settings.detailCacheTtl * 1000L
        if (cached != null && ttl > 0 && System.currentTimeMillis() - cached.at <= ttl) {
            return cached.value
        }
        val adapter = registry.get(post.site) ?: return post
        val detailed = withContext(Dispatchers.IO) {
            runCatching { adapter.detail(post) }.getOrDefault(post)
        }
        detailCache.put(key, Entry(System.currentTimeMillis(), detailed))
        return detailed
    }

    /**
     * Layer-2 stream. Emits partial snapshots while chapters resolve, then the
     * final album. Cancelling the collector stops further network work.
     */
    fun albumFlow(post: Post): Flow<AlbumContent> = channelFlow {
        val adapter = registry.get(post.site)
        if (adapter == null) {
            close(UnsupportedCapabilityException("站点不存在：${post.site}"))
            return@channelFlow
        }
        try {
            val final = withContext(Dispatchers.IO) {
                adapter.album(post) { partial ->
                    trySend(
                        AlbumContent(
                            postKey = post.key,
                            postId = post.id,
                            title = post.displayTitle,
                            items = partial,
                            complete = false,
                        )
                    )
                }
            }
            send(final)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            close(error)
        }
    }.flowOn(Dispatchers.IO)

    suspend fun suggestTags(siteId: String, prefix: String, limit: Int = 10): List<String> {
        val adapter = registry.get(siteId) ?: return emptyList()
        return withContext(Dispatchers.IO) {
            runCatching { adapter.suggestTags(prefix, limit) }.getOrDefault(emptyList())
        }
    }

    fun invalidate() {
        pageCache.evictAll()
        detailCache.evictAll()
        diskCache?.clear()
    }

    private fun cacheKey(siteId: String, mode: String, query: SearchQuery): String =
        "$siteId|$mode|${query.tags}|${query.page}|${query.rating}|${query.sort}|${query.period}|" +
            "${query.jmCategorySlug}|${query.jmTag}"

    companion object {
        private const val JM_DISK_TTL_MS = 30L * 60 * 1000
        private const val OTHER_DISK_TTL_MS = 10L * 60 * 1000
        private const val FRESH_MS = 60L * 1000
    }
}
