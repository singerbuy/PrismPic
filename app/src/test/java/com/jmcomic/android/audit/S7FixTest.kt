package com.jmcomic.android.audit

import com.jmcomic.android.WarmWebViewHostLifecycle
import com.jmcomic.android.net.MainQueue
import com.jmcomic.android.net.MainThreadDispatcher
import com.jmcomic.android.net.WarmOriginPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Task #7 regression tests for TD-14~TD-19 (host lifecycle atomicity & final cleanup). */
class S7FixTest {

    @Test
    fun `td14 claim abandoned when new activity appears before main thread release`() {
        val queue = RecordingMainQueue()
        var activeRequests = false
        val releases = AtomicInteger(0)
        // Simulate onRequestsIdle firing on a background thread: claim is taken
        // immediately, but the atomic re-check + release is posted to main.
        val lifecycle = WarmWebViewHostLifecycle(
            release = { releases.incrementAndGet() },
            hasActiveRequests = { activeRequests },
            mainQueue = queue,
            isOnMainThread = { false },
        )

        lifecycle.onActivityCreated()
        activeRequests = true
        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        assertEquals("in-flight request must defer teardown", 0, releases.get())
        assertEquals("no main-thread release posted while request is active", 0, queue.pendingCount())

        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("claim must be posted to main thread, not run inline", 1, queue.pendingCount())
        assertEquals("release must not happen before main-thread re-check", 0, releases.get())

        // New Activity is created on main thread before the posted release runs.
        lifecycle.onActivityCreated()
        queue.drain()
        assertEquals("claim must be abandoned after new Activity creation", 0, releases.get())

        // A fresh real teardown after the new Activity is destroyed may release.
        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        assertEquals("new teardown must post its own claim", 1, queue.pendingCount())
        queue.drain()
        assertEquals("idle teardown must release exactly once", 1, releases.get())
        queue.drain()
        assertEquals("stale posted claim must not cause a second release", 1, releases.get())
    }

    @Test
    fun `td14 onActivityCreated atomically cancels pending teardown and idle hook cannot revive it`() {
        var activeRequests = false
        val releases = AtomicInteger(0)
        val lifecycle = WarmWebViewHostLifecycle(
            release = { releases.incrementAndGet() },
            hasActiveRequests = { activeRequests },
        )

        lifecycle.onActivityCreated()
        activeRequests = true
        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        assertEquals("in-flight request must defer release", 0, releases.get())

        lifecycle.onActivityCreated()
        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("onActivityCreated must atomically cancel pending teardown", 0, releases.get())

        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        assertEquals("subsequent real teardown must release", 1, releases.get())
        lifecycle.onRequestsIdle()
        assertEquals("repeated idle callback must not double release", 1, releases.get())
    }

    @Test
    fun `td16 config change plus finish schedules delayed recheck unless rotation recreates activity`() {
        val queue = RecordingMainQueue()
        val releases = AtomicInteger(0)
        val lifecycle = WarmWebViewHostLifecycle(
            release = { releases.incrementAndGet() },
            mainQueue = queue,
        )

        lifecycle.onActivityCreated()
        lifecycle.onActivityDestroyed(isChangingConfigurations = true)
        assertEquals("config change must not release immediately", 0, releases.get())
        assertEquals("config change must schedule one delayed recheck",
            listOf(WarmWebViewHostLifecycle.CONFIG_RECHECK_DELAY_MS), queue.pendingDelays())

        // Rotation: replacement Activity arrives before the delayed recheck.
        lifecycle.onActivityCreated()
        assertEquals("onActivityCreated must cancel the scheduled recheck", 0, queue.pendingCount())
        queue.drain()
        assertEquals("cancelled recheck must not destroy rotation WebViews", 0, releases.get())
        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        assertEquals("real teardown after rotation must release once", 1, releases.get())

        // Config change + finish: no replacement Activity appears.
        lifecycle.onActivityCreated()
        lifecycle.onActivityDestroyed(isChangingConfigurations = true)
        assertEquals("delayed recheck must be scheduled again", 1, queue.pendingCount())
        queue.drain()
        assertEquals("delayed recheck must close the config-change+finish blind spot", 2, releases.get())
    }

    @Test
    fun `td16 delayed recheck keeps teardown pending when requests are in flight`() {
        val queue = RecordingMainQueue()
        var activeRequests = true
        val releases = AtomicInteger(0)
        val lifecycle = WarmWebViewHostLifecycle(
            release = { releases.incrementAndGet() },
            hasActiveRequests = { activeRequests },
            mainQueue = queue,
        )

        lifecycle.onActivityCreated()
        lifecycle.onActivityDestroyed(isChangingConfigurations = true)
        queue.drain()
        assertEquals("in-flight request must survive config-change recheck", 0, releases.get())

        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("deferred teardown must complete when requests go idle", 1, releases.get())
    }

