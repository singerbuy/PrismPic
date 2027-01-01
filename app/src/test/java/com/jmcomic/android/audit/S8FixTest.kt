package com.jmcomic.android.audit

import com.jmcomic.android.WarmWebViewHostLifecycle
import com.jmcomic.android.net.MainQueue
import com.jmcomic.android.net.WarmOriginPool
import com.jmcomic.android.ui.eh.EhHistoryClearAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Task #8 convergence regression tests for TD-20~TD-23. */
class S8FixTest {

    @Test
    fun `td20 claim abandoned by new request restores teardownPending until idle`() {
        val queue = RecordingMainQueue()
        var activeRequests = false
        val releases = AtomicInteger(0)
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

        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("idle must post one main-thread claim", 1, queue.pendingCount())

        // A new fetchJson lease appears after maybeRelease cleared teardownPending.
        activeRequests = true
        queue.drain()
        assertEquals("release must be abandoned while a new request is active", 0, releases.get())

        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("restored teardownPending must post a fresh claim", 1, queue.pendingCount())
        queue.drain()
        assertEquals("in-flight requests going idle must complete the release", 1, releases.get())
        queue.drain()
        assertEquals("restored flag must not cause a second release", 1, releases.get())
    }

    @Test
    fun `td20 claim abandoned by new activity does not restore teardownPending`() {
        val queue = RecordingMainQueue()
        var activeRequests = false
        val releases = AtomicInteger(0)
        val lifecycle = WarmWebViewHostLifecycle(
            release = { releases.incrementAndGet() },
            hasActiveRequests = { activeRequests },
            mainQueue = queue,
            isOnMainThread = { false },
        )

        lifecycle.onActivityCreated()
        activeRequests = true
        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("claim must be posted to main thread", 1, queue.pendingCount())

        // New Activity takes over before the posted claim runs.
        lifecycle.onActivityCreated()
        activeRequests = true
        queue.drain()
        assertEquals("new Activity must abandon the claim", 0, releases.get())

        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("stale claim must not restore teardownPending for a live Activity", 0, queue.pendingCount())
        assertEquals("warm WebView must stay alive while the new Activity is active", 0, releases.get())

        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        queue.drain()
        assertEquals("new Activity teardown must release exactly once", 1, releases.get())
    }

    @Test
    fun `td20 config recheck claim abandoned by request also restores pending teardown`() {
        val queue = RecordingMainQueue()
        var activeRequests = false
        val releases = AtomicInteger(0)
        val lifecycle = WarmWebViewHostLifecycle(
            release = { releases.incrementAndGet() },
            hasActiveRequests = { activeRequests },
            mainQueue = queue,
        )

        lifecycle.onActivityCreated()
        lifecycle.onActivityDestroyed(isChangingConfigurations = true)
        assertEquals("config change schedules delayed recheck", 1, queue.pendingCount())

        // Request enters after onConfigChangeRecheck takes its claim.
        activeRequests = true
        queue.drain()
        assertEquals("in-flight request must block config-change recheck release", 0, releases.get())

        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("restored pending teardown must release after requests idle", 1, releases.get())
    }

