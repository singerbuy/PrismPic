package com.jmcomic.android.site.adapters

/** Bounded concurrency and rate limit for JM tag hydration requests. */
object HydratePolicy {
    const val MAX_CONCURRENCY = 5
    const val RATE_INTERVAL_SEC = 0.15

    fun activeRequests(missingCount: Int): Int =
        missingCount.coerceAtLeast(0).coerceAtMost(MAX_CONCURRENCY)
}