    @Test
    fun `td19 eviction removes apiReadyByOrigin synchronously and destroys only old instances asynchronously`() {
        val queue = RecordingMainQueue()
        val dispatcher = MainThreadDispatcher(queue)
        val readyByOrigin = ConcurrentHashMap<String, Boolean>()
        val destroyed = CopyOnWriteArrayList<String>()
        val pool = WarmOriginPool<String>(
            maxEntries = 2,
            onEvict = { origin, value ->
                readyByOrigin.remove(origin)
                dispatcher.post { destroyed.add(value) }
            },
        )

        pool.releaseLease("a")
        readyByOrigin["a"] = true
        assertEquals("a-old", pool.acquire("a") { "a-old" })
        pool.releaseLease("a")
        pool.releaseLease("b")
        assertEquals("b-old", pool.acquire("b") { "b-old" })
        pool.releaseLease("b")

        pool.clear()
        assertEquals("apiReadyByOrigin must be removed synchronously on eviction", 0, readyByOrigin.size)
        assertTrue("destroy must not run inline during release()", destroyed.isEmpty())
        assertEquals("both old WebViews must be queued for main-thread destroy", 2, queue.pendingCount())
        queue.drain()
        assertEquals("queued destroy must touch only old instances",
            setOf("a-old", "b-old"), destroyed.toSet())

        // Recreate after release: draining later queued work must not touch the new instance.
        pool.releaseLease("a")
        readyByOrigin["a"] = false
        assertEquals("a-new", pool.acquire("a") { "a-new" })
        pool.releaseLease("a")
        queue.drain()
        assertEquals("recreated instance must never be destroyed by an old queued action",
            setOf("a-old", "b-old"), destroyed.toSet())
    }

    @Test
    fun `td19 active lease cap bounds concurrent warm origins without leaking leases`() {
        val evicted = CopyOnWriteArrayList<String>()
        val pool = WarmOriginPool<String>(maxEntries = 2, maxActiveOrigins = 3) { origin, _ ->
            evicted.add(origin)
        }
        assertEquals("o1", pool.acquire("o1") { "o1" })
        assertEquals("o2", pool.acquire("o2") { "o2" })
        assertEquals("o3", pool.acquire("o3") { "o3" })
        assertEquals("three distinct origins may hold leases", 3, pool.size())
        assertEquals(3, pool.activeLeaseCount())

        val failure = runCatching { pool.acquire("o4") { "o4" } }.exceptionOrNull()
        assertTrue("fourth concurrent origin must hit the hard cap", failure is IllegalStateException)
        assertFalse("rejected origin must not be created", pool.contains("o4"))
        assertEquals("rejected acquire must not leak a lease", 3, pool.activeLeaseCount())

        pool.releaseLease("o3")
        assertEquals("o4", pool.acquire("o4") { "o4" })
        assertEquals("released o3 must be evicted as idle LRU victim", listOf("o3"), evicted)
        assertEquals("entries must stay within the active-origin cap", 3, pool.size())
        pool.releaseLease("o4")
        pool.releaseLease("o2")
        pool.releaseLease("o1")
        assertEquals(0, pool.activeLeaseCount())
    }

    @Test
    fun `td15 td17 td19 source guards keep single lease api simulation disclaimers and async teardown`() {
        val sourceRoot = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "app/src/main/java").isDirectory }
        val testRoot = File(sourceRoot, "app/src/test/java/com/jmcomic/android/audit")
        val fetcher = File(sourceRoot, "app/src/main/java/com/jmcomic/android/net/WebHtmlFetcher.kt").readText()

        assertFalse("TD-15: production WarmOriginPool must not expose getOrCreate",
            fetcher.contains("fun getOrCreate("))
        assertTrue("TD-19: active origin cap must be wired into WarmOriginPool",
            fetcher.contains("maxActiveOrigins = MAX_ACTIVE_WARM_ORIGINS"))
        assertFalse("TD-19: no inline onMain shortcut may block Activity.onDestroy",
            fetcher.contains("private fun onMain("))
        val onEvict = Regex("""onEvict\s*=\s*\{[\s\S]*?\n        \}""").find(fetcher)?.value
            ?: error("WebHtmlFetcher must define onEvict")
        assertTrue("TD-19: apiReadyByOrigin must be removed before posting destroy",
            onEvict.indexOf("apiReadyByOrigin.remove(origin)") < onEvict.indexOf("mainDispatcher.post"))

        for (name in listOf("S3FixTest.kt", "S4FixTest.kt", "S6FixTest.kt")) {
            val text = File(testRoot, name).readText()
            assertTrue("TD-17: $name must declare JVM simulation instead of real-device SQLite",
                text.contains("不是真机验证") && text.contains("sqlLike"))
        }
        val s4 = File(testRoot, "S4FixTest.kt").readText()
        assertTrue("TD-15: S4FixTest LRU assertions must use acquire/releaseLease",
            s4.contains("pool.acquire(\"a\")") && s4.contains("pool.releaseLease(\"a\")"))
    }

    /** Deferred MainQueue for deterministic assertion of synchronous vs posted cleanup. */
    private class RecordingMainQueue : MainQueue {
        private val lock = Any()
        private val pending = ArrayDeque<Pair<Long, Runnable>>()

        override fun postDelayed(delayMs: Long, action: Runnable): Runnable = synchronized(lock) {
            pending.addLast(delayMs to action)
            action
        }

        override fun remove(action: Runnable) {
            synchronized(lock) { pending.removeAll { it.second === action } }
        }

        fun drain() {
            val actions = synchronized(lock) {
                val snapshot = pending.map { it.second }
                pending.clear()
                snapshot
            }
            actions.forEach { it.run() }
        }

        fun pendingCount(): Int = synchronized(lock) { pending.size }

        fun pendingDelays(): List<Long> = synchronized(lock) { pending.map { it.first } }
    }
}
