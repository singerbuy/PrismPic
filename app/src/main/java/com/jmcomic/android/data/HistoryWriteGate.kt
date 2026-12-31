package com.jmcomic.android.data

/**
 * Throttles reading-history writes during fast page swipes.
 *
 * Each write re-serialises the whole history JSON, so rapid swipes only persist
 * the first page and the lifecycle hooks (`force = true`) save the final page.
 */
class HistoryWriteGate(private val minIntervalMs: Long = 600L) {

    private var lastKey: String = ""
    private var lastAt: Long = 0L

    fun shouldWrite(
        key: String,
        now: Long = System.currentTimeMillis(),
        force: Boolean = false,
    ): Boolean {
        if (key.isBlank()) return false
        // Lifecycle force saves must bypass both the duplicate-key and interval
        // throttles so the caller always enqueues and flushes the final page.
        if (!force) {
            if (key == lastKey) return false
            if (lastAt != 0L && now - lastAt < minIntervalMs) return false
        }
        lastKey = key
        lastAt = now
        return true
    }
}
