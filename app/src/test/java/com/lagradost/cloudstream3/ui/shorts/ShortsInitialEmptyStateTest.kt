package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsInitialEmptyStateTest {
    @Test
    fun spinnerTimeoutDoesNotTriggerBeforeThirtySeconds() {
        assertFalse(
            ShortsFeedFlow.shouldShowInitialEmptyState(
                ShortsFeedFlow.INITIAL_EMPTY_STATE_TIMEOUT_MS - 1L,
                hasVideos = false,
            )
        )
    }

    @Test
    fun emptyStateAppearsAtTheTimeoutWhenNoVideosArrived() {
        assertTrue(
            ShortsFeedFlow.shouldShowInitialEmptyState(
                ShortsFeedFlow.INITIAL_EMPTY_STATE_TIMEOUT_MS,
                hasVideos = false,
            )
        )
    }

    @Test
    fun lateVideosKeepTheFeedOutOfTheEmptyState() {
        assertFalse(
            ShortsFeedFlow.shouldShowInitialEmptyState(
                ShortsFeedFlow.INITIAL_EMPTY_STATE_TIMEOUT_MS * 2,
                hasVideos = true,
            )
        )
    }

    @Test
    fun emptyInitialRoundTransitionsOutOfSpinnerImmediately() {
        assertFalse(ShortsFeedFlow.shouldFinishInitialLoadWithoutVideos(hasVideos = false, emptyRounds = 0))
        assertTrue(ShortsFeedFlow.shouldFinishInitialLoadWithoutVideos(hasVideos = false, emptyRounds = 1))
        assertFalse(ShortsFeedFlow.shouldFinishInitialLoadWithoutVideos(hasVideos = true, emptyRounds = 2))
    }
}
