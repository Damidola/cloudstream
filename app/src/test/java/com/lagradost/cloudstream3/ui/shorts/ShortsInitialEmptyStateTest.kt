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
}
