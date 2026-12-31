package com.jmcomic.android.media

/**
 * Throttles disk cache trimming: scanning every cache directory every 30s
 * regardless of traffic was pure overhead. Trimming now runs only after enough
 * bytes were written or a long quiet interval has passed.
 */
object CacheTrimPolicy {

    const val MIN_INTERVAL_MS = 5 * 60_000L
    const val WRITE_THRESHOLD_BYTES = 16L * 1024 * 1024

    fun shouldTrim(nowMs: Long, lastTrimMs: Long, bytesSinceTrim: Long): Boolean {
        if (lastTrimMs <= 0L) return true
        if (bytesSinceTrim >= WRITE_THRESHOLD_BYTES) return true
        return nowMs - lastTrimMs >= MIN_INTERVAL_MS
    }
}
