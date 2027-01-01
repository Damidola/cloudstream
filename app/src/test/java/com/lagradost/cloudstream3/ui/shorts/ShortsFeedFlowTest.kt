package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lagradost.cloudstream3.utils.PlusSettings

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
    fun sourcePriorityDefaultsToThreeWithoutChangingItsRange() {
        assertEquals(3, PlusSettings.DEFAULT_FEED_WEIGHT)
        assertTrue(PlusSettings.DEFAULT_FEED_WEIGHT in 1..10)
    }

    @Test
    fun aCurrentPlayerIsRecoveredAfterTenSecondsOfActiveBufferingOnly() {
        fun shouldRecover(
            isPlaying: Boolean = true,
            isResumed: Boolean = true,
            hasPlayer: Boolean = true,
            isBuffering: Boolean = true,
            stalledForMs: Long,
        ) = ShortsFeedFlow.shouldRecoverPlayerStall(
            isPlaying, isResumed, hasPlayer, isBuffering, stalledForMs
        )

        assertFalse(shouldRecover(stalledForMs = ShortsFeedFlow.PLAYER_STALL_RECOVERY_MS - 1))
        assertTrue(shouldRecover(stalledForMs = ShortsFeedFlow.PLAYER_STALL_RECOVERY_MS))
        assertFalse(shouldRecover(isPlaying = false, stalledForMs = 30_000L))
        assertFalse(shouldRecover(isResumed = false, stalledForMs = 30_000L))
        assertFalse(shouldRecover(hasPlayer = false, stalledForMs = 30_000L))
        assertFalse(shouldRecover(isBuffering = false, stalledForMs = 30_000L))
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
        assertTrue(ShortsFeedFlow.nearEnd(position = 5, size = 10))
        assertFalse(ShortsFeedFlow.nearEnd(position = 3, size = 10))
        assertTrue(ShortsFeedFlow.prefetchAheadWindow(isLowRam = true) < ShortsFeedFlow.prefetchAheadWindow(isLowRam = false))
        assertTrue(ShortsFeedFlow.parallelCardChecks(isNative = false, isLowRam = false) >= 3)
        assertTrue(ShortsFeedFlow.preparedPlayersBudget(isLowRam = true) == 1)
        assertTrue(ShortsFeedFlow.preloadStartWindow(isLowRam = false) >= 3)
    }

    @Test
    fun prefersFastSourcesOnlyWhenBufferIsLow() {
        assertTrue(ShortsFeedFlow.preferFastSources(0))
        assertTrue(ShortsFeedFlow.preferFastSources(ShortsFeedFlow.STARVING_AHEAD))
        assertFalse(ShortsFeedFlow.preferFastSources(ShortsFeedFlow.STARVING_AHEAD + 1))
        assertFalse(ShortsFeedFlow.preferFastSources(12))
    }

    @Test
    fun purgeFromRemovesUpcomingBlockedItemsImmediatelyAndKeepsHistory() {
        data class Item(val id: String, val tags: List<String>)
        val queue = listOf(
            Item("v0-past-blocked", listOf("#Big_Ass")),
            Item("v1-current-ok", listOf("#Amateur")),
            Item("v2-upcoming-blocked", listOf("#Big_Ass")),
            Item("v3-upcoming-ok", listOf("#Stockings")),
            Item("v4-upcoming-blocked", listOf("#big-ass")),
        )
        val blocked = setOf(ShortsTagEngine.normalizeKey("Big Ass"))
        val res = ShortsFeedFlow.purgeFrom(queue, currentPosition = 1) {
            ShortsTagEngine.isBlocked(it.id, it.tags, blocked)
        }
        assertFalse(res.removedCurrent)
        assertEquals(listOf("v0-past-blocked", "v1-current-ok", "v3-upcoming-ok"), res.kept.map { it.id })
        assertEquals(listOf("v2-upcoming-blocked", "v4-upcoming-blocked"), res.removed.map { it.id })

        // Also flags removedCurrent when the currently playing video matches the newly blocked tag
        val resCurrent = ShortsFeedFlow.purgeFrom(queue, currentPosition = 2) {
            ShortsTagEngine.isBlocked(it.id, it.tags, blocked)
        }
        assertTrue(resCurrent.removedCurrent)
        assertEquals(listOf("v0-past-blocked", "v1-current-ok", "v3-upcoming-ok"), resCurrent.kept.map { it.id })
    }

}
