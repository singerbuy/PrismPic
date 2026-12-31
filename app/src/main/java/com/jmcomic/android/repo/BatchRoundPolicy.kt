package com.jmcomic.android.repo

/**
 * Bounds the serial page-scanning loop of [GalleryRepository.fetchBatch].
 *
 * JM filters client-side, so a batch may need several API pages to fill up.
 * Previously that loop always allowed 24 serial requests; now it also stops
 * once a time budget is spent so a sparse filter cannot stall for a minute.
 */
object BatchRoundPolicy {

    const val JM_MAX_ROUNDS = 24
    const val OTHER_MAX_ROUNDS = 4
    const val JM_TIME_BUDGET_MS = 12_000L

    fun maxRounds(siteId: String): Int =
        if (siteId == "jm") JM_MAX_ROUNDS else OTHER_MAX_ROUNDS

    fun shouldStartRound(
        round: Int,
        siteId: String,
        elapsedMs: Long,
        collected: Int,
        target: Int,
        hasMore: Boolean,
    ): Boolean {
        if (round >= maxRounds(siteId)) return false
        if (collected >= target) return false
        if (!hasMore) return false
        if (siteId == "jm" && elapsedMs >= JM_TIME_BUDGET_MS) return false
        return true
    }
}
