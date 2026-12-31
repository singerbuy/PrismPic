package com.jmcomic.android.data

import android.content.Context
import com.jmcomic.android.core.Logx
import com.jmcomic.android.data.model.Post
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local E-Hentai favourites and reading history.
 *
 * Both lists are cached in memory after the first read so page turns do not
 * re-parse the history JSON, and every write is atomic via
 * [HistoryJsonFiles.writeAtomically].
 */
class EhLocalStore internal constructor(
    private val file: File,
    private val historyFile: File,
) {
    constructor(context: Context) : this(
        File(context.filesDir, "gallery/eh_favorites.json"),
        File(context.filesDir, "gallery/eh_history.json"),
    )

    private val lock = Any()
    private var favoriteCache: MutableList<Entry>? = null
    private var historyCache: MutableList<History>? = null

    data class Entry(
        val id: String,
        val title: String,
        val author: String,
        val coverUrl: String,
        val pageUrl: String,
        val pages: Int,
        val addedAt: Long = System.currentTimeMillis(),
    ) {
        fun toPost(): Post = Post(
            site = "eh",
            id = id,
            title = title,
            previewUrl = coverUrl,
            sampleUrl = coverUrl,
            author = author,
            pageUrl = pageUrl,
            itemCount = pages,
        )
    }

    fun list(): List<Entry> = synchronized(lock) {
        favoriteEntries().sortedByDescending { it.addedAt }
    }

    fun isFavorite(id: String): Boolean = synchronized(lock) {
        favoriteEntries().any { it.id == id }
    }

    data class History(
        val post: Post,
        val page: Int,
        val total: Int,
        val updatedAt: Long,
    )

    @JvmOverloads
    fun saveHistory(
        post: Post,
        page: Int,
        total: Int,
        updatedAt: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            val existing = historyEntries().firstOrNull { it.post.id == post.id }
            // A delayed old write must never roll back a newer reading position.
            if (existing != null && updatedAt < existing.updatedAt) return@synchronized
            val entries = historyEntries().filter { it.post.id != post.id }.toMutableList()
            entries.add(0, History(post, page.coerceAtLeast(0), total, maxOf(updatedAt, existing?.updatedAt ?: 0L)))
            persistHistory(entries)
        }
    }

    fun lastHistory(): History? = synchronized(lock) {
        historyEntries().maxByOrNull { it.updatedAt }
    }

    fun histories(): List<History> = synchronized(lock) {
        historyEntries().sortedByDescending { it.updatedAt }
    }

    fun removeHistory(id: String) {
        synchronized(lock) {
            val entries = historyEntries()
            if (entries.removeAll { it.post.id == id }) persistHistory(entries)
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            historyCache = mutableListOf()
            try {
                HistoryJsonFiles.writeAtomically(historyFile, "[]")
            } catch (error: Exception) {
                Logx.e("EhLibrary", "clear ${historyFile.name} failed", error)
                throw error
            }
        }
    }

    private fun persistHistory(entries: List<History>) {
        val kept = entries.take(50).toMutableList()
        historyCache = kept
        val array = JSONArray()
        kept.forEach { h ->
            array.put(
                JSONObject()
                    .put("id", h.post.id)
                    .put("title", h.post.title)
                    .put("author", h.post.author)
                    .put("cover", h.post.previewUrl)
                    .put("page_url", h.post.pageUrl)
                    .put("pages", h.post.itemCount)
                    .put("page", h.page)
                    .put("total", h.total)
                    .put("updated_at", h.updatedAt),
            )
        }
        try {
            HistoryJsonFiles.writeAtomically(historyFile, array.toString())
        } catch (error: Exception) {
            Logx.e("EhLibrary", "write ${historyFile.name} failed", error)
            throw error
        }
    }

    private fun historyEntries(): MutableList<History> {
        historyCache?.let { return it }
        val loaded = if (!historyFile.exists()) {
            mutableListOf()
        } else {
            runCatching {
                val array = JSONArray(historyFile.readText())
                (0 until array.length()).mapNotNull { index ->
                    val obj = array.optJSONObject(index) ?: return@mapNotNull null
                    val id = obj.optString("id")
                    if (id.isBlank()) return@mapNotNull null
                    History(
                        post = Post(
                            site = "eh",
                            id = id,
                            title = obj.optString("title"),
                            author = obj.optString("author"),
                            previewUrl = obj.optString("cover"),
                            pageUrl = obj.optString("page_url"),
                            itemCount = obj.optInt("pages"),
                        ),
                        page = obj.optInt("page"),
                        total = obj.optInt("total"),
                        updatedAt = obj.optLong("updated_at"),
                    )
                }.toMutableList()
            }.getOrDefault(mutableListOf())
        }
        historyCache = loaded
        return loaded
    }

    fun toggle(post: Post): Boolean {
        synchronized(lock) {
            val entries = favoriteEntries()
            val existing = entries.indexOfFirst { it.id == post.id }
            if (existing >= 0) {
                entries.removeAt(existing)
                persistFavorites(entries)
                return false
            }
            entries.add(
                Entry(
                    id = post.id,
                    title = post.title,
                    author = post.author,
                    coverUrl = post.previewUrl,
                    pageUrl = post.pageUrl,
                    pages = post.itemCount,
                ),
            )
            persistFavorites(entries)
            return true
        }
    }

    private fun favoriteEntries(): MutableList<Entry> {
        favoriteCache?.let { return it }
        val loaded = read().mapNotNull { obj ->
            val id = obj.optString("id")
            if (id.isBlank()) null else Entry(
                id = id,
                title = obj.optString("title"),
                author = obj.optString("author"),
                coverUrl = obj.optString("cover"),
                pageUrl = obj.optString("page_url"),
                pages = obj.optInt("pages"),
                addedAt = obj.optLong("added_at"),
            )
        }.toMutableList()
        favoriteCache = loaded
        return loaded
    }

    private fun persistFavorites(entries: List<Entry>) {
        val kept = entries.sortedByDescending { it.addedAt }.toMutableList()
        favoriteCache = kept
        write(kept)
    }

    private fun read(): List<JSONObject> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }.onFailure { Logx.w("EhLibrary", "read ${file.name} failed", it) }
            .getOrDefault(emptyList())
    }

    private fun write(entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { e ->
            array.put(
                JSONObject()
                    .put("id", e.id)
                    .put("title", e.title)
                    .put("author", e.author)
                    .put("cover", e.coverUrl)
                    .put("page_url", e.pageUrl)
                    .put("pages", e.pages)
                    .put("added_at", e.addedAt),
            )
        }
        try {
            HistoryJsonFiles.writeAtomically(file, array.toString())
        } catch (error: Exception) {
            Logx.e("EhLibrary", "write ${file.name} failed", error)
            throw error
        }
    }
}
