package com.jmcomic.android.audit

import com.jmcomic.android.core.Settings
import com.jmcomic.android.data.EhLocalStore
import com.jmcomic.android.data.JmLocalStore
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.download.MediaLikePattern
import com.jmcomic.android.download.MediaStorePathMatcher
import com.jmcomic.android.net.GlobMatcher
import com.jmcomic.android.net.MainQueue
import com.jmcomic.android.net.OriginLocks
import com.jmcomic.android.net.TrackedCallbacks
import com.jmcomic.android.net.WarmOriginPool
import com.jmcomic.android.net.originOf
import com.jmcomic.android.site.SiteAdapter
import com.jmcomic.android.site.SiteRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Task #4 regression tests for TD-1~TD-8 (remaining technical debt clearance). */
class S4FixTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `originOf includes non-default ports and omits RFC 6454 default ports`() {
        assertEquals("https://a.example:8443/", originOf("HTTPS://A.Example:8443/api/list.json?page=1"))
        assertEquals("http://a.example:8080/", originOf("http://a.example:8080/api"))
        assertEquals("https://a.example/", originOf("https://a.example:443/api/list.json"))
        assertEquals("http://a.example/", originOf("http://a.example:80/api"))
        assertEquals("https://a.example/", originOf("https://a.example/api"))
        assertNull(originOf("not a url"))
    }

    @Test
    fun `originLocks isolates same host on different ports`() = runBlocking {
        val locks = OriginLocks()
        val portA = originOf("https://a.example:8443/api")!!
        val portB = originOf("https://a.example:8444/api")!!
        assertFalse("port must change the origin lock key", portA == portB)

        val startedA = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val first = async {
            locks.withLock(portA) {
                startedA.complete(Unit)
                releaseA.await()
                "a"
            }
        }
        withTimeout(2_000) { startedA.await() }
        val otherPort = async {
            locks.withLock(portB) {
                delay(30)
                "b"
            }
        }
        assertEquals("different ports must not serialize", "b", withTimeout(2_000) { otherPort.await() })
        assertFalse("same port must remain serialized", first.isCompleted)
        releaseA.complete(Unit)
        assertEquals("a", withTimeout(2_000) { first.await() })
    }

    @Test
    fun `warmOriginPool evicts least recently used origin and release destroys all warm entries`() {
        val evicted = CopyOnWriteArrayList<Pair<String, String>>()
        val pool = WarmOriginPool<String>(2) { origin, value -> evicted.add(origin to value) }
        assertEquals("a1", pool.getOrCreate("a") { "a1" })
        assertEquals("b1", pool.getOrCreate("b") { "b1" })
        pool.touch("a")
        assertEquals("c1", pool.getOrCreate("c") { "c1" })

        assertEquals("least recently used origin must be evicted", listOf("b" to "b1"), evicted)
        assertTrue("recently used origin must stay", pool.contains("a"))
        assertTrue("newly created origin must stay", pool.contains("c"))
        assertFalse("evicted origin must be gone", pool.contains("b"))
        assertEquals(2, pool.size())

        pool.clear()
        assertEquals("release must evict every remaining warm entry", 3, evicted.size)
        assertTrue(evicted.containsAll(listOf("a" to "a1", "c" to "c1")))
        assertEquals(0, pool.size())
    }

    @Test
    fun `trackedCallbacks postDelayed and cancelAll share one lock and leave no residue`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val postDone = CountDownLatch(1)
        val cancelDone = CountDownLatch(1)
        val removed = CopyOnWriteArrayList<Runnable>()
        val blockingQueue = object : MainQueue {
            override fun postDelayed(delayMs: Long, action: Runnable): Runnable {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                return action
            }

            override fun remove(action: Runnable) {
                removed.add(action)
            }
        }
        val callbacks = TrackedCallbacks(blockingQueue)
        val poster = Thread { callbacks.post(25_000) { }; postDone.countDown() }
        poster.start()
        assertTrue("postDelayed must be entered", entered.await(5, TimeUnit.SECONDS))
        val canceller = Thread { callbacks.cancelAll(); cancelDone.countDown() }
        canceller.start()
        assertFalse("cancelAll must wait for postDelayed under the same lock", cancelDone.await(80, TimeUnit.MILLISECONDS))
        release.countDown()
        assertTrue("post must finish", postDone.await(5, TimeUnit.SECONDS))
        assertTrue("cancelAll must finish", cancelDone.await(5, TimeUnit.SECONDS))
        poster.join(1_000)
        canceller.join(1_000)
        assertEquals("scheduled runnable must be removed after cancellation", 1, removed.size)
        assertEquals("cancelled fetch must hold no callbacks", 0, callbacks.activeCount())

        val syncQueue = object : MainQueue {
            override fun postDelayed(delayMs: Long, action: Runnable): Runnable {
                action.run()
                return action
            }
            override fun remove(action: Runnable) = Unit
        }
        var runs = 0
        val syncCallbacks = TrackedCallbacks(syncQueue)
        syncCallbacks.post(0) { runs++ }
        assertEquals("synchronous queue must execute once", 1, runs)
        assertEquals("synchronous execution must unregister itself", 0, syncCallbacks.activeCount())
        syncCallbacks.cancelAll()
        syncCallbacks.post(0) { runs++ }
        assertEquals("post after cancelAll must start a fresh generation", 2, runs)
        assertEquals("fresh synchronous callback must also unregister itself", 0, syncCallbacks.activeCount())
    }

    @Test
    fun `ehLocalStore clock rollback keeps updatedAt monotonic and accepts new progress`() {
        val historyFile = File(tmp.root, "eh_history.json")
        val store = EhLocalStore(File(tmp.root, "eh_favorites.json"), historyFile)
        val post = Post(site = "eh", id = "42", title = "Album")
        store.clock = { 10_000L }
        store.saveHistory(post, 3, 20)
        val first = store.histories().single()
        assertEquals(10_000L, first.updatedAt)

        store.clock = { 2_000L }
        store.saveHistory(post, 4, 20)
        val second = store.histories().single()
        assertEquals("legitimate progress after clock rollback must not be rejected", 4, second.page)
        assertTrue("updatedAt must stay monotonic", second.updatedAt > first.updatedAt)
        assertEquals("disk must hold the monotonic timestamp",
            second.updatedAt, JSONArray(historyFile.readText()).getJSONObject(0).getLong("updated_at"))

        store.saveHistory(post, 1, 20, updatedAt = 3_000L)
        assertEquals("delayed old explicit write must still be rejected", 4, store.histories().single().page)
    }

    @Test
    fun `jmLocalStore clock rollback keeps updatedAt monotonic and accepts new progress`() {
        val historyFile = File(tmp.root, "jm_history.json")
        val store = JmLocalStore(historyFile, File(tmp.root, "jm_favorites.json"))
        fun progress(page: Int, updatedAt: Long = -1L) = store.recordProgress(
            albumId = "a1", title = "Title", author = "", coverUrl = "",
            chapterId = "c1", chapterName = "Ch.1", chapterIndex = 0,
            page = page, updatedAt = updatedAt,
        )
        store.clock = { 10_000L }
        progress(8)
        val first = store.histories().single()
        assertEquals(10_000L, first.updatedAt)

        store.clock = { 1_500L }
        progress(9)
        val second = store.histories().single()
        assertEquals("legitimate progress after clock rollback must not be rejected", 9, second.page)
        assertTrue("updatedAt must stay monotonic", second.updatedAt > first.updatedAt)
        assertEquals("disk must hold the monotonic timestamp",
            second.updatedAt, JSONArray(historyFile.readText()).getJSONObject(0).getLong("updated_at"))

        progress(2, updatedAt = 3_000L)
        assertEquals("delayed old explicit write must still be rejected", 9, store.histories().single().page)
    }

    @Test
    fun `clear methods report failures as false and UI clear entry checks the result`() {
        val eh = EhLocalStore(File(tmp.root, "eh_favorites.json"), File(tmp.root, "eh_history.json"))
        val jm = JmLocalStore(File(tmp.root, "jm_history.json"), File(tmp.root, "jm_favorites.json"))
        val ehWriter = eh.writer
        val jmWriter = jm.writer
        try {
            eh.saveHistory(Post(site = "eh", id = "42", title = "Album"), 7, 30, updatedAt = 1_000L)
            jm.recordProgress(
                albumId = "a1", title = "Title", author = "", coverUrl = "",
                chapterId = "c1", chapterName = "Ch.1", chapterIndex = 0,
                page = 11, updatedAt = 1_000L,
            )
            assertTrue(jm.toggleFavorite(com.jmcomic.android.data.JmFavoriteEntry(albumId = "a1", title = "Title")))

            eh.writer = { _, _ -> false }
            jm.writer = { _, _ -> throw IllegalStateException("disk full") }
            assertFalse("EhLocalStore.clearHistory must report false on writer false", eh.clearHistory())
            assertFalse("JmLocalStore.clearHistory must report false on thrown write", jm.clearHistory())
            assertFalse("JmLocalStore.clearFavorites must report false on thrown write", jm.clearFavorites())

            eh.writer = ehWriter
            jm.writer = jmWriter
            assertTrue(eh.clearHistory())
            assertTrue(jm.clearHistory())
            assertTrue(jm.clearFavorites())
        } finally {
            eh.writer = ehWriter
            jm.writer = jmWriter
        }

        // 变更提示：新增/重构 UI 清空入口时，同步更新 UI_CLEAR_ENTRY_WHITELIST；
        // 断言仅校验结构化接线（IO 结果消费 + 失败提示），不依赖具体变量名或全库字面量扫描。
        val sourceRoot = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "app/src/main/java").isDirectory }
        val mainRoot = File(sourceRoot, "app/src/main/java")
        val mainSources = mainRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }.toList()
        val clearCallSites = mainSources.flatMap { file ->
            val relative = file.relativeTo(mainRoot).invariantSeparatorsPath
            file.readLines().mapIndexedNotNull { index, line ->
                if (line.contains(".clearHistory(") || line.contains(".clearFavorites(")) {
                    relative to index + 1
                } else {
                    null
                }
            }
        }
        assertEquals("UI clear entry whitelist must match actual call sites",
            UI_CLEAR_ENTRY_WHITELIST, clearCallSites.map { it.first }.toSet())
        val historyActivity = mainSources.single {
            it.relativeTo(mainRoot).invariantSeparatorsPath == "com/jmcomic/android/ui/eh/EhHistoryActivity.kt"
        }.readText()
        val confirmClear = Regex("""private fun confirmClear\(\)[\s\S]*?\n    \}""")
            .find(historyActivity)?.value
            ?: error("whitelisted UI clear entry must define confirmClear()")
        val resultName = Regex(
            """val\s+(\w+)\s*=\s*withContext\(Dispatchers\.IO\)\s*\{\s*container\.ehLocal\.clearHistory\(\)\s*\}"""
        ).find(confirmClear)?.groupValues?.get(1)
            ?: error("confirmClear() must consume clearHistory() Boolean result on IO dispatcher")
        assertTrue("UI must show explicit failure feedback when clear returns false",
            Regex("""if\s*\(\s*!\s*${Regex.escape(resultName)}\s*\)\s*\{[\s\S]*?Toast\.makeText""")
                .containsMatchIn(confirmClear))
    }

    @Test
    fun `siteRegistry require reads one snapshot for lookup and default fallback`() {
        val settings = fakeSettings()
        val first = fakeAdapter("first")
        val second = fakeAdapter("second")
        val registry = SiteRegistry(listOf(first), settings)
        val snapA = SiteRegistry.Snapshot(listOf(first), mapOf(first.id to first))
        val snapB = SiteRegistry.Snapshot(listOf(second), mapOf(second.id to second))

        val reads = AtomicInteger(0)
        val result = registry.requireUsing({
            if (reads.incrementAndGet() == 1) snapA else snapB
        }, "missing")
        assertSame("fallback must come from the same snapshot as the lookup", first, result)
        assertEquals("require must read snapshot exactly once", 1, reads.get())

        assertSame("known id must still resolve from current snapshot", second,
            registry.requireUsing({ snapB }, "second"))
        registry.publishAdapters(listOf(second))
        assertSame("public require delegates to single-snapshot resolution", second, registry.require("missing"))
    }

    @Test
    fun `globMatcher LRU keeps hot pattern cached under high churn`() {
        val matcher = GlobMatcher(maxEntries = 4)
        val cold = "cold-*.example"
        val hot = "hot-*.example"
        matcher.matches(cold, "cold-1.example")
        matcher.matches("mid-*.example", "mid-1.example")
        assertTrue(matcher.matches(hot, "hot-1.example"))
        assertTrue("hot must be cached", matcher.contains(hot))

        repeat(30) { index ->
            assertTrue("hot must stay hot", matcher.matches(hot, "hot-$index.example"))
            matcher.matches("burst-$index.example", "burst-$index.example")
        }
        assertTrue("hot entry must survive LRU eviction in cache", matcher.contains(hot))
        assertFalse("cold entry must be evicted first", matcher.contains(cold))
        assertEquals("capacity must stay bounded", 4, matcher.size())
    }

    @Test
    fun `mediaLikePattern handles backslash percent underscore and ASCII case boundaries`() {
        val escape = MediaLikePattern.ESCAPE.single()
        assertTrue("ESCAPE clause must be declared", MediaLikePattern.SELECTION.contains("ESCAPE '\\'"))
        val tricky = "Pictures/JMComic/x\\%_y"
        val pattern = MediaLikePattern.prefix(tricky)
        assertTrue("literal prefix must match exact subtree", sqlLike(pattern, "$tricky/001.jpg", escape))
        assertFalse("literal backslash must not escape a wildcard into broad match",
            sqlLike(pattern, "Pictures/JMComic/x%ZZy/001.jpg", escape))
        assertFalse("escaped percent must not act as wildcard",
            sqlLike(pattern, "Pictures/JMComic/x\\ABC_y/001.jpg", escape))
        assertFalse("escaped underscore must not act as single-char wildcard",
            sqlLike(pattern, "Pictures/JMComic/x\\%Zy/001.jpg", escape))
        assertTrue("SQLite ASCII case-insensitive LIKE accepts mixed-case path",
            sqlLike(pattern, "PICTURES/JMCOMIC/X\\%_Y/002.jpg", escape, ignoreCase = true))
        assertFalse("exact fallback stays conservative on case variants",
            MediaStorePathMatcher.matches(tricky, "PICTURES/JMCOMIC/X\\%_Y/"))
        assertTrue("exact fallback accepts equal path",
            MediaStorePathMatcher.matches(tricky, "$tricky/"))
    }

    private fun sqlLike(pattern: String, value: String, escape: Char, ignoreCase: Boolean = false): Boolean {
        data class Token(val ch: Char, val wildcard: Boolean)
        val tokens = ArrayList<Token>(pattern.length)
        var i = 0
        while (i < pattern.length) {
            if (pattern[i] == escape && i + 1 < pattern.length) {
                tokens.add(Token(pattern[i + 1], wildcard = false))
                i += 2
            } else {
                val ch = pattern[i]
                tokens.add(Token(ch, wildcard = ch == '%' || ch == '_'))
                i++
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
                    val match = if (token.wildcard && token.ch == '_') true
                    else if (ignoreCase) token.ch.equals(value[j - 1], ignoreCase = true)
                    else token.ch == value[j - 1]
                    if (prev[j - 1] && match) next[j] = true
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
            com.jmcomic.android.data.model.GalleryPage = com.jmcomic.android.data.model.GalleryPage()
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
            android.content.SharedPreferences.Editor::class.java.classLoader,
            arrayOf(android.content.SharedPreferences.Editor::class.java),
            editorHandler,
        )
        val prefs = Proxy.newProxyInstance(
            android.content.SharedPreferences::class.java.classLoader,
            arrayOf(android.content.SharedPreferences::class.java),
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
        return Settings(prefs as android.content.SharedPreferences)
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        else -> null
    }

    companion object {
        /** 变更提示：新增或迁移 UI 清空入口时同步更新此白名单，勿放宽失败提示约束。 */
        val UI_CLEAR_ENTRY_WHITELIST = setOf("com/jmcomic/android/ui/eh/EhHistoryActivity.kt")
    }
}
