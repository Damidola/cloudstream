package com.lagradost.cloudstream3.ui.search

import org.json.JSONObject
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
        assertEquals(10, LengthScale.maxAt(1))
        assertEquals(1, LengthScale.positionOfMax(10))
    }

    @Test
    fun savedLengthsAreKept() {
        for (seconds in listOf(10, 30, 60, 90, 120, 600, 1800, 7200)) {
            assertEquals(seconds, LengthScale.minAt(LengthScale.positionOfMin(seconds)))
            assertEquals(seconds, LengthScale.maxAt(LengthScale.positionOfMax(seconds)))
        }
    }

    @Test
    fun minutesOfOlderVersionsAreRead() {
        assertEquals(300, JSONObject("""{"minMinutes":5}""").length("min"))
        assertEquals(30, JSONObject("""{"minSeconds":30}""").length("min"))
        assertNull(JSONObject("{}").length("max"))
    }
}
