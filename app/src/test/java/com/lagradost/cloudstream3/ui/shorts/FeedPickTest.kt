package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedPickTest {
    private val api = object : MainAPI() {
        override var name = "site"
        override var mainUrl = "https://example.com"
    }

    private fun card(name: String, url: String = name): SearchResponse =
        api.newMovieSearchResponse(name, url)

    @Test
    fun `only videos that are known to be very short are left out`() {
        assertTrue(FeedPick.isTooShort(5, true))
        assertFalse(FeedPick.isTooShort(5, false))
        assertFalse(FeedPick.isTooShort(30, true))
        assertFalse(FeedPick.isTooShort(null, true))
        assertFalse(FeedPick.isTooShort(0, true))
    }

    @Test
    fun `the same video with a longer name is shown only once`() {
        val cards = listOf(
            card("Long title of one video"),
            card("Long title of one video HD"),
            card("Another long title here"),
            card("Short"),
            card("Short", "other"),
        )
        assertEquals(
            listOf("Long title of one video", "Another long title here", "Short", "Short"),
            FeedPick.withoutRepeats(cards).map { it.name }
        )
    }

    @Test
    fun `popular categories are asked after the ones that were used before`() {
        val names = listOf("Новинки", "В тренде", "БДСМ", "Домашнее", "Top rated")
        assertEquals(listOf(0, 2, 3), ShortsWords.sections(names))
        assertEquals(listOf(0, 2, 3, 1, 4), ShortsWords.feedSections(names))
    }
}
