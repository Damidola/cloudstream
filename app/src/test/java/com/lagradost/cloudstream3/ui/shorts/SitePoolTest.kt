package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.ui.shorts.SitePool.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SitePoolTest {
    @Test
    fun aSlowSiteDoesNotStopTheOthers() {
        val pool = SitePool(listOf("a", "b")) { null }
        val slow = pool.take()!!
        repeat(5) {
            val other = pool.take()!!
            assertTrue(other != slow)
            assertNull(pool.take())
            pool.give(other, Answer.FOUND)
        }
    }

    @Test
    fun sitesWithoutVideosAreLeftOut() {
        val pool = SitePool(listOf("good", "empty", "broken")) { null }
        val asked = List(60) {
            pool.take()!!.also {
                pool.give(
                    it, when (it) {
                        "good" -> Answer.FOUND
                        "empty" -> Answer.NOTHING
                        else -> Answer.BROKEN
                    }
                )
            }
        }
        assertEquals(1, asked.count { it == "broken" })
        assertEquals(SitePool.MAX_MISSES, asked.count { it == "empty" })
    }

    @Test
    fun endsWhenNothingIsLeft() {
        val pool = SitePool(listOf("a", "b")) { 0.0 }
        assertFalse(pool.isDone)
        var asked = 0
        while (!pool.isDone) {
            pool.give(pool.take()!!, Answer.NOTHING)
            asked++
        }
        assertEquals(2 * SitePool.LAST_MISS, asked)
        assertNull(pool.take())
    }

    @Test
    fun `the current video keeps its place without the others of a site`() {
        val items = listOf("a1", "b1", "a2", "b2", "a3")
        assertEquals(listOf("a1", "a2", "a3") to 1, SitePool.keep(items, 2) { it[0] == 'a' })
        // It is gone itself, so the next one is there
        assertEquals(listOf("a1", "a2", "a3") to 2, SitePool.keep(items, 3) { it[0] == 'a' })
        assertEquals(listOf("b1", "b2") to 1, SitePool.keep(items, 4) { it[0] == 'b' })
        assertEquals(null, SitePool.keep(items, 2) { false })
    }
}