    @Test
    fun `td21 waiting active-origin leases are granted in FIFO arrival order`() = runBlocking {
        val pool = WarmOriginPool<String>(maxEntries = 2, maxActiveOrigins = 2) { _, _ -> }
        pool.acquire("o1") { "o1" }
        pool.acquire("o2") { "o2" }

        val executor = Executors.newSingleThreadExecutor()
        val singleThread = executor.asCoroutineDispatcher()
        try {
            val waiters = (3..5).map { i ->
                async(singleThread) {
                    pool.withAcquireGate("o$i", 5_000L) { pool.acquire("o$i") { "o$i" } }
                        ?: error("FIFO waiter must not time out")
                }
            }
            waitUntil { pool.waitingCount() == 3 }

            pool.releaseLease("o1")
            withTimeout(2_000) { assertEquals("o3", waiters[0].await()) }
            pool.releaseLease("o3")
            withTimeout(2_000) { assertEquals("o4", waiters[1].await()) }
            pool.releaseLease("o4")
            withTimeout(2_000) { assertEquals("o5", waiters[2].await()) }
            assertEquals("all three waiters must be served", 0, pool.waitingCount())
            assertEquals("only o2 and o5 hold leases", 2, pool.activeLeaseCount())

            pool.releaseLease("o2")
            pool.releaseLease("o5")
            assertEquals("no lease may leak after draining", 0, pool.activeLeaseCount())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `td21 wait timeout degrades to null without leaking a lease or phantom waiter`() = runBlocking {
        val pool = WarmOriginPool<String>(maxEntries = 2, maxActiveOrigins = 2) { _, _ -> }
        pool.acquire("o1") { "o1" }
        pool.acquire("o2") { "o2" }

        val degraded = withTimeout(2_000) {
            pool.withAcquireGate("o3", 80L) { pool.acquire("o3") { "o3" } }
        }
        assertNull("controlled failure must return null instead of throwing", degraded)
        assertEquals("timed-out waiter must be unregistered", 0, pool.waitingCount())
        assertEquals("timeout must not leak any lease", 2, pool.activeLeaseCount())
        assertFalse("timed-out origin must not be created", pool.contains("o3"))

        pool.releaseLease("o1")
        assertEquals("released slot must be usable immediately", "o3", pool.acquire("o3") { "o3" })
        assertEquals(2, pool.activeLeaseCount())
        pool.releaseLease("o3")
        pool.releaseLease("o2")
        assertEquals(0, pool.activeLeaseCount())
    }

    @Test
    fun `td21 parent cancellation unregisters waiter and propagates without consuming a freed slot`() = runBlocking {
        val pool = WarmOriginPool<String>(maxEntries = 2, maxActiveOrigins = 2) { _, _ -> }
        pool.acquire("o1") { "o1" }
        pool.acquire("o2") { "o2" }

        val parent = Job()
        val entered = CompletableDeferred<Unit>()
        val outcomes = CopyOnWriteArrayList<String>()
        CoroutineScope(parent).launch {
            try {
                pool.withAcquireGate("o3", 5_000L) {
                    pool.acquire("o3") {
                        entered.complete(Unit)
                        "o3"
                    }
                }
                outcomes.add("returned")
            } catch (_: CancellationException) {
                outcomes.add("cancelled")
            }
        }
        waitUntil { pool.waitingCount() == 1 }
        parent.cancel()
        waitUntil { outcomes.isNotEmpty() }
        assertEquals("parent cancellation must propagate, not be swallowed as null", listOf("cancelled"), outcomes)
        assertEquals("cancelled waiter must be removed from the FIFO queue", 0, pool.waitingCount())
        assertFalse("cancelled waiter must never acquire or create its origin", entered.isCompleted)
        assertEquals("cancelled waiter must not decrement another lease", 2, pool.activeLeaseCount())

        pool.releaseLease("o1")
        assertEquals("freed slot must be available to a new caller", "o4", pool.acquire("o4") { "o4" })
        pool.releaseLease("o4")
        pool.releaseLease("o2")
        assertEquals(0, pool.activeLeaseCount())
    }

    @Test
    fun `td22 config recheck delay exceeds one second and rotation cancels pending teardown`() {
        assertTrue("TD-22: recheck delay must exceed the old 1000ms blind spot",
            WarmWebViewHostLifecycle.CONFIG_RECHECK_DELAY_MS > 1_000L)
        val queue = RecordingMainQueue()
        val releases = AtomicInteger(0)
        val lifecycle = WarmWebViewHostLifecycle(
            release = { releases.incrementAndGet() },
            mainQueue = queue,
        )

        lifecycle.onActivityCreated()
        lifecycle.onActivityDestroyed(isChangingConfigurations = true)
        assertEquals("recheck must use the raised delay",
            listOf(WarmWebViewHostLifecycle.CONFIG_RECHECK_DELAY_MS), queue.pendingDelays())

        lifecycle.onActivityCreated()
        assertEquals("replacement Activity must cancel the delayed recheck", 0, queue.pendingCount())
        queue.drain()
        assertEquals("rotation must not destroy the active WebView", 0, releases.get())

        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        queue.drain()
        assertEquals("real teardown after rotation releases once", 1, releases.get())
    }

    @Test
    fun `td23 eh history clear seam default fallback runs ioClear and failure prompt`() = runBlocking {
        val messages = CopyOnWriteArrayList<String>()
        val originalClear = EhHistoryClearAction.clear
        val originalOnFailure = EhHistoryClearAction.onFailure
        try {
            EhHistoryClearAction.clear = null
            EhHistoryClearAction.onFailure = null
            val ioCalls = AtomicInteger(0)
            EhHistoryClearAction.execute(
                ioClear = { ioCalls.incrementAndGet(); false },
                showFailure = messages::add,
            )
            assertEquals("uninjected seam must call the production IO clear", 1, ioCalls.get())
            assertEquals("failed default clear must show the failure message",
                listOf(EhHistoryClearAction.FAILURE_MESSAGE), messages)

            EhHistoryClearAction.execute(
                ioClear = { ioCalls.incrementAndGet(); true },
                showFailure = messages::add,
            )
            assertEquals("successful default clear must not add another failure message", 1, messages.size)
            assertEquals(2, ioCalls.get())
        } finally {
            EhHistoryClearAction.clear = originalClear
            EhHistoryClearAction.onFailure = originalOnFailure
        }
    }

    private suspend fun waitUntil(condition: () -> Boolean) {
        withTimeout(2_000) {
            while (!condition()) delay(10)
        }
    }

    /** Deferred MainQueue for deterministic assertion of synchronous vs posted actions. */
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
