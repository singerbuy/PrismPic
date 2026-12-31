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
import com.jmcomic.android.core.CancelledException
import com.jmcomic.android.core.ChallengeException
import com.jmcomic.android.core.NetworkException
import com.jmcomic.android.site.SiteRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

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

    /** Bounded LRU map kept in plain JVM collections so cache logic is unit-testable. */
    private class BoundedCache<T>(private val maxSize: Int) {
        private val map = object : LinkedHashMap<String, T>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?): Boolean =
                size > maxSize
        }

        @Synchronized
        fun get(key: String): T? = map[key]

        @Synchronized
        fun put(key: String, value: T) {
            map[key] = value
        }

        @Synchronized
        fun evictAll() {
            map.clear()
        }
    }

    private val pageCache = BoundedCache<Entry<GalleryPage>>(96)
    private val detailCache = BoundedCache<Entry<Post>>(256)
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshing = ConcurrentHashMap.newKeySet<String>()
    /** Single-flight network fetches keyed by page cache key. */
    private val fetchInFlight = ConcurrentHashMap<String, CompletableDeferred<GalleryPage>>()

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
            if (cached != null && CacheFreshness.isWithinTtl(now - cached.at, ttl)) {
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
                    pageCache.put(
                        key,
                        Entry(CacheFreshness.memoryTimestamp(disk.savedAt, now), disk.page),
                    )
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
        // Join an in-flight request for the same key (e.g. background refresh vs
        // foreground reload) instead of issuing a duplicate network call.
        fetchInFlight[key]?.let { return it.await() }
        val deferred = CompletableDeferred<GalleryPage>()
        val existing = fetchInFlight.putIfAbsent(key, deferred)
        if (existing != null) return existing.await()
        // Run the shared network call in an independent scope: cancelling the
        // initiating caller must never cancel or poison waiters sharing this key.
        refreshScope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    val page = if (mode == "popular") adapter.popular(query) else adapter.search(query)
                    pageCache.put(key, Entry(System.currentTimeMillis(), page))
                    diskCache?.write(key, page)
                    page
                }
                deferred.complete(page)
            } catch (cancel: CancellationException) {
                // Translate internal scope cancellation into a retryable error
                // so waiters never receive the initiator's CancellationException.
                deferred.completeExceptionally(CancelledException("单飞请求已中断：$siteId"))
            } catch (error: Throwable) {
                deferred.completeExceptionally(error)
            } finally {
                fetchInFlight.remove(key, deferred)
            }
        }
        return deferred.await()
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
        var hasMore = true
        var total = 0
        var capability = false
        try {
            // JM's tag+category filter is applied client-side after /search.
            // A single API page may contain no item of the selected category;
            // keep scanning until this batch has cards, the API ends, or the
            // time budget of BatchRoundPolicy is spent.
            val startedAt = System.nanoTime()
            var round = 0
            while (BatchRoundPolicy.shouldStartRound(
                    round = round,
                    siteId = siteId,
                    elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L,
                    collected = posts.size,
                    target = BATCH_SIZE,
                    hasMore = hasMore,
                )
            ) {
                val result = fetch(siteId, mode, query.copy(page = page), force = force)
                total = maxOf(total, result.total)
                posts.addAll(result.posts)
                hasMore = result.hasMore
                page = maxOf(page, result.page) + 1
                round++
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
        val ttl = settings.detailCacheTtl * 1000L
        val now = System.currentTimeMillis()
        val cached = detailCache.get(key)
        if (cached != null && ttl > 0 && now - cached.at <= ttl) {
            return cached.value
        }
        val diskKey = "detail|$key"
        if (ttl > 0) {
            val disk = withContext(Dispatchers.IO) { diskCache?.read(diskKey) }
            val diskPost = disk?.page?.posts?.firstOrNull()
            if (diskPost != null && now - disk.savedAt in 0..ttl) {
                detailCache.put(key, Entry(CacheFreshness.memoryTimestamp(disk.savedAt, now), diskPost))
                return diskPost
            }
        }
        val adapter = registry.get(post.site) ?: return post
        val detailed = withContext(Dispatchers.IO) {
            runCatching { adapter.detail(post) }.getOrDefault(post)
        }
        detailCache.put(key, Entry(System.currentTimeMillis(), detailed))
        if (detailed != post) {
            withContext(Dispatchers.IO) {
                runCatching {
                    diskCache?.write(diskKey, GalleryPage(posts = listOf(detailed), page = 1, hasMore = false))
                }
            }
        }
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
