package com.jmcomic.android.audit

import android.content.SharedPreferences
import com.jmcomic.android.core.AtomicFiles
import com.jmcomic.android.core.NetworkException
import com.jmcomic.android.core.Settings
import com.jmcomic.android.data.EhLocalStore
import com.jmcomic.android.data.HistoryJsonFiles
import com.jmcomic.android.data.HistoryWriteGate
import com.jmcomic.android.data.JmLocalStore
import com.jmcomic.android.data.LocalStoreIo
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.data.model.SiteCapabilities
import com.jmcomic.android.net.MainQueue
import com.jmcomic.android.net.OriginLocks
import com.jmcomic.android.net.TrackedCallbacks
import com.jmcomic.android.net.originOf
import com.jmcomic.android.repo.GalleryRepository
import com.jmcomic.android.site.SiteAdapter
import com.jmcomic.android.site.SiteRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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

/** Call-point level regression tests for CR-1/CR-2/CR-3/CR-4 (Task #2). */
class S2FixTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `atomicFiles concurrent writes never corrupt target or leave temp files`() {
        val target = File(tmp.root, "nested/cache/image.jpg")
        val payloads = (0 until 8).map { i -> "v$i:".repeat(1024) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val done = CountDownLatch(payloads.size)
        try {
            payloads.forEach { payload ->
                pool.submit {
                    start.await()
                    try {
                        assertTrue(AtomicFiles.writeText(target, payload))
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue("all concurrent writes must finish", done.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        val content = target.readText(Charsets.UTF_8)
        assertTrue("target must be exactly one complete payload", content in payloads)
        assertTrue("no .tmp may survive concurrent writes", leftovers(tmp.root).isEmpty())
    }

    @Test
    fun `atomicFiles streaming and bytes writes create nested parent and clear temp`() {
        val streamTarget = File(tmp.root, "a/b/c/thumb.jpg")
        assertTrue(AtomicFiles.write(streamTarget) { out -> out.write("streamed-bytes".toByteArray()) })
        assertEquals("streamed-bytes", streamTarget.readText())

        val bytesTarget = File(tmp.root, "x/y/media.bin")
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        assertTrue(AtomicFiles.writeBytes(bytesTarget, bytes))
        assertTrue(bytes.contentEquals(bytesTarget.readBytes()))
        assertTrue(leftovers(tmp.root).isEmpty())
    }

    @Test
    fun `historyJsonFiles concurrent writes keep valid JSON and unique temp names`() {
        val target = File(tmp.root, "gallery/jm_history.json")
        val payloads = (0 until 8).map { i -> """[{"album_id":"id-$i","page":$i}]""" }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val done = CountDownLatch(payloads.size)
        try {
            payloads.forEach { payload ->
                pool.submit {
                    start.await()
                    try {
                        assertTrue(HistoryJsonFiles.writeAtomically(target, payload))
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        val finalText = target.readText(Charsets.UTF_8)
        assertTrue("final content must be one complete write", finalText in payloads)
        assertEquals(1, JSONArray(finalText).length())
        assertTrue(leftovers(tmp.root).isEmpty())
    }

    @Test
    fun `localStoreIo executes blocks strictly FIFO and flush waits for all of them`() = runBlocking {
        val observed = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        LocalStoreIo.run {
            firstEntered.countDown()
            releaseFirst.await(2, TimeUnit.SECONDS)
            observed.add(0)
        }
        assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
        repeat(24) { index -> LocalStoreIo.run { observed.add(index + 1) } }
        releaseFirst.countDown()

        withTimeout(5_000) { LocalStoreIo.flush() }
        assertEquals((0..24).toList(), observed)
    }

    @Test
    fun `localStoreIo logs failing block and flush survives it`() {
        val logs = CopyOnWriteArrayList<Pair<String, String>>()
        val originalLogger = LocalStoreIo.errorLogger
        val afterFailure = CountDownLatch(1)
        try {
            LocalStoreIo.errorLogger = { tag, message, _ -> logs.add(tag to message) }
            LocalStoreIo.run { throw IllegalStateException("disk full") }
            LocalStoreIo.run { afterFailure.countDown() }
            assertTrue("flushBlocking must complete after failing block", LocalStoreIo.flushBlocking(3_000))
            assertTrue("block after failure must still run", afterFailure.await(1, TimeUnit.SECONDS))
            assertTrue("write failure must emit an observable error log", logs.any {
                it.first == "LocalStoreIo" && it.second.contains("write failed")
            })
        } finally {
            LocalStoreIo.errorLogger = originalLogger
        }
    }

    @Test
    fun `flushBlocking respects short main-thread bound and logs timeout`() {
        val logs = CopyOnWriteArrayList<Pair<String, String>>()
        val originalLogger = LocalStoreIo.errorLogger
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            LocalStoreIo.errorLogger = { tag, message, _ -> logs.add(tag to message) }
            LocalStoreIo.run {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))

            val startedAt = System.nanoTime()
            assertFalse("flushBlocking must return false when bound elapses", LocalStoreIo.flushBlocking())
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            assertTrue("bound should be ${LocalStoreIo.DEFAULT_FLUSH_TIMEOUT_MS}ms, elapsed ${elapsedMs}ms",
                elapsedMs >= LocalStoreIo.DEFAULT_FLUSH_TIMEOUT_MS - 50 && elapsedMs < 1_200)
            assertTrue("timeout must emit an observable Logx.e error", logs.any {
                it.first == "LocalStoreIo" && it.second.contains("timed out")
            })
        } finally {
            release.countDown()
            LocalStoreIo.errorLogger = originalLogger
            LocalStoreIo.flushBlocking(3_000)
        }
    }

    @Test
    fun `force save after same-key non-force write bypasses gate and waits for queued writes`() {
        val gate = HistoryWriteGate(minIntervalMs = 600L)
        val key = "42:7"
        val writes = CopyOnWriteArrayList<String>()
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        try {
            assertTrue("initial non-force page write must pass", gate.shouldWrite(key, now = 1_000L))
            LocalStoreIo.run {
                firstEntered.countDown()
                releaseFirst.await(5, TimeUnit.SECONDS)
                writes.add("page-7")
            }
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            assertFalse("same-key non-force write must be throttled", gate.shouldWrite(key, now = 1_010L))

            // Lifecycle force save on the very same page must enqueue and wait on the barrier.
            assertTrue("force save must bypass same-key throttle", gate.shouldWrite(key, now = 1_010L, force = true))
            LocalStoreIo.run { writes.add("force-7") }
            val releaser = Thread {
                Thread.sleep(80)
                releaseFirst.countDown()
            }
            releaser.start()
            assertTrue("force save must wait for previously queued writes", LocalStoreIo.flushBlocking())
            releaser.join(2_000)
            assertEquals(listOf("page-7", "force-7"), writes.toList())
            assertTrue("force must also bypass interval throttle", gate.shouldWrite("42:8", now = 1_020L, force = true))
        } finally {
            releaseFirst.countDown()
            LocalStoreIo.flushBlocking(3_000)
        }
    }

    @Test
    fun `single flight initiator cancellation does not poison waiter or map cleanup`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val settings = fakeSettings()
        val adapter = fakeAdapter { query ->
            calls.incrementAndGet()
            if (query.page == 3) {
                started.complete(Unit)
                release.await()
            }
            GalleryPage(posts = listOf(Post(site = "test", id = "page-${query.page}")), page = query.page)
        }
        val repo = GalleryRepository(SiteRegistry(listOf(adapter), settings), settings)
        val query = SearchQuery(page = 3)

        val initiator = async { repo.fetch("test", "search", query, force = true) }
        withTimeout(2_000) { started.await() }
        initiator.cancel()
        try {
            initiator.await()
            fail("initiator must observe cancellation")
        } catch (_: CancellationException) {
            // expected: only the initiating caller is cancelled
        }

        val waiter = async { repo.fetch("test", "search", query, force = true) }
        delay(80)
        release.complete(Unit)
        val page = withTimeout(3_000) { waiter.await() }
        assertEquals("waiter must reuse the shared in-flight fetch", 1, calls.get())
        assertEquals("page-3", page.posts.single().id)

        val next = repo.fetch("test", "search", SearchQuery(page = 4), force = true)
        assertEquals("page-4", next.posts.single().id)
        assertEquals("fetchInFlight entry must be removed after completion", 2, calls.get())
    }

    @Test
    fun `single flight waiter receives retryable failure rather than initiator cancellation`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val settings = fakeSettings()
        val adapter = fakeAdapter { query ->
            if (query.page == 5) {
                started.complete(Unit)
                release.await()
                throw NetworkException("upstream down")
            }
            GalleryPage(posts = listOf(Post(site = "test", id = "recovered")), page = query.page)
        }
        val repo = GalleryRepository(SiteRegistry(listOf(adapter), settings), settings)

        val initiator = async { repo.fetch("test", "search", SearchQuery(page = 5), force = true) }
        withTimeout(2_000) { started.await() }
        initiator.cancel()
        val waiter = async {
            try {
                repo.fetch("test", "search", SearchQuery(page = 5), force = true)
                null
            } catch (error: Throwable) {
                error
            }
        }
        delay(80)
        release.complete(Unit)
        val error = withTimeout(3_000) { waiter.await() }
        assertTrue("waiter must receive a non-cancellation retryable error", error is NetworkException)
        assertFalse(error is CancellationException)
        assertEquals("upstream down", error?.message)

        // Map entry is cleared, so a later call can succeed independently.
        val retry = repo.fetch("test", "search", SearchQuery(page = 6), force = true)
        assertEquals("recovered", retry.posts.single().id)
    }

    @Test
    fun `ehLocalStore ignores stale history write that would regress progress`() {
        val store = EhLocalStore(File(tmp.root, "eh_favorites.json"), File(tmp.root, "eh_history.json"))
        val post = Post(site = "eh", id = "42", title = "Album")
        store.saveHistory(post, 12, 30, updatedAt = 2_000L)
        store.saveHistory(post, 3, 30, updatedAt = 1_000L)

        val latest = store.histories().single()
        assertEquals(12, latest.page)
        assertEquals(2_000L, latest.updatedAt)
        val persisted = JSONArray(File(tmp.root, "eh_history.json").readText())
        assertEquals(12, persisted.getJSONObject(0).getInt("page"))
        assertTrue(leftovers(tmp.root).isEmpty())
    }

    @Test
    fun `jmLocalStore ignores stale progress write that would regress reading position`() {
        val store = JmLocalStore(File(tmp.root, "jm_history.json"), File(tmp.root, "jm_favorites.json"))
        val progress = { page: Int, at: Long ->
            store.recordProgress(
                albumId = "a1", title = "Title", author = "", coverUrl = "",
                chapterId = "c1", chapterName = "Ch.1", chapterIndex = 0,
                page = page, updatedAt = at,
            )
        }
        progress(25, 5_000L)
        progress(7, 3_000L)

        val latest = store.histories().single()
        assertEquals(25, latest.page)
        assertEquals(5_000L, latest.updatedAt)
        val persisted = JSONArray(File(tmp.root, "jm_history.json").readText())
        assertEquals(25, persisted.getJSONObject(0).getInt("page"))
        assertTrue(leftovers(tmp.root).isEmpty())
    }

    @Test
    fun `originLocks serializes same origin while different origins proceed concurrently`() = runBlocking {
        val locks = OriginLocks()
        val originA = originOf("HTTPS://SiteA.Example/api/list.json?page=1")
        val originB = originOf("https://siteb.example/api/list.json?page=1")
        assertEquals("https://sitea.example/", originA!!)
        assertEquals("https://siteb.example/", originB!!)
        assertNull(originOf("not a url"))

        val activeA = AtomicInteger(0)
        val activeB = AtomicInteger(0)
        var maxA = 0
        var maxB = 0
        val bothStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val firstA = async {
            locks.withLock(originA!!) {
                maxA = maxOf(maxA, activeA.incrementAndGet())
                bothStarted.complete(Unit)
                release.await()
                activeA.decrementAndGet()
                "a1"
            }
        }
        withTimeout(2_000) { bothStarted.await() }
        val firstB = async {
            locks.withLock(originB!!) {
                maxB = maxOf(maxB, activeB.incrementAndGet())
                delay(60)
                activeB.decrementAndGet()
                "b1"
            }
        }
        withTimeout(2_000) { assertEquals("b1", firstB.await()) }
        assertEquals("different origin must not be blocked by origin A", 1, maxB)

        val secondA = async {
            locks.withLock(originA!!) {
                maxA = maxOf(maxA, activeA.incrementAndGet())
                activeA.decrementAndGet()
                "a2"
            }
        }
        delay(60)
        assertFalse("same origin must remain serialized", secondA.isCompleted)
        release.complete(Unit)
        assertEquals("a1", withTimeout(2_000) { firstA.await() })
        assertEquals("a2", withTimeout(2_000) { secondA.await() })
        assertEquals(1, maxA)
        assertNotEquals(originA, originB)
    }

    @Test
    fun `trackedCallbacks removes timeout and delayed evaluate runnables on cancellation`() {
        val queued = ConcurrentHashMap<Runnable, Long>()
        val removed = java.util.Collections.synchronizedList(mutableListOf<Runnable>())
        val queue = object : MainQueue {
            override fun postDelayed(delayMs: Long, action: Runnable): Runnable {
                queued[action] = delayMs
                return action
            }

            override fun remove(action: Runnable) {
                removed.add(action)
                queued.remove(action)
            }
        }
        val callbacks = TrackedCallbacks(queue)
        callbacks.post(25_000) { }
        callbacks.post(350) { }
        assertEquals(2, callbacks.activeCount())
        assertEquals(setOf(25_000L, 350L), queued.values.toSet())

        callbacks.cancelAll()
        assertEquals(0, callbacks.activeCount())
        assertTrue(queued.isEmpty())
        assertEquals(2, removed.size)

        var executed = 0
        callbacks.post(350) { executed++ }
        val runnable = queued.keys.single()
        runnable.run()
        assertEquals(1, executed)
        assertEquals("executed callback must unregister itself", 0, callbacks.activeCount())
    }

    private fun leftovers(dir: File): List<File> =
        dir.walkTopDown().filter { it.name.endsWith(".tmp") }.toList()

    private fun fakeAdapter(
        searchBlock: suspend (SearchQuery) -> GalleryPage,
    ): SiteAdapter = object : SiteAdapter {
        override val id = "test"
        override val name = "Test"
        override val baseUrl = "https://example.com"
        override val capabilities = SiteCapabilities()
        override fun safeMode(): Boolean = true
        override suspend fun search(query: SearchQuery): GalleryPage = searchBlock(query)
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
