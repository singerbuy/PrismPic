package com.jmcomic.android.core

import android.content.Context
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.Post
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persistent gallery page cache. Unlike [GalleryRepository]'s in-memory
 * LruCache, this survives process restarts so the home grid can paint cached
 * cards immediately while fresh data is fetched in the background.
 */
class PageDiskCache(context: Context) {

    data class CachedPage(val page: GalleryPage, val savedAt: Long)

    private val dir = File(context.applicationContext.cacheDir, "pages").apply { mkdirs() }

    /** Trimming walks every shard, so it is batched instead of running on each write. */
    private val writesSinceTrim = java.util.concurrent.atomic.AtomicInteger(0)

    fun read(key: String): CachedPage? {
        val file = fileFor(key)
        if (!file.exists()) return null
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val savedAt = root.optLong("saved_at", 0L)
            val posts = root.optJSONArray("posts")?.let { array ->
                (0 until array.length()).mapNotNull { parsePost(array.optJSONObject(it)) }
            }.orEmpty()
            CachedPage(
                page = GalleryPage(
                    posts = posts,
                    page = root.optInt("page", 1),
                    hasMore = root.optBoolean("has_more", false),
                    total = root.optInt("total", 0),
                ),
                savedAt = savedAt,
            )
        }.onFailure { error ->
            Logx.w("PageCache", "read failed for ${file.name}", error)
            file.delete()
        }.getOrNull()
    }

    fun write(key: String, page: GalleryPage) {
        val json = JSONObject().apply {
            put("saved_at", System.currentTimeMillis())
            put("page", page.page)
            put("has_more", page.hasMore)
            put("total", page.total)
            val array = JSONArray()
            page.posts.forEach { array.put(serialize(it)) }
            put("posts", array)
        }
        runCatching {
            val file = fileFor(key)
            file.parentFile?.mkdirs()
            // Atomic replace: a crash mid-write must never leave truncated JSON.
            AtomicFiles.writeText(file, json.toString())
            if (writesSinceTrim.incrementAndGet() >= TRIM_EVERY_WRITES) {
                writesSinceTrim.set(0)
                trim()
            }
        }.onFailure { error ->
            Logx.w("PageCache", "write failed", error)
        }
    }

    fun delete(key: String) {
        runCatching { fileFor(key).delete() }
    }

    fun clear() {
        runCatching { PageCacheFiles.clearSharded(dir) }
    }

    private fun fileFor(key: String): File {
        val name = TextUtils.sha1(key) + ".json"
        return File(File(dir, name.take(2)), name)
    }

    private fun trim() {
        val files = dir.listFiles()?.flatMap { it.listFiles()?.toList().orEmpty() }.orEmpty()
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES).forEach { it.delete() }
    }

    private fun serialize(post: Post): JSONObject = JSONObject().apply {
        put("site", post.site)
        put("id", post.id)
        put("title", post.title)
        put("preview_url", post.previewUrl)
        put("sample_url", post.sampleUrl)
        put("file_url", post.fileUrl)
        put("width", post.width)
        put("height", post.height)
        put("ext", post.ext)
        put("score", post.score)
        put("rating", post.rating)
        put("page_url", post.pageUrl)
        put("source", post.source)
        put("author", post.author)
        put("item_count", post.itemCount)
        put("kind", post.kindHint.name)
        put("fallback_cover_url", post.fallbackCoverUrl)
        put("tags", JSONArray(post.tags))
        put("tag_types", JSONObject().apply {
            post.tagTypes.forEach { (k, v) -> runCatching { put(k, v) } }
        })
        put("extra", JSONObject().apply {
            post.extra.forEach { (k, v) -> runCatching { put(k, v) } }
        })
    }

    private fun parsePost(obj: JSONObject?): Post? {
        if (obj == null) return null
        val site = obj.optString("site")
        val id = obj.optString("id")
        if (site.isBlank() || id.isBlank()) return null
        val tags = obj.optJSONArray("tags")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        }.orEmpty()
        val tagTypes = obj.optJSONObject("tag_types")?.let(::toMap).orEmpty()
        val extra = obj.optJSONObject("extra")?.let(::toMap).orEmpty()
        return Post(
            site = site,
            id = id,
            title = obj.optString("title"),
            previewUrl = obj.optString("preview_url"),
            sampleUrl = obj.optString("sample_url"),
            fileUrl = obj.optString("file_url"),
            width = obj.optInt("width"),
            height = obj.optInt("height"),
            ext = obj.optString("ext", "jpg"),
            tags = tags,
            tagTypes = tagTypes,
            score = obj.optInt("score"),
            rating = obj.optString("rating", "s"),
            pageUrl = obj.optString("page_url"),
            source = obj.optString("source"),
            author = obj.optString("author"),
            itemCount = obj.optInt("item_count"),
            kindHint = runCatching { MediaKind.valueOf(obj.optString("kind", "IMAGE")) }
                .getOrDefault(MediaKind.IMAGE),
            extra = extra,
            fallbackCoverUrl = obj.optString("fallback_cover_url"),
        )
    }

    private fun toMap(obj: JSONObject): Map<String, String> {
        val result = HashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key] = obj.optString(key)
        }
        return result
    }

    companion object {
        private const val MAX_FILES = 120
        private const val TRIM_EVERY_WRITES = 8
    }
}
