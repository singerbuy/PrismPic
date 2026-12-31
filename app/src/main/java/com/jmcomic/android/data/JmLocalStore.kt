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
 *
 * Entries are cached in memory after the first read so progress updates do not
 * re-parse the JSON file on every write, and writes go through
 * [HistoryJsonFiles.writeAtomically] so a crash cannot truncate the shelf.
 */
class JmLocalStore internal constructor(
    private val historyFile: File,
    private val favoriteFile: File,
) {
    constructor(context: Context) : this(
        File(context.filesDir, "gallery/jm_history.json"),
        File(context.filesDir, "gallery/jm_favorites.json"),
    )

    private val lock = Any()
    private var historyCache: MutableList<JmHistoryEntry>? = null
    private var favoriteCache: MutableList<JmFavoriteEntry>? = null

    fun histories(): List<JmHistoryEntry> = synchronized(lock) {
        historyEntries().sortedByDescending { it.updatedAt }
    }

    fun favorites(): List<JmFavoriteEntry> = synchronized(lock) {
        favoriteEntries().sortedByDescending { it.addedAt }
    }

    /** Record metadata without overwriting an existing reading position. */
    fun recordAlbumMetadata(albumId: String, title: String, author: String, coverUrl: String) {
        if (albumId.isBlank()) return
        synchronized(lock) {
            val list = historyEntries()
            val index = list.indexOfFirst { it.albumId == albumId }
            if (index >= 0) {
                val current = list[index]
                val next = current.copy(
                    title = title.ifBlank { current.title },
                    author = author.ifBlank { current.author },
                    coverUrl = coverUrl.ifBlank { current.coverUrl },
                )
                if (next != current) {
                    list[index] = next
                    persistHistory(list)
                }
            } else {
                list.add(JmHistoryEntry(albumId = albumId, title = title, author = author, coverUrl = coverUrl))
                persistHistory(list)
            }
        }
    }

    @JvmOverloads
    fun recordProgress(
        albumId: String,
        title: String,
        author: String,
        coverUrl: String,
        chapterId: String,
        chapterName: String,
        chapterIndex: Int,
        page: Int,
        updatedAt: Long = System.currentTimeMillis(),
    ) {
        if (albumId.isBlank() || chapterId.isBlank()) return
        synchronized(lock) {
            val list = historyEntries()
            val existing = list.firstOrNull { it.albumId == albumId }
            // A delayed old write must never roll back a newer reading position.
            if (existing != null && updatedAt < existing.updatedAt) return@synchronized
            val entry = JmHistoryEntry(
                albumId = albumId,
                title = title.ifBlank { existing?.title.orEmpty() },
                author = author.ifBlank { existing?.author.orEmpty() },
                coverUrl = coverUrl.ifBlank { existing?.coverUrl.orEmpty() },
                chapterId = chapterId,
                chapterName = chapterName,
                chapterIndex = chapterIndex,
                page = page.coerceAtLeast(0),
                updatedAt = maxOf(updatedAt, existing?.updatedAt ?: 0L),
            )
            list.removeAll { it.albumId == albumId }
            list.add(entry)
            persistHistory(list)
        }
    }

    fun removeHistory(albumId: String) {
        synchronized(lock) {
            val list = historyEntries()
            if (list.removeAll { it.albumId == albumId }) persistHistory(list)
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            historyCache = mutableListOf()
            writeArray(historyFile, emptyList())
        }
    }

    /** Merge account watch-list albums without discarding local chapter/page progress. */
    fun mergeAccountHistory(entries: List<JmHistoryEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            val list = historyEntries()
            var changed = false
            entries.forEach { remote ->
                if (remote.albumId.isBlank()) return@forEach
                val index = list.indexOfFirst { it.albumId == remote.albumId }
                if (index >= 0) {
                    val local = list[index]
                    val next = local.copy(
                        title = remote.title.ifBlank { local.title },
                        author = remote.author.ifBlank { local.author },
                        coverUrl = remote.coverUrl.ifBlank { local.coverUrl },
                    )
                    if (next != local) {
                        list[index] = next
                        changed = true
                    }
                } else {
                    list.add(remote)
                    changed = true
                }
            }
            if (changed) persistHistory(list)
        }
    }

    fun isFavorite(albumId: String): Boolean = synchronized(lock) {
        favoriteEntries().any { it.albumId == albumId }
    }

    /** @return true when the album is now in the local favourites. */
    fun toggleFavorite(entry: JmFavoriteEntry): Boolean {
        if (entry.albumId.isBlank()) return false
        return synchronized(lock) {
            val list = favoriteEntries()
            val existing = list.indexOfFirst { it.albumId == entry.albumId }
            val added = if (existing >= 0) {
                list.removeAt(existing)
                false
            } else {
                list.add(entry.copy(addedAt = System.currentTimeMillis()))
                true
            }
            persistFavorites(list)
            added
        }
    }

    fun removeFavorite(albumId: String) {
        synchronized(lock) {
            val list = favoriteEntries()
            if (list.removeAll { it.albumId == albumId }) persistFavorites(list)
        }
    }

    fun clearFavorites() {
        synchronized(lock) {
            favoriteCache = mutableListOf()
            writeArray(favoriteFile, emptyList())
        }
    }

    private fun historyEntries(): MutableList<JmHistoryEntry> {
        historyCache?.let { return it }
        val loaded = readArray(historyFile).mapNotNull { parseHistory(it) }.toMutableList()
        historyCache = loaded
        return loaded
    }

    private fun favoriteEntries(): MutableList<JmFavoriteEntry> {
        favoriteCache?.let { return it }
        val loaded = readArray(favoriteFile).mapNotNull { parseFavorite(it) }.toMutableList()
        favoriteCache = loaded
        return loaded
    }

    private fun persistHistory(list: List<JmHistoryEntry>) {
        val trimmed = list.sortedByDescending { it.updatedAt }.take(MAX_HISTORY).toMutableList()
        historyCache = trimmed
        writeArray(historyFile, trimmed)
    }

    private fun persistFavorites(list: List<JmFavoriteEntry>) {
        val sorted = list.sortedByDescending { it.addedAt }.toMutableList()
        favoriteCache = sorted
        writeArray(favoriteFile, sorted)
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
            HistoryJsonFiles.writeAtomically(file, array.toString())
        }.onFailure { Logx.w("JmLibrary", "write ${file.name} failed: ${it.message}", it) }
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
