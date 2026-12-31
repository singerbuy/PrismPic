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
    private var lastUpdatedAt = 0L

    /** Injectable atomic writer (only accessed while holding [lock]) for write-failure tests. */
    @Volatile
    internal var writer: (File, String) -> Boolean = { target, content ->
        HistoryJsonFiles.writeAtomically(target, content)
    }

    /** Injectable wall clock for monotonic-timestamp tests; defaults to system time. */
    @Volatile
    internal var clock: () -> Long = { System.currentTimeMillis() }

    /** Never move a newly written timestamp backwards on system clock rollback. */
    private fun monotonicUpdatedAt(candidate: Long): Long =
        maxOf(candidate, lastUpdatedAt + 1, historyEntries().maxOfOrNull { it.updatedAt } ?: 0L)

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
            val list = historyEntries().toMutableList()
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

    /** @param updatedAt explicit delayed-write timestamp, or negative to generate a monotonic now. */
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
        updatedAt: Long = -1L,
    ) {
        if (albumId.isBlank() || chapterId.isBlank()) return
        synchronized(lock) {
            val list = historyEntries().toMutableList()
            val existing = list.firstOrNull { it.albumId == albumId }
            val requested = if (updatedAt < 0L) monotonicUpdatedAt(clock()) else updatedAt
            // A delayed old write must never roll back a newer reading position.
            if (existing != null && requested < existing.updatedAt) return@synchronized
            val at = monotonicUpdatedAt(requested)
            val entry = JmHistoryEntry(
                albumId = albumId,
                title = title.ifBlank { existing?.title.orEmpty() },
                author = author.ifBlank { existing?.author.orEmpty() },
                coverUrl = coverUrl.ifBlank { existing?.coverUrl.orEmpty() },
                chapterId = chapterId,
                chapterName = chapterName,
                chapterIndex = chapterIndex,
                page = page.coerceAtLeast(0),
                updatedAt = at,
            )
            list.removeAll { it.albumId == albumId }
            list.add(entry)
            if (persistHistory(list)) lastUpdatedAt = at
        }
    }

    fun removeHistory(albumId: String) {
        synchronized(lock) {
            val list = historyEntries().toMutableList()
            if (list.removeAll { it.albumId == albumId }) persistHistory(list)
        }
    }

    /** @return true only after "[]" is durable and the memory cache was cleared. */
    fun clearHistory(): Boolean = synchronized(lock) {
        // Commit the memory cache only after "[]" is durable, otherwise the
        // UI reports an empty history that resurrects after restart.
        if (writeArray(historyFile, emptyList())) {
            historyCache = mutableListOf()
            true
        } else {
            false
        }
    }

    /** Merge account watch-list albums without discarding local chapter/page progress. */
    fun mergeAccountHistory(entries: List<JmHistoryEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            val list = historyEntries().toMutableList()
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
            val list = favoriteEntries().toMutableList()
            val existing = list.indexOfFirst { it.albumId == entry.albumId }
            val added = if (existing >= 0) {
                list.removeAt(existing)
                false
            } else {
                list.add(entry.copy(addedAt = System.currentTimeMillis()))
                true
            }
            if (persistFavorites(list)) added else !added
        }
    }

    fun removeFavorite(albumId: String) {
        synchronized(lock) {
            val list = favoriteEntries().toMutableList()
            if (list.removeAll { it.albumId == albumId }) persistFavorites(list)
        }
    }

    /** @return true only after "[]" is durable and the memory cache was cleared. */
    fun clearFavorites(): Boolean = synchronized(lock) {
        if (writeArray(favoriteFile, emptyList())) {
            favoriteCache = mutableListOf()
            true
        } else {
            false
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

    private fun persistHistory(list: List<JmHistoryEntry>): Boolean {
        val trimmed = list.sortedByDescending { it.updatedAt }.take(MAX_HISTORY).toMutableList()
        if (!writeArray(historyFile, trimmed)) return false
        historyCache = trimmed
        return true
    }

    private fun persistFavorites(list: List<JmFavoriteEntry>): Boolean {
        val sorted = list.sortedByDescending { it.addedAt }.toMutableList()
        if (!writeArray(favoriteFile, sorted)) return false
        favoriteCache = sorted
        return true
    }

    private fun readArray(file: File): List<JSONObject> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }.onFailure { Logx.w("JmLibrary", "read ${file.name} failed: ${it.message}") }
            .getOrDefault(emptyList())
    }

    private fun writeArray(file: File, entries: List<Any>): Boolean {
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
        val ok = try {
            writer(file, array.toString())
        } catch (error: Exception) {
            logError("write ${file.name} failed", error)
            return false
        }
        if (!ok) logError("write ${file.name} failed: atomic writer returned false", null)
        return ok
    }

    private fun logError(message: String, error: Throwable?) {
        runCatching { errorLogger("JmLibrary", message, error) }
            .onFailure { System.err.println("JM/JmLibrary $message: $error") }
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

        /** Injectable error log seam for tests; defaults to [Logx.e]. */
        @Volatile
        internal var errorLogger: (String, String, Throwable?) -> Unit = { tag, message, error ->
            runCatching { Logx.e(tag, message, error) }
                .onFailure { System.err.println("JM/$tag $message: $error") }
        }
    }
}
