package com.jmcomic.android.media

/**
 * Guard for reading cached media bytes from disk. Cached originals can grow
 * arbitrarily large (long strips, lossless PNGs), so an unbounded readBytes()
 * risks an OutOfMemoryError. Oversized entries are dropped and re-fetched
 * through the bounded network path instead.
 */
object MediaReadPolicy {
    const val MAX_DISK_BYTES: Long = 64L * 1024 * 1024
    const val MIN_VALID_BYTES: Long = 8L

    /** True when a cached file is worth reading into memory as-is. */
    fun shouldReadDisk(size: Long): Boolean = size > MIN_VALID_BYTES && size <= MAX_DISK_BYTES

    /** True when a cached file exceeds the in-memory read budget. */
    fun shouldDropOversized(size: Long): Boolean = size > MAX_DISK_BYTES
}
