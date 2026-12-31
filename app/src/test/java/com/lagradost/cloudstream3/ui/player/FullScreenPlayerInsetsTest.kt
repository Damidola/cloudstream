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
    fun scrubberNeverShowsElapsedGreaterThanTotal() {
        // Regression test: never show 00:22 / 00:00 while duration is still unknown
        val (passedUnknown, totalUnknown, fracUnknown) =
            FullScreenPlayer.formatSafeScrubberTimes(positionMs = 22_000L, durationMs = 0L)
        assertEquals("0:00", passedUnknown)
        assertEquals("--:--", totalUnknown)
        assertEquals(0f, fracUnknown, 0.0001f)

        // When duration is known, position is clamped to [0, duration]
        val (passedClamped, totalClamped, fracClamped) =
            FullScreenPlayer.formatSafeScrubberTimes(positionMs = 95_000L, durationMs = 90_000L)
        assertEquals("1:30", passedClamped)
        assertEquals("1:30", totalClamped)
        assertEquals(1f, fracClamped, 0.0001f)

        // Normal playback time
        val (passedNormal, totalNormal, fracNormal) =
            FullScreenPlayer.formatSafeScrubberTimes(positionMs = 30_000L, durationMs = 120_000L)
        assertEquals("0:30", passedNormal)
        assertEquals("2:00", totalNormal)
        assertEquals(0.25f, fracNormal, 0.0001f)
    }

    @Test
    fun urlAdderParsesIsoAndClockDurations() {
        assertEquals(
            1342,
            com.lagradost.cloudstream3.ui.library.LibraryUrlAdder.parseIso8601DurationSeconds("PT22M22S")
        )
        assertEquals(
            3725,
            com.lagradost.cloudstream3.ui.library.LibraryUrlAdder.parseIso8601DurationSeconds("PT1H2M5S")
        )
        assertEquals(
            1342,
            com.lagradost.cloudstream3.ui.library.LibraryUrlAdder.parseClockDurationSeconds("22:22")
        )
        assertEquals(
            3725,
            com.lagradost.cloudstream3.ui.library.LibraryUrlAdder.parseClockDurationSeconds("1:02:05")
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
