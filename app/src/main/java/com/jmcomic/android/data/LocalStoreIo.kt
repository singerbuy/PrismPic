package com.jmcomic.android.data

import com.jmcomic.android.core.Logx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred

/**
 * Offloads local history JSON reads/writes from the UI thread in strict FIFO
 * call order. Each enqueued block chains onto the previous barrier so a slow
 * old write can never be reordered after a newer one.
 */
object LocalStoreIo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val tail = AtomicReference(CompletableDeferred<Unit>().apply { complete(Unit) })

    fun run(block: () -> Unit) {
        val barrier = CompletableDeferred<Unit>()
        val previous = tail.getAndSet(barrier)
        scope.launch {
            try {
                previous.join()
                runCatching(block).onFailure(::logFailure)
            } finally {
                barrier.complete(Unit)
            }
        }
    }

    /** Suspends until every block enqueued before this call has finished. */
    suspend fun flush() {
        tail.get().join()
    }

    /**
     * Bounded synchronous barrier for lifecycle force saves (`onStop` /
     * `onDestroyView`), where the calling thread must not proceed before the
     * final page has reached disk. Returns false if the bound elapsed.
     */
    fun flushBlocking(timeoutMs: Long = 2_000): Boolean = runBlocking {
        withTimeoutOrNull(timeoutMs) {
            flush()
            true
        } ?: false
    }

    private fun logFailure(error: Throwable) {
        runCatching { Logx.e("LocalStoreIo", "local store write failed", error) }
            .onFailure { System.err.println("JM/LocalStoreIo local store write failed: $error") }
    }
}
