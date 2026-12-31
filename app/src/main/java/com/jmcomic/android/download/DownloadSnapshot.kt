package com.jmcomic.android.download

/**
 * Incremental snapshot helpers for [DownloadManager].
 *
 * Progress ticks arrive many times per second per running job; re-sorting the
 * whole job map on every tick was O(n log n) per callback. These helpers keep
 * the published list sorted by `createdAt` descending and only touch the
 * changed job (O(n) worst case, no allocation when nothing changed).
 */
object DownloadSnapshot {

    fun sorted(jobs: Collection<DownloadJob>): List<DownloadJob> =
        jobs.sortedByDescending { it.createdAt }

    /**
     * Replace or insert [job] into the already sorted [current] list.
     * Returns the same instance when nothing changed so callers can skip emits.
     */
    fun upsert(current: List<DownloadJob>, job: DownloadJob): List<DownloadJob> {
        val index = current.indexOfFirst { it.id == job.id }
        if (index < 0) {
            val out = ArrayList<DownloadJob>(current.size + 1)
            var inserted = false
            for (item in current) {
                if (!inserted && job.createdAt > item.createdAt) {
                    out.add(job)
                    inserted = true
                }
                out.add(item)
            }
            if (!inserted) out.add(job)
            return out
        }
        val old = current[index]
        if (old.createdAt == job.createdAt) {
            if (old == job) return current
            val out = ArrayList<DownloadJob>(current.size)
            out.addAll(current)
            out[index] = job
            return out
        }
        // Retry resets createdAt, so the job moves to the front of the list.
        val removed = ArrayList<DownloadJob>(current.size)
        for (i in current.indices) {
            if (i != index) removed.add(current[i])
        }
        return upsert(removed, job)
    }

    fun remove(current: List<DownloadJob>, id: String): List<DownloadJob> =
        if (current.none { it.id == id }) current else current.filterNot { it.id == id }
}

/** Decides whether a job state change should publish a new snapshot. */
object DownloadEmitPolicy {

    const val PROGRESS_MIN_INTERVAL_MS = 200L

    fun shouldEmit(
        previousStatus: DownloadStatus,
        nextStatus: DownloadStatus,
        elapsedMs: Long,
        minIntervalMs: Long = PROGRESS_MIN_INTERVAL_MS,
    ): Boolean {
        // Status transitions (queued -> running -> terminal) always publish.
        if (previousStatus != nextStatus) return true
        // Non-running updates (e.g. queued metadata) are rare; publish them.
        if (nextStatus != DownloadStatus.RUNNING) return true
        return elapsedMs >= minIntervalMs
    }
}
