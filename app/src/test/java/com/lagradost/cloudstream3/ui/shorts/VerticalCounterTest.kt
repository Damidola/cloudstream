package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerticalCounterTest {
    @Test
    fun showsAnEstimateOfAll() {
        fun text(vertical: Int, checked: Int, total: Int?) =
            VerticalCounter.textOf(VerticalCounter.Count(vertical, checked), total)
        assertNull(VerticalCounter.textOf(null, 500))
        assertEquals("0", VerticalCounter.textOf(null, 0))
        assertEquals("3+", text(3, 40, null))
        assertEquals("~250", text(5, 10, 500))
        assertEquals("0/10", text(0, 10, 500))
        assertEquals("~8", text(8, 10, 5))
    }

    @Test
    fun everyVideoCountsOnce() {
        assertNull(VerticalCounter.of("Test site"))
        VerticalCounter.add("Test site", "a", true)
        VerticalCounter.add("Test site", "a", true)
        VerticalCounter.add("Test site", "b", false)
        assertEquals(VerticalCounter.Count(1, 2), VerticalCounter.of("Test site"))
    }
}
