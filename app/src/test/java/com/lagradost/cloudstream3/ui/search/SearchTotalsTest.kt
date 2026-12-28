package com.lagradost.cloudstream3.ui.search

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTotalsTest {
    private fun parse(html: String) = SearchTotalParser.parse(
        Jsoup.parse(html, "https://www.example.com/search?q=big+cat"), listOf("big", "cat")
    )

    @Test
    fun readsTheCount() {
        assertEquals(40931, parse("<div>Showing 1-32 of <b>40931</b></div>").count)
        assertEquals(12345, parse("<h1>Big cat</h1><span>12,345 results</span>").count)
        assertEquals(1234, parse("<p>Найдено: 1 234 видео</p>").count)
        assertEquals(1234, parse("<p>Знайдено 1234 результати</p>").count)
        assertEquals(5600, parse("<h1>5.6K big cat videos</h1>").count)
        assertEquals(840, parse("<h2>Search results (840)</h2>").count)
    }

    @Test
    fun ignoresOtherNumbers() {
        assertNull(parse("<p>Page 1 of 20</p><p>Results 1 - 32</p>").count)
        assertNull(parse("<a href='/c/'>Dogs 500 videos</a><p>Dogs 500 videos</p>").count)
        assertNull(parse("<p>18 years, 1080p, big cat</p>").count)
    }

    @Test
    fun usesThePages() {
        fun links(vararg pages: Int) = parse(pages.joinToString("") {
            """<a href="/search?q=big+cat&page=$it">$it</a>"""
        })

        val all = links(2, 3, 4, 40)
        assertEquals(40, all.pages)
        assertTrue(all.isLastPage)
        assertFalse(links(2, 3, 4).isLastPage)
        assertFalse(links(2).isLastPage)
        assertNull(links().pages)
    }

    @Test
    fun countIsHonest() {
        fun info(count: Int?, pages: Int?, isLast: Boolean) =
            SearchTotalParser.Info(count, pages, isLast)

        fun text(info: SearchTotalParser.Info?, hasNext: Boolean = true) =
            SearchTotals.countOf(info, 30, hasNext, 30).toString()

        assertEquals("1 234", text(info(1234, 40, true)))
        assertEquals("~1 200", text(info(null, 40, true)))
        assertEquals("120+", text(info(null, 4, false)))
        assertEquals("30+", text(null))
        assertEquals("30", text(info(1234, 40, true), hasNext = false))
        // Can not be right
        assertEquals("30+", text(info(5, null, false)))
    }

    @Test
    fun sites() {
        assertEquals("example.com", SearchTotals.siteOf("https://www.example.com/a?b"))
        assertEquals("example.com.ua", SearchTotals.siteOf("https://m.example.com.ua"))
    }
}
