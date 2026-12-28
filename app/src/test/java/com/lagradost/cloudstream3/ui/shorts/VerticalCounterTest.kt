package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerticalCounterTest {
    @Test
    fun everyVideoCountsOnce() {
        assertNull(VerticalCounter.of("Test site"))
        VerticalCounter.add("Test site", "a", true)
        VerticalCounter.add("Test site", "a", true)
        VerticalCounter.add("Test site", "b", false)
        assertEquals(VerticalCounter.Count(1, 2), VerticalCounter.of("Test site"))
    }
}
