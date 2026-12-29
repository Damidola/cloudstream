package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SiteSpeedTest {
    @Test
    fun keepsTheTimes() {
        val times = mapOf("One" to 1200, "A = B" to 20_000)
        assertEquals(times, SiteSpeed.decode(SiteSpeed.encode(times)))
        assertEquals(emptyMap<String, Int>(), SiteSpeed.decode(""))
    }

    @Test
    fun brokenSitesAreLastUntilTheyAnswerAgain() {
        assertEquals(0, SiteSpeed.groupOf(null as Int?))
        assertEquals(0, SiteSpeed.groupOf(1500))
        val broken = SiteSpeed.next(null, SiteSpeed.NO_ANSWER_MS)
        assertEquals(2, SiteSpeed.groupOf(broken))
        // One bad day does not count for ever
        val once = SiteSpeed.next(broken, 1000)
        assertEquals(1, SiteSpeed.groupOf(once))
        assertEquals(1, SiteSpeed.groupOf(SiteSpeed.next(once, 1000)))
        assertEquals(0, SiteSpeed.groupOf(SiteSpeed.next(3000, 1000)))
    }
}
