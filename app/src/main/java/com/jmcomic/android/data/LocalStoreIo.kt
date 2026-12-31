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
    /** Main-thread bound for lifecycle force saves; short enough to avoid ANR. */
    const val DEFAULT_FLUSH_TIMEOUT_MS: Long = 500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val tail = AtomicReference(CompletableDeferred<Unit>().apply { complete(Unit) })

    /** Injectable log seam for tests; defaults to [Logx.e] with a stderr fallback. */
    @Volatile
    internal var errorLogger: (String, String, Throwable?) -> Unit = { tag, message, error ->
        runCatching { Logx.e(tag, message, error) }
            .onFailure { System.err.println("JM/$tag $message: $error") }
    }

    fun run(block: () -> Unit) {
        val barrier = CompletableDeferred<Unit>()
        val previous = tail.getAndSet(barrier)
        scope.launch {
            try {
                previous.join()
                runCatching(block).onFailure { logError("local store write failed", it) }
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
     * final page has reached disk. Returns false and logs an observable error
     * if the bound elapsed.
     */
    fun flushBlocking(timeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS): Boolean = runBlocking {
        val flushed = withTimeoutOrNull(timeoutMs) {
            flush()
            true
        } ?: false
        if (!flushed) {
            logError(
                "local store flush timed out after ${timeoutMs}ms",
                IllegalStateException("local store flush timed out"),
            )
        }
        flushed
    }

    private fun logError(message: String, error: Throwable?) {
        runCatching { errorLogger("LocalStoreIo", message, error) }
            .onFailure { System.err.println("JM/LocalStoreIo $message: $error") }
    }
}
