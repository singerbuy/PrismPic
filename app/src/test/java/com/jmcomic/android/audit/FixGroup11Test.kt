package com.jmcomic.android.audit

import com.jmcomic.android.repo.BatchRoundPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit findings #11-#13 (round 2). */
class FixGroup11Test {

    @Test
    fun `batch round policy caps rounds per site`() {
        assertEquals(24, BatchRoundPolicy.maxRounds("jm"))
        assertEquals(4, BatchRoundPolicy.maxRounds("yande"))
        assertEquals(4, BatchRoundPolicy.maxRounds("danbooru"))
    }

    @Test
    fun `batch round policy stops when target is filled or feed ends`() {
        assertTrue(BatchRoundPolicy.shouldStartRound(0, "jm", 0, 0, 40, true))
        assertTrue(BatchRoundPolicy.shouldStartRound(3, "jm", 1_000, 39, 40, true))
        assertFalse(BatchRoundPolicy.shouldStartRound(0, "jm", 0, 40, 40, true))
        assertFalse(BatchRoundPolicy.shouldStartRound(0, "jm", 0, 45, 40, true))
        assertFalse(BatchRoundPolicy.shouldStartRound(1, "jm", 1_000, 10, 40, false))
        assertFalse(BatchRoundPolicy.shouldStartRound(24, "jm", 1_000, 10, 40, true))
        assertFalse(BatchRoundPolicy.shouldStartRound(4, "yande", 1_000, 10, 40, true))
    }

    @Test
    fun `batch round policy enforces jm time budget only for jm`() {
        assertTrue(
            BatchRoundPolicy.shouldStartRound(
                round = 5,
                siteId = "jm",
                elapsedMs = BatchRoundPolicy.JM_TIME_BUDGET_MS - 1,
                collected = 10,
                target = 40,
                hasMore = true,
            ),
        )
        assertFalse(
            BatchRoundPolicy.shouldStartRound(
                round = 5,
                siteId = "jm",
                elapsedMs = BatchRoundPolicy.JM_TIME_BUDGET_MS,
                collected = 10,
                target = 40,
                hasMore = true,
            ),
        )
        assertTrue(
            BatchRoundPolicy.shouldStartRound(
                round = 1,
                siteId = "yande",
                elapsedMs = BatchRoundPolicy.JM_TIME_BUDGET_MS * 10,
                collected = 10,
                target = 40,
                hasMore = true,
            ),
        )
    }
}
