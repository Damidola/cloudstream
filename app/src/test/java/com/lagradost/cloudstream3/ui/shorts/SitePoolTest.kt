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
        val pool = SitePool(listOf("good", "empty", "broken"), { 0L }) { null }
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
    fun `a site gets another chance after a while`() {
        var time = 1L
        val pool = SitePool(listOf("good", "empty", "broken"), { time }) { null }
        val asked = HashMap<String, Int>()
        repeat(1000) {
            time += 5_000
            val site = pool.take()!!
            asked.merge(site, 1) { a, b -> a + b }
            pool.give(
                site, when (site) {
                    "good" -> Answer.FOUND
                    "empty" -> Answer.NOTHING
                    else -> Answer.BROKEN
                }
            )
        }
        assertEquals(SitePool.LAST_BREAK, asked["broken"])
        assertEquals(SitePool.LAST_MISS, asked["empty"])
    }

    @Test
    fun `only sites that do not answer are not worth waiting for`() {
        val pool = SitePool(listOf("a"), { 0L }) { null }
        pool.give(pool.take()!!, Answer.BROKEN)
        assertTrue(pool.isDone)
        assertNull(pool.take())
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
    fun `nothing that was already shown goes away with its site`() {
        val items = listOf("a1", "b1", "a2", "b2", "a3")
        assertEquals(listOf("a1", "a2", "a3"), SitePool.keep(items, 0) { it[0] == 'a' })
        assertEquals(listOf("a1", "b1", "a2", "a3"), SitePool.keep(items, 2) { it[0] == 'a' })
        assertEquals(listOf("a1", "b1"), SitePool.keep(items, 1) { false })
    }

    @Test
    fun aSourceIsNotReusedWhileThreeOtherSourcesAreAvailable() {
        val pool = SitePool(listOf("A", "B", "C", "D"), { 0L }) { null }
        val picked = ArrayList<String>()

        repeat(4) {
            val site = pool.take()!!
            picked += site
            pool.give(site, Answer.FOUND)
        }

        assertEquals(4, picked.distinct().size)
    }

    @Test
    fun prefersFastNativeShortsWhenStarvingWhileSlowSitesRunInParallel() {
        val fastSites = setOf("FastShortsA", "FastShortsB")
        val pool = SitePool(
            sites = listOf("SlowRegular1", "SlowRegular2", "FastShortsA", "FastShortsB"),
            now = { 0L },
            isFast = { it in fastSites },
        ) { null }

        // First two workers under preferFast=true MUST get the fast Shorts plugins
        val first = pool.take(preferFast = true)!!
        val second = pool.take(preferFast = true)!!
        assertTrue(first in fastSites)
        assertTrue(second in fastSites)
        assertTrue(first != second)

        // While both fast sites are busy, a third worker still grabs a slow regular site in parallel
        val third = pool.take(preferFast = true)!!
        assertFalse(third in fastSites)

        // As soon as a fast site finishes, the next starving worker picks it again
        pool.give(first, Answer.FOUND)
        assertEquals(first, pool.take(preferFast = true))
    }

}
