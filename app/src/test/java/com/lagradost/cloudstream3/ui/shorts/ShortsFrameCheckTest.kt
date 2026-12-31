package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsFrameCheckTest {
    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    @Test
    fun solidBlackIsMostlyBlack() {
        val pixels = IntArray(24 * 24) { argb(0, 0, 0) }
        assertTrue(ShortsFrameCheck.isMostlyBlack(pixels))
    }

    @Test
    fun emptyPixelsIsMostlyBlack() {
        assertTrue(ShortsFrameCheck.isMostlyBlack(IntArray(0)))
    }

    @Test
    fun nearBlackDarkIntroIsMostlyBlack() {
        // Dark fade-in with slight compression noise (luma ~6..15)
        val pixels = IntArray(24 * 24) { i ->
            val v = 6 + (i % 9)
            argb(v, v, v)
        }
        assertTrue(ShortsFrameCheck.isMostlyBlack(pixels))
    }

    @Test
    fun normalBrightMixedFrameIsNotMostlyBlack() {
        val pixels = IntArray(24 * 24) { i ->
            when (i % 3) {
                0 -> argb(180, 140, 110)
                1 -> argb(60, 80, 120)
                else -> argb(20, 20, 20)
            }
        }
        assertFalse(ShortsFrameCheck.isMostlyBlack(pixels))
    }

    @Test
    fun partialDarkFrameWithBrightCenterIsNotMostlyBlack() {
        // 24x24 grid: outer border is pure black, 8x8 center (11% of frame) is bright subject
        val size = 24
        val pixels = IntArray(size * size) { argb(0, 0, 0) }
        for (y in 8 until 16) {
            for (x in 8 until 16) {
                pixels[y * size + x] = argb(160, 120, 100)
            }
        }
        assertFalse(ShortsFrameCheck.isMostlyBlack(pixels))
    }

    @Test
    fun blackIntroNudgeFirstAndSecondSteps() {
        assertEquals(
            ShortsFrameCheck.BLACK_INTRO_FIRST_SEEK_MS,
            ShortsFrameCheck.nextBlackIntroSeekMs(
                currentPositionMs = 0L,
                durationMs = 15_000L,
                nudgesUsed = 0,
                userSeeked = false
            )
        )
        assertEquals(
            ShortsFrameCheck.BLACK_INTRO_SECOND_SEEK_MS,
            ShortsFrameCheck.nextBlackIntroSeekMs(
                currentPositionMs = 1_200L,
                durationMs = 15_000L,
                nudgesUsed = 1,
                userSeeked = false
            )
        )
        // Capped at 2 nudges — never loops
        assertNull(
            ShortsFrameCheck.nextBlackIntroSeekMs(
                currentPositionMs = 2_200L,
                durationMs = 15_000L,
                nudgesUsed = 2,
                userSeeked = false
            )
        )
    }

    @Test
    fun blackIntroNudgeRespectsGuards() {
        // User manually seeked
        assertNull(
            ShortsFrameCheck.nextBlackIntroSeekMs(
                currentPositionMs = 0L,
                durationMs = 15_000L,
                nudgesUsed = 0,
                userSeeked = true
            )
        )
        // Already past intro window
        assertNull(
            ShortsFrameCheck.nextBlackIntroSeekMs(
                currentPositionMs = 600L,
                durationMs = 15_000L,
                nudgesUsed = 0,
                userSeeked = false
            )
        )
        // Video too short
        assertNull(
            ShortsFrameCheck.nextBlackIntroSeekMs(
                currentPositionMs = 0L,
                durationMs = 2_000L,
                nudgesUsed = 0,
                userSeeked = false
            )
        )
        // Second nudge would land too close to end of a 2.6s clip
        assertNull(
            ShortsFrameCheck.nextBlackIntroSeekMs(
                currentPositionMs = 1_200L,
                durationMs = 2_600L,
                nudgesUsed = 1,
                userSeeked = false
            )
        )
    }
}
