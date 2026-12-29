package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreRecommendationsTest {
    private val api = object : MainAPI() {
        override var name = "Test"
        override var mainUrl = "https://example.com"
    }

    private fun cards(vararg names: String) =
        names.map { api.newMovieSearchResponse(it, "https://example.com/$it", fix = false) }

    @Test
    fun addsNewOnesUntilTheLimit() = runBlocking {
        val asked = ArrayList<Pair<String, Int>>()
        val more = MoreRecommendations(
            "https://example.com/own", cards("a", "b"), listOf("one", "One", " two "), "Title"
        ) { query, page ->
            asked += query to page
            val new = (1..6).map { "$query-$page-$it" }.toTypedArray()
            newSearchResponseList(cards("a", "own", *new), true)
        }
        assertTrue(more.next())
        assertEquals(8, more.list.size)
        assertEquals(listOf("a", "b", "one-1-1"), more.list.take(3).map { it.name })
        assertFalse(more.list.any { it.name == "own" })
        while (!more.isDone) assertTrue(more.next())
        assertEquals(MoreRecommendations.LIMIT, more.list.size)
        assertEquals(
            listOf("one" to 1, "two" to 1, "Title" to 1, "one" to 2), asked.take(4)
        )
    }

    @Test
    fun endsIfNothingIsFound() = runBlocking {
        var calls = 0
        val more = MoreRecommendations("own", emptyList(), listOf("one"), "Title") { _, _ ->
            calls++
            null
        }
        assertFalse(more.next())
        assertTrue(more.isDone)
        assertEquals(2, calls)
    }
}
