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

    /** @param updatedAt explicit delayed-write timestamp, or negative to generate a monotonic now. */
    @JvmOverloads
    fun saveHistory(
        post: Post,
        page: Int,
        total: Int,
        updatedAt: Long = -1L,
    ) {
        synchronized(lock) {
            val existing = historyEntries().firstOrNull { it.post.id == post.id }
            val requested = if (updatedAt < 0L) monotonicUpdatedAt(clock()) else updatedAt
            // A delayed old write must never roll back a newer reading position.
            if (existing != null && requested < existing.updatedAt) return@synchronized
            val at = monotonicUpdatedAt(requested)
            val entries = historyEntries().filter { it.post.id != post.id }.toMutableList()
            entries.add(0, History(post, page.coerceAtLeast(0), total, at))
            if (persistHistory(entries)) lastUpdatedAt = at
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
            val entries = historyEntries().toMutableList()
            if (entries.removeAll { it.post.id == id }) persistHistory(entries)
        }
    }

    /** @return true only after "[]" is durable and the memory cache was cleared. */
    fun clearHistory(): Boolean = synchronized(lock) {
        // Commit the memory cache only after "[]" is durable, otherwise the
        // UI reports an empty history that resurrects after restart.
        if (persist(historyFile, "[]")) {
            historyCache = mutableListOf()
            true
        } else {
            false
        }
    }

    private fun persist(target: File, content: String): Boolean {
        val ok = try {
            writer(target, content)
        } catch (error: Exception) {
            logError("write ${target.name} failed", error)
            return false
        }
        if (!ok) logError("write ${target.name} failed: atomic writer returned false", null)
        return ok
    }

    private fun logError(message: String, error: Throwable?) {
        runCatching { errorLogger("EhLibrary", message, error) }
            .onFailure { System.err.println("JM/EhLibrary $message: $error") }
    }

    private fun persistHistory(entries: List<History>): Boolean {
        val kept = entries.take(50).toMutableList()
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
        if (!persist(historyFile, array.toString())) return false
        historyCache = kept
        return true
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
            val entries = favoriteEntries().toMutableList()
            val existing = entries.indexOfFirst { it.id == post.id }
            val added = if (existing >= 0) {
                entries.removeAt(existing)
                false
            } else {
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
                true
            }
            return if (persistFavorites(entries)) added else !added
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

    private fun persistFavorites(entries: List<Entry>): Boolean {
        val kept = entries.sortedByDescending { it.addedAt }.toMutableList()
        if (!write(kept)) return false
        favoriteCache = kept
        return true
    }

    private fun read(): List<JSONObject> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }.onFailure { Logx.w("EhLibrary", "read ${file.name} failed", it) }
            .getOrDefault(emptyList())
    }

    private fun write(entries: List<Entry>): Boolean {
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
        return persist(file, array.toString())
    }

    companion object {
        /** Injectable error log seam for tests; defaults to [Logx.e]. */
        @Volatile
        internal var errorLogger: (String, String, Throwable?) -> Unit = { tag, message, error ->
            runCatching { Logx.e(tag, message, error) }
                .onFailure { System.err.println("JM/$tag $message: $error") }
        }
    }
}
