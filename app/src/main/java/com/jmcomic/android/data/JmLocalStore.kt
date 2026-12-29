package com.jmcomic.android.data

import android.content.Context
import com.jmcomic.android.core.Logx
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class JmHistoryEntry(
    val albumId: String,
    val title: String,
    val author: String = "",
    val coverUrl: String = "",
    val chapterId: String = "",
    val chapterName: String = "",
    val chapterIndex: Int = 0,
    val page: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class JmFavoriteEntry(
    val albumId: String,
    val title: String,
    val author: String = "",
    val coverUrl: String = "",
    val addedAt: Long = System.currentTimeMillis(),
)

/**
 * Local-only JM shelf. Kept completely separate from the JM account favourites:
 * these files live in the app's private storage and never touch the account API.
 */
class JmLocalStore(context: Context) {

    private val historyFile = File(context.filesDir, "gallery/jm_history.json")
    private val favoriteFile = File(context.filesDir, "gallery/jm_favorites.json")
    private val lock = Any()

    fun histories(): List<JmHistoryEntry> = synchronized(lock) {
        readArray(historyFile).mapNotNull { parseHistory(it) }
            .sortedByDescending { it.updatedAt }
    }

    fun favorites(): List<JmFavoriteEntry> = synchronized(lock) {
        readArray(favoriteFile).mapNotNull { parseFavorite(it) }
            .sortedByDescending { it.addedAt }
    }

    /** Record metadata without overwriting an existing reading position. */
    fun recordAlbumMetadata(albumId: String, title: String, author: String, coverUrl: String) {
        if (albumId.isBlank()) return
        synchronized(lock) {
            val list = readArray(historyFile).mapNotNull { parseHistory(it) }.toMutableList()
            val index = list.indexOfFirst { it.albumId == albumId }
            val next = if (index >= 0) {
                list[index].copy(
                    title = title.ifBlank { list[index].title },
                    author = author.ifBlank { list[index].author },
                    coverUrl = coverUrl.ifBlank { list[index].coverUrl },
                )
            } else {
                JmHistoryEntry(albumId = albumId, title = title, author = author, coverUrl = coverUrl)
            }
            if (index >= 0) list[index] = next else list.add(next)
            writeArray(historyFile, list.sortedByDescending { it.updatedAt }.take(MAX_HISTORY))
        }
    }

    fun recordProgress(
        albumId: String,
        title: String,
        author: String,
        coverUrl: String,
        chapterId: String,
        chapterName: String,
        chapterIndex: Int,
        page: Int,
    ) {
        if (albumId.isBlank() || chapterId.isBlank()) return
        synchronized(lock) {
            val list = readArray(historyFile).mapNotNull { parseHistory(it) }.toMutableList()
            val existing = list.firstOrNull { it.albumId == albumId }
            val entry = JmHistoryEntry(
                albumId = albumId,
                title = title.ifBlank { existing?.title.orEmpty() },
                author = author.ifBlank { existing?.author.orEmpty() },
                coverUrl = coverUrl.ifBlank { existing?.coverUrl.orEmpty() },
                chapterId = chapterId,
                chapterName = chapterName,
                chapterIndex = chapterIndex,
                page = page.coerceAtLeast(0),
                updatedAt = System.currentTimeMillis(),
            )
            list.removeAll { it.albumId == albumId }
            list.add(entry)
            writeArray(historyFile, list.sortedByDescending { it.updatedAt }.take(MAX_HISTORY))
        }
    }

    fun removeHistory(albumId: String) {
        synchronized(lock) {
            val list = readArray(historyFile).mapNotNull { parseHistory(it) }
                .filterNot { it.albumId == albumId }
            writeArray(historyFile, list)
        }
    }

    fun clearHistory() {
        synchronized(lock) { writeArray(historyFile, emptyList()) }
    }

    /** Merge account watch-list albums without discarding local chapter/page progress. */
    fun mergeAccountHistory(entries: List<JmHistoryEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            val list = readArray(historyFile).mapNotNull { parseHistory(it) }.toMutableList()
            entries.forEach { remote ->
                if (remote.albumId.isBlank()) return@forEach
                val index = list.indexOfFirst { it.albumId == remote.albumId }
                if (index >= 0) {
                    val local = list[index]
                    list[index] = local.copy(
                        title = remote.title.ifBlank { local.title },
                        author = remote.author.ifBlank { local.author },
                        coverUrl = remote.coverUrl.ifBlank { local.coverUrl },
                    )
                } else {
                    list.add(remote)
                }
            }
            writeArray(historyFile, list.sortedByDescending { it.updatedAt }.take(MAX_HISTORY))
        }
    }

    fun isFavorite(albumId: String): Boolean = synchronized(lock) {
        readArray(favoriteFile).mapNotNull { parseFavorite(it) }.any { it.albumId == albumId }
    }

    /** @return true when the album is now in the local favourites. */
    fun toggleFavorite(entry: JmFavoriteEntry): Boolean {
        if (entry.albumId.isBlank()) return false
        return synchronized(lock) {
            val list = readArray(favoriteFile).mapNotNull { parseFavorite(it) }.toMutableList()
            val existing = list.indexOfFirst { it.albumId == entry.albumId }
            val added = if (existing >= 0) {
                list.removeAt(existing)
                false
            } else {
                list.add(entry.copy(addedAt = System.currentTimeMillis()))
                true
            }
            writeArray(favoriteFile, list.sortedByDescending { it.addedAt })
            added
        }
    }

    fun removeFavorite(albumId: String) {
        synchronized(lock) {
            val list = readArray(favoriteFile).mapNotNull { parseFavorite(it) }
                .filterNot { it.albumId == albumId }
            writeArray(favoriteFile, list)
        }
    }

    fun clearFavorites() {
        synchronized(lock) { writeArray(favoriteFile, emptyList()) }
    }

    private fun readArray(file: File): List<JSONObject> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }.onFailure { Logx.w("JmLibrary", "read ${file.name} failed: ${it.message}") }
            .getOrDefault(emptyList())
    }

    private fun writeArray(file: File, entries: List<Any>) {
        runCatching {
            file.parentFile?.mkdirs()
            val array = JSONArray()
            entries.forEach { entry ->
                array.put(
                    when (entry) {
                        is JmHistoryEntry -> historyJson(entry)
                        is JmFavoriteEntry -> favoriteJson(entry)
                        else -> JSONObject()
                    },
                )
            }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(array.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(array.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { Logx.w("JmLibrary", "write ${file.name} failed: ${it.message}") }
    }

    private fun historyJson(entry: JmHistoryEntry) = JSONObject().apply {
        put("album_id", entry.albumId)
        put("title", entry.title)
        put("author", entry.author)
        put("cover", entry.coverUrl)
        put("chapter_id", entry.chapterId)
        put("chapter_name", entry.chapterName)
        put("chapter_index", entry.chapterIndex)
        put("page", entry.page)
        put("updated_at", entry.updatedAt)
    }

    private fun favoriteJson(entry: JmFavoriteEntry) = JSONObject().apply {
        put("album_id", entry.albumId)
        put("title", entry.title)
        put("author", entry.author)
        put("cover", entry.coverUrl)
        put("added_at", entry.addedAt)
    }

    private fun parseHistory(json: JSONObject): JmHistoryEntry? {
        val id = json.optString("album_id")
        if (id.isBlank()) return null
        return JmHistoryEntry(
            albumId = id,
            title = json.optString("title"),
            author = json.optString("author"),
            coverUrl = json.optString("cover"),
            chapterId = json.optString("chapter_id"),
            chapterName = json.optString("chapter_name"),
            chapterIndex = json.optInt("chapter_index"),
            page = json.optInt("page"),
            updatedAt = json.optLong("updated_at"),
        )
    }

    private fun parseFavorite(json: JSONObject): JmFavoriteEntry? {
        val id = json.optString("album_id")
        if (id.isBlank()) return null
        return JmFavoriteEntry(
            albumId = id,
            title = json.optString("title"),
            author = json.optString("author"),
            coverUrl = json.optString("cover"),
            addedAt = json.optLong("added_at"),
        )
    }

    companion object {
        private const val MAX_HISTORY = 200
    }
}
