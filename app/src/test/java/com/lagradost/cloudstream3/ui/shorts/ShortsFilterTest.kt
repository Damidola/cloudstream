package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsFilterTest {
    @Test
    fun rotationSwapsTheSides() {
        assertTrue(ShortsFilter.isVertical(1080, 1920, 0))
        assertFalse(ShortsFilter.isVertical(1920, 1080, 0))
        assertTrue(ShortsFilter.isVertical(1920, 1080, 90))
        assertFalse(ShortsFilter.isVertical(720, 720, 0))
    }

    @Test
    fun lengthLimit() {
        assertTrue(ShortsFilter.mayFit(null, false, 1))
        assertTrue(ShortsFilter.mayFit(60, true, 1))
        assertFalse(ShortsFilter.mayFit(90, true, 1))
        // Only known in minutes, the exact length is checked later
        assertTrue(ShortsFilter.mayFit(120, false, 1))
        assertFalse(ShortsFilter.mayFit(180, false, 1))
        assertTrue(ShortsFilter.mayFit(10_000, true, 0))
    }
}
