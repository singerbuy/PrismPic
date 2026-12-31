package com.jmcomic.android.download

/** Pure decision helper for stopping the foreground download service. */
object DownloadServicePolicy {

    /** Stop only after re-checking live state post-delay; a new job may have arrived. */
    fun shouldStopAfterIdleDelay(activeCount: Int, pendingCount: Int): Boolean =
        activeCount == 0 && pendingCount == 0
}
