package com.lagradost.cloudstream3.ui.shorts

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsStillFrameTest {
    private fun holds(
        isSeeking: Boolean = false,
        isCurrent: Boolean = true,
        isResumed: Boolean = true,
        wantsPlay: Boolean = false,
        hasFrame: Boolean = true,
        posterVisible: Boolean = true,
    ) = ShortsStillFrame.holds(isSeeking, isCurrent, isResumed, wantsPlay, hasFrame, posterVisible)

    @Test
    fun pausedVideoKeepsItsStillFrame() {
        assertTrue(holds(wantsPlay = false))
    }

    @Test
    fun unpausingNeverKeepsTheStillFrame() {
        // The tap sets isStopped/isWaiting to false, so the video wants to play again
        assertFalse(holds(wantsPlay = true))
    }

    @Test
    fun lookingForAPlaceNeverKeepsTheStillFrame() {
        assertFalse(holds(isSeeking = true, wantsPlay = false))
        assertFalse(holds(isSeeking = true, wantsPlay = true))
    }

    @Test
    fun withoutAStillOrPosterNothingIsKept() {
        assertFalse(holds(hasFrame = false))
        assertFalse(holds(posterVisible = false))
    }

    @Test
    fun leavingTheTabKeepsTheStillUntilItIsBackAndPlaying() {
        assertTrue(holds(isResumed = false, wantsPlay = true))
        assertFalse(holds(isResumed = true, wantsPlay = true))
    }

    @Test
    fun pauseUnpauseSequence() {
        var stopped = false
        // playing
        assertFalse(holds(wantsPlay = !stopped))
        // tap: pause
        stopped = !stopped
        assertTrue(holds(wantsPlay = !stopped))
        // tap: unpause, the still must go at once
        stopped = !stopped
        assertFalse(holds(wantsPlay = !stopped))
    }

    @Test
    fun keptStillNeverMakesTheVideoViewUntouchable() {
        // Only a VISIBLE view gets touch events; INVISIBLE/GONE would swallow the unpause tap
        assertEquals(View.VISIBLE, ShortsStillFrame.VIDEO_VISIBILITY_WHILE_HELD)
        assertEquals(0f, ShortsStillFrame.videoAlpha(holdsStill = true))
        assertEquals(1f, ShortsStillFrame.videoAlpha(holdsStill = false))
    }
}
