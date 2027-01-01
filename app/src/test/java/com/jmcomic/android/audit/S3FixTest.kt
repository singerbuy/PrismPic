package com.jmcomic.android.audit

import android.content.SharedPreferences
import com.jmcomic.android.core.Settings
import com.jmcomic.android.data.EhLocalStore
import com.jmcomic.android.data.JmFavoriteEntry
import com.jmcomic.android.data.JmLocalStore
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.download.MediaLikePattern
import com.jmcomic.android.download.MediaStorePathMatcher
import com.jmcomic.android.net.GlobMatcher
import com.jmcomic.android.site.SiteAdapter
import com.jmcomic.android.site.SiteRegistry
import com.jmcomic.android.site.adapters.JmDomainManager
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Regression tests for Task #3 CR-6 (disk/memory consistency) and CR-7 (atomic state, LIKE escaping). */
class S3FixTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `ehLocalStore failed disk writes keep memory consistent and clearHistory never falsely empties`() {
        val historyFile = File(tmp.root, "eh_history.json")
        val favoriteFile = File(tmp.root, "eh_favorites.json")
        val store = EhLocalStore(favoriteFile, historyFile)
        val logs = CopyOnWriteArrayList<Triple<String, String, Throwable?>>()
        val post = Post(site = "eh", id = "42", title = "Album")
        val originalWriter = store.writer
        val originalLogger = EhLocalStore.errorLogger
        try {
            EhLocalStore.errorLogger = { tag, message, error -> logs.add(Triple(tag, message, error)) }
            store.saveHistory(post, 7, 30, updatedAt = 1_000L)
            assertEquals(1, store.histories().size)
            assertEquals(1, JSONArray(historyFile.readText()).length())

            store.writer = { _, _ -> false }
            store.saveHistory(post, 19, 30, updatedAt = 2_000L)
            assertEquals("failed write must not advance memory cache", 7, store.histories().single().page)
            assertEquals("disk must still hold the last successful write", 7,
                JSONArray(historyFile.readText()).getJSONObject(0).getInt("page"))

            assertFalse("clearHistory must report write failure", store.clearHistory())
            assertEquals("clearHistory failure must not report empty history", 1, store.histories().size)
            assertEquals("failed clear must not overwrite disk with []", 1,
                JSONArray(historyFile.readText()).length())
            assertTrue("write failures must emit observable error logs", logs.size >= 2)
            assertTrue(logs.all { it.first == "EhLibrary" && it.second.contains("write ") })

            store.writer = { _, _ -> throw IllegalStateException("disk full") }
            assertFalse("thrown write failure must be reported as false", store.clearHistory())
            assertEquals(1, store.histories().size)
            assertTrue("thrown write failure must also be logged",
                logs.any { it.third?.message?.contains("disk full") == true })
            assertTrue("all write failures must emit observable error logs", logs.size >= 3)

            store.writer = originalWriter
            assertTrue("successful clearHistory must report true", store.clearHistory())
            assertTrue(store.histories().isEmpty())
            assertEquals("[]", historyFile.readText())
        } finally {
            store.writer = originalWriter
            EhLocalStore.errorLogger = originalLogger
        }
    }

    @Test
    fun `jmLocalStore failed disk writes keep memory and favorites consistent`() {
        val historyFile = File(tmp.root, "jm_history.json")
        val favoriteFile = File(tmp.root, "jm_favorites.json")
        val store = JmLocalStore(historyFile, favoriteFile)
        val logs = CopyOnWriteArrayList<Pair<String, String>>()
        val originalWriter = store.writer
        val originalLogger = JmLocalStore.errorLogger
        try {
            JmLocalStore.errorLogger = { tag, message, _ -> logs.add(tag to message) }
            store.recordProgress(
                albumId = "a1", title = "Title", author = "", coverUrl = "",
                chapterId = "c1", chapterName = "Ch.1", chapterIndex = 0,
                page = 11, updatedAt = 1_000L,
            )
            assertEquals(1, JSONArray(historyFile.readText()).length())

            store.writer = { _, _ -> false }
            store.recordProgress(
                albumId = "a1", title = "Title", author = "", coverUrl = "",
                chapterId = "c1", chapterName = "Ch.1", chapterIndex = 0,
                page = 29, updatedAt = 2_000L,
            )
            assertEquals("failed write must not advance memory progress", 11, store.histories().single().page)
            assertEquals("disk must still hold the last successful progress", 11,
                JSONArray(historyFile.readText()).getJSONObject(0).getInt("page"))

            assertFalse("clearHistory must report write failure", store.clearHistory())
            assertEquals("failed clearHistory must not report empty history", 1, store.histories().size)
            assertEquals("disk must still hold history", 1, JSONArray(historyFile.readText()).length())

            store.writer = originalWriter
            val favorite = JmFavoriteEntry(albumId = "a1", title = "Title")
            assertTrue("initial favorite toggle succeeds", store.toggleFavorite(favorite))
            store.writer = { _, _ -> false }
            assertFalse("clearFavorites must report write failure", store.clearFavorites())
            assertTrue("failed favorite removal must report persisted (unchanged) state",
                store.toggleFavorite(favorite))
            assertTrue("favorite cache must stay unchanged", store.isFavorite("a1"))
            assertEquals("favorite disk must stay unchanged", 1, JSONArray(favoriteFile.readText()).length())
            assertTrue("write failures must emit observable error logs", logs.isNotEmpty())
            assertTrue(logs.all { it.first == "JmLibrary" && it.second.contains("write ") })

            store.writer = originalWriter
            assertTrue("successful clearHistory must report true", store.clearHistory())
            assertTrue("successful clearFavorites must report true", store.clearFavorites())
            assertTrue(store.histories().isEmpty())
            assertFalse(store.isFavorite("a1"))
        } finally {
            store.writer = originalWriter
            JmLocalStore.errorLogger = originalLogger
        }
    }

    @Test
    fun `hostCache publishes raw and parsed hosts as one atomic snapshot`() {
        val fallback = JmDomainManager.API_CANDIDATES
        val cache = JmDomainManager.HostCache()
        val raws = (0 until 6).map { i -> (0..i).joinToString(",") { "h$it.example" } }
        val torn = AtomicBoolean(false)
        val start = CountDownLatch(1)
        val done = CountDownLatch(4)
        val threads = (0 until 4).map { worker ->
            Thread {
                try {
                    start.await()
                    if (worker % 2 == 0) {
                        repeat(600) { i ->
                            JmDomainManager.cached(cache, raws[i % raws.size], fallback)
                        }
                    } else {
                        repeat(600) {
                            val snap = cache.snapshot
                            if (snap.raw != null &&
                                snap.parsed != JmDomainManager.parseHosts(snap.raw!!, fallback)
                            ) {
                                torn.set(true)
                            }
                        }
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        assertTrue("concurrent host cache work must finish", done.await(10, TimeUnit.SECONDS))
        threads.forEach { it.join(1_000) }
        assertFalse("raw and parsed must never be observed as a torn pair", torn.get())

        val finalRaw = "a.example, b.example"
        assertEquals(listOf("a.example", "b.example"), JmDomainManager.cached(cache, finalRaw, fallback))
        assertEquals(JmDomainManager.HostSnapshot(finalRaw, listOf("a.example", "b.example")), cache.snapshot)
    }

    @Test
    fun `siteRegistry publishes adapters and id index as one atomic snapshot`() {
        val settings = fakeSettings()
        val adapters = (0 until 3).map { index -> fakeAdapter("site-$index") }
        val registry = SiteRegistry(listOf(adapters[0]), settings)
        val torn = AtomicBoolean(false)
        val start = CountDownLatch(1)
        val done = CountDownLatch(4)
        val threads = (0 until 4).map { worker ->
            Thread {
                try {
                    start.await()
                    if (worker % 2 == 0) {
                        repeat(400) { i ->
                            registry.publishAdapters(listOf(adapters[i % adapters.size]))
                        }
                    } else {
                        repeat(400) {
                            // One volatile read per observation: adapters and id index
                            // must describe the exact same published snapshot.
                            val snap = registry.snapshot()
                            if (snap.byId.size != snap.adapters.size ||
                                snap.adapters.any { snap.byId[it.id] !== it }
                            ) {
                                torn.set(true)
                            }
                        }
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        assertTrue("concurrent registry work must finish", done.await(10, TimeUnit.SECONDS))
        threads.forEach { it.join(1_000) }
        assertFalse("adapters and id index must never be observed torn", torn.get())

        registry.publishAdapters(adapters)
        assertEquals(3, registry.sites().size)
        adapters.forEach { assertSame(it, registry.get(it.id)) }
    }

    @Test
    fun `globMatcher evicts single entries and never clears concurrent compilations`() {
        val patterns = (0 until 8).map { "host-$it-*.example" }
        val matcher = GlobMatcher(maxEntries = 8)
        patterns.forEach { assertTrue(matcher.matches(it, "host-${patterns.indexOf(it)}-1.example")) }
        assertEquals("capacity eviction must keep maxEntries distinct compilations", 8, matcher.size())
        patterns.forEachIndexed { index, pattern ->
            assertTrue("compiled pattern $index must survive eviction", matcher.matches(pattern, "host-$index-9.example"))
        }

        val hot = "hot-*.example"
        val start = CountDownLatch(1)
        val done = CountDownLatch(12)
        val pool = Executors.newFixedThreadPool(12)
        try {
            repeat(12) { worker ->
                pool.submit {
                    try {
                        start.await()
                        if (worker == 0) {
                            repeat(400) { assertTrue(matcher.matches(hot, "hot-1.example")) }
                        } else {
                            repeat(400) { index ->
                                matcher.matches("burst-$worker-$index.example", "burst-$worker-$index.example")
                            }
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue("concurrent compile/eviction must finish", done.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertTrue("size must stay bounded", matcher.size() <= 8)
        assertTrue("hot pattern must remain in cache (LRU retention, not recompilation)", matcher.contains(hot))
        assertTrue("hot pattern must remain compiled", matcher.matches(hot, "hot-2.example"))
    }

    @Test
    fun `mediaPublisher LIKE prefix escapes wildcard characters while exact matcher still holds`() {
        val escape = MediaLikePattern.ESCAPE.single()
        assertTrue("selection must declare ESCAPE clause", MediaLikePattern.SELECTION.contains("ESCAPE '\\'"))

        val underscore = "Pictures/JMComic/artist_a"
        assertFalse("underscore in directory must not match a different letter",
            sqlLike(MediaLikePattern.prefix(underscore), "Pictures/JMComic/artistXa/001.jpg", escape))
        assertTrue("underscore in directory must match its own subtree",
            sqlLike(MediaLikePattern.prefix(underscore), "$underscore/001.jpg", escape))

        val percent = "Pictures/JMComic/100%_art"
        assertFalse("percent in directory must not act as wildcard",
            sqlLike(MediaLikePattern.prefix(percent), "Pictures/JMComic/100XYZ_art/001.jpg", escape))
        assertTrue("percent in directory must match its own subtree",
            sqlLike(MediaLikePattern.prefix(percent), "$percent/002.jpg", escape))

        val backslash = "Pictures/JMComic/a\\b"
        assertFalse("backslash must be escaped before wildcard characters",
            sqlLike(MediaLikePattern.prefix(backslash), "Pictures/JMComic/aXXb/001.jpg", escape))
        assertTrue("escaped prefix matches literal subtree",
            sqlLike(MediaLikePattern.prefix(backslash), "$backslash/003.jpg", escape))

        val escapedMetachars = "Pictures/JMComic/a\\%_b"
        assertFalse("literal backslash + % + _ must not widen to arbitrary chars",
            sqlLike(MediaLikePattern.prefix(escapedMetachars), "Pictures/JMComic/aZZZb/001.jpg", escape))
        assertTrue("literal backslash + % + _ must match its own subtree",
            sqlLike(MediaLikePattern.prefix(escapedMetachars), "$escapedMetachars/004.jpg", escape))

        // TD-17 / CR-6-04 模拟假设：本用例 sqlLike 为 JVM 自实现的极简
        // LIKE ... ESCAPE '\' 模拟器，以 Char.equals(ignoreCase=true) 近似 SQLite
        // LIKE 默认 ASCII 大小写不敏感（COLLATE NOCASE 的 ASCII 子集）；精确兜底
        // MediaStorePathMatcher 保持大小写敏感，避免误用/误删大小写变体路径。
        // 偏差：不覆盖 Unicode 大小写折叠、SQLite 执行计划/索引/ESCAPE 解析细节、
        // 真机 ContentResolver/MediaStore 查询与路径规范化；本用例不是真机验证，
        // 禁止宣称真机已验证（统一声明见 6-qa-report.md §5.1）。
        assertTrue("SQLite-like ASCII case-insensitive LIKE accepts case variant in JVM simulation",
            sqlLike(MediaLikePattern.prefix(underscore), "PICTURES/JMCOMIC/ARTIST_A/009.jpg", escape, ignoreCase = true))
        assertFalse("exact fallback rejects case-variant stored path conservatively",
            MediaStorePathMatcher.matches(underscore, "Pictures/JMComic/Artist_A/"))

        assertTrue("exact fallback still accepts equal relative path",
            MediaStorePathMatcher.matches(underscore, "$underscore/"))
        assertFalse("exact fallback still rejects unrelated stored path",
            MediaStorePathMatcher.matches(underscore, "Pictures/JMComic/artistXa/"))
    }

    /** Minimal SQL LIKE with ESCAPE semantics for verifying escaped prefix arguments. */
    private fun sqlLike(pattern: String, value: String, escape: Char, ignoreCase: Boolean = false): Boolean {
        data class Token(val ch: Char, val wildcard: Boolean)
        val tokens = ArrayList<Token>(pattern.length)
        var index = 0
        while (index < pattern.length) {
            if (pattern[index] == escape && index + 1 < pattern.length) {
                tokens.add(Token(pattern[index + 1], wildcard = false))
                index += 2
            } else {
                val ch = pattern[index]
                tokens.add(Token(ch, wildcard = ch == '%' || ch == '_'))
                index++
            }
        }
        var prev = BooleanArray(value.length + 1).also { it[0] = true }
        for (token in tokens) {
            val next = BooleanArray(value.length + 1)
            if (token.wildcard && token.ch == '%') {
                next[0] = prev[0]
                for (j in 1..value.length) next[j] = prev[j] || next[j - 1]
            } else {
                for (j in 1..value.length) {
                    val matches = if (token.wildcard && token.ch == '_') true
                    else if (ignoreCase) token.ch.equals(value[j - 1], ignoreCase = true)
                    else token.ch == value[j - 1]
                    if (prev[j - 1] && matches) next[j] = true
                }
            }
            prev = next
        }
        return prev[value.length]
    }

    private fun fakeAdapter(id: String): SiteAdapter = object : SiteAdapter {
        override val id = id
        override val name = id
        override val baseUrl = "https://$id.example"
        override val capabilities = SiteCapabilities()
        override fun safeMode(): Boolean = true
        override suspend fun search(query: com.jmcomic.android.data.model.SearchQuery):
            com.jmcomic.android.data.model.GalleryPage =
            com.jmcomic.android.data.model.GalleryPage()
    }

    private fun fakeSettings(): Settings {
        val values = ConcurrentHashMap<String, Any?>()
        val editorHandler = InvocationHandler { proxy, method, args ->
            when (method.name) {
                "putString", "putInt", "putBoolean", "putLong", "putFloat", "putStringSet" -> {
                    values[args!![0] as String] = args[1]
                    proxy
                }
                "remove" -> { values.remove(args!![0] as String); proxy }
                "clear" -> { values.clear(); proxy }
                "apply" -> Unit
                "commit" -> true
                else -> defaultValue(method.returnType)
            }
        }
        val editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
            editorHandler,
        )
        val prefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> (values[args!![0] as String] as? String) ?: args[1] as? String
                "getInt" -> (values[args!![0] as String] as? Int) ?: args[1] as Int
                "getLong" -> (values[args!![0] as String] as? Long) ?: args[1] as Long
                "getBoolean" -> (values[args!![0] as String] as? Boolean) ?: args[1] as Boolean
                "getFloat" -> (values[args!![0] as String] as? Float) ?: args[1] as Float
                "contains" -> values.containsKey(args!![0] as String)
                "edit" -> editor
                "getAll" -> HashMap(values)
                else -> defaultValue(method.returnType)
            }
        }
        return Settings(prefs as SharedPreferences)
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        else -> null
    }
}
