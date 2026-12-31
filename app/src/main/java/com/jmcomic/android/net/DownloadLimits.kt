package com.jmcomic.android.net

/** Hard limits for streamed downloads (separate from in-memory API bodies). */
object DownloadLimits {

    /** Ceiling for a single downloaded file (4 GiB). */
    const val MAX_DOWNLOAD_BYTES = 4L * 1024 * 1024 * 1024

    fun exceedsLimit(written: Long, limit: Long = MAX_DOWNLOAD_BYTES): Boolean =
        limit > 0 && written > limit
}
