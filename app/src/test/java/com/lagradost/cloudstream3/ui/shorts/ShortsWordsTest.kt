package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.ui.shorts.ShortsWords.Count
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsWordsTest {
    @Test
    fun `words that worked come first and those without anything last`() {
        val good = ShortsWords.score(Count(5, 10), 0.3)
        val unknown = ShortsWords.score(null, 0.3)
        val bad = ShortsWords.score(Count(0, 10), 0.3)
        assertTrue(good > unknown)
        assertTrue(unknown > bad)
    }

    @Test
    fun `old numbers count less`() {
        assertEquals(Count(1, 1), ShortsWords.add(null, true))
        assertEquals(Count(1, 6), ShortsWords.add(Count(1, 1), false, 5))
        assertEquals(Count(20, 50), ShortsWords.add(Count(40, 100), false))
    }

    @Test
    fun `a site is only believed after it was right`() {
        assertEquals(false, ShortsWords.isTrusted(null, null))
        assertEquals(true, ShortsWords.isTrusted(Count(1, 1), null))
        assertEquals(false, ShortsWords.isTrusted(Count(9, 9), Count(1, 1)))
    }

    @Test
    fun `everything is remembered`() {
        val sites = mapOf("a" to mapOf("x" to Count(1, 2), "#0" to Count(0, 5)))
        assertEquals(sites, ShortsWords.decode(ShortsWords.encode(sites)))
    }

    @Test
    fun `russian sites are asked in russian first`() {
        assertEquals("вертикальное", ShortsWords.of("ru").first())
        assertEquals("vertical", ShortsWords.of("en").first())
        assertEquals(listOf(0, 2), ShortsWords.sections(listOf("Новинки", "Студия", "Домашнее")))
    }
}
