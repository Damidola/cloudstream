package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LengthScaleTest {
    @Test
    fun theEndsHaveNoLimit() {
        assertNull(LengthScale.minAt(LengthScale.positionOfMin(null)))
        assertNull(LengthScale.maxAt(LengthScale.positionOfMax(null)))
    }

    @Test
    fun lessThanAMinuteIsPossible() {
        assertNull(LengthScale.minAt(0))
        assertEquals(1, LengthScale.maxAt(1))
        assertEquals(1, LengthScale.positionOfMax(1))
    }

    @Test
    fun savedLengthsAreKept() {
        for (minutes in listOf(10, 20, 30, 60, 120)) {
            assertEquals(minutes, LengthScale.minAt(LengthScale.positionOfMin(minutes)))
            assertEquals(minutes, LengthScale.maxAt(LengthScale.positionOfMax(minutes)))
        }
    }
}
