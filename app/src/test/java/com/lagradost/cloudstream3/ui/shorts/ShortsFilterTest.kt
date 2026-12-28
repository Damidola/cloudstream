package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.utils.QualityLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun bestQualityWithinTheLimits() {
        fun best(vararg qualities: Int, min: Int = 0, max: Int = 720) =
            qualities.toList().filter { ShortsFilter.rank(it, min, max) != null }
                .minByOrNull { ShortsFilter.rank(it, min, max) ?: 0 }
        assertEquals(720, best(240, 1080, 720, 480))
        assertEquals(480, best(240, 1080, 480))
        assertEquals(1080, best(2160, 1080))
        assertNull(best(240, 360, min = 480))
        // Unknown
        assertEquals(400, best(400, 240, min = 480))
        assertEquals(400, best(400, 1080))
    }

    @Test
    fun nothingAbove1080() {
        fun of(vararg qualities: Int, isAllowed: Boolean = false) =
            QualityLimit.apply(qualities.toList(), isAllowed) { it }
        assertEquals(listOf(1080, 720), of(2160, 1080, 720))
        assertEquals(listOf(2160), of(2160))
        assertEquals(listOf(2160, 1080), of(2160, 1080, isAllowed = true))
    }

    @Test
    fun lengthLimit() {
        assertTrue(ShortsFilter.mayFit(null, false, 60))
        assertTrue(ShortsFilter.mayFit(60, true, 60))
        assertFalse(ShortsFilter.mayFit(90, true, 60))
        // Only known in minutes, the exact length is checked later
        assertTrue(ShortsFilter.mayFit(120, false, 60))
        assertFalse(ShortsFilter.mayFit(180, false, 60))
        assertTrue(ShortsFilter.mayFit(10_000, true, 0))
    }
}
