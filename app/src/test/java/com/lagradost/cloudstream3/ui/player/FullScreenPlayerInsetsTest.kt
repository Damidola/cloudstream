package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class FullScreenPlayerInsetsTest {
    @Test
    fun normalBarsAreInsetCleanly() {
        assertEquals(
            120 to 160,
            FullScreenPlayer.computeVideoInsets(
                parentHeight = 2400,
                isLocked = false,
                topBarBottom = 120,
                bottomBarHeight = 160
            )
        )
    }

    @Test
    fun matchParentTopHolderDoesNotCollapseVideoSurface() {
        // Regression test: player_top_holder has layout_height="match_parent", so its bottom == parentHeight
        assertEquals(
            0 to 160,
            FullScreenPlayer.computeVideoInsets(
                parentHeight = 2400,
                isLocked = false,
                topBarBottom = 2400,
                bottomBarHeight = 160
            )
        )
    }

    @Test
    fun lockedModeClearsAllInsets() {
        assertEquals(
            0 to 0,
            FullScreenPlayer.computeVideoInsets(
                parentHeight = 2400,
                isLocked = true,
                topBarBottom = 120,
                bottomBarHeight = 160
            )
        )
    }

    @Test
    fun landscapeVideoFillsTheWholeScreen() {
        // Landscape phone (~1080px tall): bars overlay the video, so a 16:9 video is never shrunk into a centered box
        assertEquals(
            0 to 0,
            FullScreenPlayer.computeVideoInsets(
                parentHeight = 1080,
                isLocked = false,
                topBarBottom = 156,
                bottomBarHeight = 252,
                isLandscape = true
            )
        )
    }

    fun portraitHorizontalVideoKeepsBarsClear() {
        assertEquals(
            156 to 252,
            FullScreenPlayer.computeVideoInsets(
                parentHeight = 2400,
                isLocked = false,
                topBarBottom = 156,
                bottomBarHeight = 252,
                isLandscape = false
            )
        )
    }

    @Test
    fun zeroOrInvalidParentHeightReturnsZero() {
        assertEquals(
            0 to 0,
            FullScreenPlayer.computeVideoInsets(
                parentHeight = 0,
                isLocked = false,
                topBarBottom = 120,
                bottomBarHeight = 160
            )
        )
    }
}
