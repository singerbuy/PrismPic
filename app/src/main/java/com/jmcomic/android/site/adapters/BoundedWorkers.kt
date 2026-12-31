package com.jmcomic.android.site.adapters

/** Pure worker-count calculation for bounded page resolution. */
object BoundedWorkers {

    const val MAX_PAGE_WORKERS = 4

    fun workerCount(pageCount: Int, maxWorkers: Int = MAX_PAGE_WORKERS): Int =
        (pageCount - 1).coerceAtLeast(0).coerceAtMost(maxWorkers.coerceAtLeast(1))
}
