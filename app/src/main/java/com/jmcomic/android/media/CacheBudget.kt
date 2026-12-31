package com.jmcomic.android.media

/** Pure bitmap cache budget split (kilobytes) for [thumbCache, originalCache]. */
object CacheBudget {

    fun forDevice(maxMemoryBytes: Long): Pair<Int, Int> {
        val totalKb = (maxMemoryBytes / 1024 / 8)
            .coerceIn(32 * 1024L, 128 * 1024L)
            .toInt()
        val thumbKb = (totalKb * 0.65).toInt()
        return thumbKb to (totalKb - thumbKb)
    }
}
