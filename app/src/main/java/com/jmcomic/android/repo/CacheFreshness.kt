package com.jmcomic.android.repo

/** Pure cache timestamp helpers shared by memory and disk page caches. */
object CacheFreshness {

    /** Preserve the real save time when promoting a disk page into memory. */
    fun memoryTimestamp(savedAt: Long, now: Long): Long =
        savedAt.coerceIn(0L, now.coerceAtLeast(0L))

    fun isWithinTtl(ageMs: Long, ttlMs: Long): Boolean =
        ttlMs > 0 && ageMs in 0..ttlMs
}
