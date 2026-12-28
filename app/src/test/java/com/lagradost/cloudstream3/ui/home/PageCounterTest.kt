package com.lagradost.cloudstream3.ui.home

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PageCounterTest {
    private var loaded = 0

    /** @param after What is shown for pages that do not exist */
    private fun count(total: Int, after: (last: Int) -> Int?) = runBlocking {
        loaded = 0
        val last = (total + 9) / 10
        fun page(page: Int) = ((page - 1) * 10 until minOf(page * 10, total)).map { "$it" }.toSet()
        PageCounter.count {
            loaded++
            if (it <= last) page(it) else after(last)?.let { other -> page(other) }.orEmpty()
        }
    }

    @Test
    fun smallListsAreExact() {
        for (total in listOf(3, 10, 14, 57, 143, 480)) {
            assertEquals(total, count(total) { null }?.count)
            assertEquals(total, count(total) { 1 }?.count)
            // A full last page that is repeated looks like something that does not belong to it
            val expected = if (total > 10 && total % 10 == 0) total - 10 else total
            assertEquals(expected, count(total) { it }?.count)
        }
    }

    @Test
    fun popularVideosAfterTheEndAreNotCounted() = runBlocking {
        for (total in listOf(4, 24, 90, 984)) {
            val last = (total + 23) / 24
            val result = PageCounter.count { page ->
                if (page > last) (0 until 24).map { "popular$it" }.toSet()
                else ((page - 1) * 24 until minOf(page * 24, total)).map { "$it" }.toSet()
            }
            assertEquals(total, result?.count)
        }
    }

    @Test
    fun largeListsNeedFewPages() {
        val result = count(12_345) { null }!!
        assertTrue(abs(result.count - 12_345) < 400)
        assertTrue(loaded < 22)
    }

    @Test
    fun knowsItsLimits() {
        assertNull(count(0) { null })
        assertTrue(count(1_000_000) { null }!!.isLimit)
    }

    @Test
    fun nothingIsSaidWithoutPages() = runBlocking {
        val first = (1..24).map { "video$it" }.toSet()
        val popular = (1..24).map { "popular$it" }.toSet()
        assertEquals(null, PageCounter.count { first })
        assertEquals(null, PageCounter.count { if (it == 1) first else popular })
        assertEquals(24, PageCounter.count { if (it == 1) first else emptySet() }?.count)
    }
}
