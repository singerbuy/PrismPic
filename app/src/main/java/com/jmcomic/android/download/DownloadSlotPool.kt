package com.jmcomic.android.download

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Concurrency cap for download workers; avoids check-then-increment races.
 * [acquire] suspends until a slot frees up instead of polling.
 */
class DownloadSlotPool(private val limitProvider: () -> Int) {

    private val active = AtomicInteger(0)
    private val waiters = ConcurrentLinkedQueue<CompletableDeferred<Unit>>()

    fun tryAcquire(): Boolean {
        while (true) {
            val current = active.get()
            if (current >= limitProvider().coerceAtLeast(1)) return false
            if (active.compareAndSet(current, current + 1)) return true
        }
    }

    /** Suspend until a slot is acquired (cancellation-safe). */
    suspend fun acquire() {
        while (true) {
            if (tryAcquire()) return
            val waiter = CompletableDeferred<Unit>()
            waiters.add(waiter)
            // Re-check after registering to close the race with a concurrent release().
            if (tryAcquire()) {
                waiters.remove(waiter)
                return
            }
            try {
                waiter.await()
            } finally {
                waiters.remove(waiter)
            }
        }
    }

    fun release(): Int {
        val remaining = active.decrementAndGet()
        wakeOne()
        return remaining
    }

    private fun wakeOne() {
        while (true) {
            val waiter = waiters.poll() ?: return
            if (waiter.complete(Unit)) return
        }
    }

    fun active(): Int = active.get()
}
