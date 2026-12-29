package com.jmcomic.android.data

import android.content.Context
import com.jmcomic.android.data.model.Post
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Local E-Hentai favourites; entries can still be synced to EH later. */
class EhLocalStore(context: Context) {
    private val file = File(context.filesDir, "gallery/eh_favorites.json")
    private val historyFile = File(context.filesDir, "gallery/eh_history.json")
    private val lock = Any()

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
        read().mapNotNull { obj ->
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
        }.sortedByDescending { it.addedAt }
    }

    fun isFavorite(id: String): Boolean = list().any { it.id == id }

    data class History(
        val post: Post,
        val page: Int,
        val total: Int,
        val updatedAt: Long,
    )

    fun saveHistory(post: Post, page: Int, total: Int) {
        synchronized(lock) {
            val entries = historyList().filter { it.post.id != post.id }.toMutableList()
            entries.add(0, History(post, page.coerceAtLeast(0), total, System.currentTimeMillis()))
            writeHistory(entries)
        }
    }

    fun lastHistory(): History? = historyList().maxByOrNull { it.updatedAt }

    fun histories(): List<History> = historyList().sortedByDescending { it.updatedAt }

    fun removeHistory(id: String) {
        synchronized(lock) {
            writeHistory(historyList().filter { it.post.id != id })
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            historyFile.delete()
        }
    }

    private fun writeHistory(entries: List<History>) {
        val array = JSONArray()
        entries.take(50).forEach { h ->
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
        historyFile.parentFile?.mkdirs()
        historyFile.writeText(array.toString())
    }

    private fun historyList(): List<History> {
        if (!historyFile.exists()) return emptyList()
        return runCatching {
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
            }
        }.getOrDefault(emptyList())
    }

    fun toggle(post: Post): Boolean {
        synchronized(lock) {
            val entries = list().toMutableList()
            val existing = entries.indexOfFirst { it.id == post.id }
            if (existing >= 0) {
                entries.removeAt(existing)
                write(entries)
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
            write(entries)
            return true
        }
    }

    private fun read(): List<JSONObject> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }.getOrDefault(emptyList())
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
                    .put("added_at", System.currentTimeMillis()),
            )
        }
        file.parentFile?.mkdirs()
        file.writeText(array.toString())
    }
}
