package com.lagradost.cloudstream3.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class SeenVideosTest {
    @Test
    fun newVideosAreBeforeThoseThatWereOnScreen() {
        listOf("seen/a", "seen/b", "seen/a").forEach { SeenVideos.add(it) }
        val (new, old) = SeenVideos.split(listOf("seen/a", "seen/c", "seen/b", "seen/d")) { it }
        assertEquals(listOf("seen/c", "seen/d"), new)
        // The one that was not there for the longest time comes first
        assertEquals(listOf("seen/b", "seen/a"), old)
    }

    @Test
    fun randomPagesAreNotRepeated() {
        val pages = RandomPages(20)
        val first = List(10) { pages.next("row") }
        assertEquals(10, first.toSet().size)
        assertEquals(true, first.all { it in 1..20 })
    }

    @Test
    fun rowsWithFewPagesStayThere() {
        val pages = RandomPages(20)
        for (page in listOf(20, 10, 5, 2)) pages.fail("row", page)
        assertEquals(true, List(50) { pages.next("row") }.all { it in 1..4 })
        assertEquals(true, List(50) { pages.next("other") }.any { it > 4 })
    }
}
