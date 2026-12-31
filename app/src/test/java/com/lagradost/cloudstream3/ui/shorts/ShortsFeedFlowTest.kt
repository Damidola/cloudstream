package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsFeedFlowTest {
    @Test
    fun deepPrefetchStartsWhileManyVideosAreStillAhead() {
        assertTrue(ShortsFeedFlow.PREFETCH_AHEAD >= 10)
        assertTrue(ShortsFeedFlow.isHungry(11))
        assertTrue(ShortsFeedFlow.isHungry(0))
        assertFalse(ShortsFeedFlow.isHungry(ShortsFeedFlow.PREFETCH_AHEAD))
    }

    @Test
    fun tagPriorityIsKeptWhileTheBufferIsDeep() {
        assertFalse(ShortsFeedFlow.relaxTags(ahead = 10, emptyRounds = 0))
        assertFalse(ShortsTagEngine.shouldAllowNonMatching(1, hasPinned = true))
        assertFalse(ShortsTagEngine.shouldAllowNonMatching(1, hasPinned = false))
        assertTrue(ShortsTagEngine.shouldAllowNonMatching(12, hasPinned = true))
        assertTrue(ShortsTagEngine.shouldAllowNonMatching(8, hasPinned = false))
    }

    @Test
    fun antiStarvationLetsNonMatchingVideosThroughWhenSourcesDryUp() {
        // Buffer low
        assertTrue(ShortsFeedFlow.relaxTags(ahead = 4, emptyRounds = 0))
        assertTrue(ShortsFeedFlow.relaxTags(ahead = 0, emptyRounds = 0))
        // Rounds keep coming back empty
        assertTrue(ShortsFeedFlow.relaxTags(ahead = 9, emptyRounds = 2))
        // Relaxed: every non-matching (not blocked) video may be shown, so the feed still delivers
        for (slot in 1..12) {
            assertTrue(ShortsTagEngine.shouldAllowNonMatching(slot, hasPinned = true, relaxed = true))
            assertTrue(ShortsTagEngine.shouldAllowNonMatching(slot, hasPinned = false, relaxed = true))
        }
        // Blocked tags stay blocked even when relaxed
        assertTrue(ShortsTagEngine.isBlocked("Bdsm clip", emptyList(), setOf("bdsm")))
    }

    @Test
    fun perSourceTimeoutIsTenSeconds() {
        assertEquals(10_000L, ShortsFeedFlow.SOURCE_TIMEOUT_MS)
    }

    @Test
    fun slowSourcesCoolDownButComeBack() {
        assertEquals(45_000L, ShortsFeedFlow.cooldownMs(1, 45_000L))
        assertEquals(ShortsFeedFlow.MAX_COOLDOWN_MS, ShortsFeedFlow.cooldownMs(5, 45_000L))
    }

    @Test
    fun emptyRoundsRetryQuicklyNearTheBottom() {
        assertTrue(ShortsFeedFlow.emptyWaitMs(ahead = 0, emptyRounds = 1) <= 500L)
        assertTrue(ShortsFeedFlow.emptyWaitMs(ahead = 8, emptyRounds = 1) < 10_000L)
        assertTrue(ShortsFeedFlow.nearEnd(position = 9, size = 10))
        assertTrue(ShortsFeedFlow.nearEnd(position = 8, size = 10))
        assertFalse(ShortsFeedFlow.nearEnd(position = 3, size = 10))
    }
}
