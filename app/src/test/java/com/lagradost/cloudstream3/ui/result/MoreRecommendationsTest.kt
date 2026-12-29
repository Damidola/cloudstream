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
        val asked: MutableList<Pair<String, Int>> = java.util.Collections.synchronizedList(ArrayList<Pair<String, Int>>())
        val more = MoreRecommendations(
            "https://example.com/own", cards("a", "b"), listOf("one", "One", " two "), "Title"
        ) { query, page ->
            asked += query to page
            val new = (1..6).map { "$query-$page-$it" }.toTypedArray()
            newSearchResponseList(cards("a", "own", *new), true)
        }
        assertTrue(more.next())
        assertEquals(38, more.list.size)
        assertEquals(listOf("a", "b", "one-1-1"), more.list.take(3).map { it.name })
        assertFalse(more.list.any { it.name == "own" })
        while (!more.isDone) assertTrue(more.next())
        assertEquals(MoreRecommendations.LIMIT, more.list.size)
        assertEquals(
            listOf("one" to 1, "two" to 1, "Title" to 1, "one" to 2), asked.take(4)
        )
    }

    @Test
    fun searchesAtTheSameTime() = runBlocking {
        var active = 0
        var most = 0
        val allStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val more = MoreRecommendations(
            "own", emptyList(), listOf("one", "two", "three"), "Title"
        ) { query, page ->
            active++
            most = maxOf(most, active)
            if (active == 4) allStarted.complete(Unit)
            if (page == 1) kotlinx.coroutines.withTimeout(5_000) { allStarted.await() }
            active--
            newSearchResponseList(
                cards(*(1..5).map { "$query-$page-$it" }.toTypedArray()), false
            )
        }
        assertTrue(more.next())
        assertEquals(4, most)
        assertEquals(20, more.list.size)
        assertEquals(listOf("one-1-1", "two-1-1", "three-1-1", "Title-1-1"),
            listOf(0, 5, 10, 15).map { more.list[it].name })
        assertTrue(more.isDone)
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
