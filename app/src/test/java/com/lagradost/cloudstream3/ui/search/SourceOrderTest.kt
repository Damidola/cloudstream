package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceOrderTest {
    private val counts = linkedMapOf("a" to 5L, "b" to 30L, "c" to 10L)

    private fun sorted(sort: SourceSort, isLoading: Boolean = false) =
        SourceOrder.sorted(counts, isLoading, sort, listOf("c", "gone", "a"))

    @Test
    fun sortsPlugins() {
        assertEquals(listOf("c", "a", "b"), sorted(SourceSort.MANUAL))
        assertEquals(listOf("b", "c", "a"), sorted(SourceSort.MOST))
        assertEquals(listOf("a", "b", "c"), sorted(SourceSort.FASTEST))
        assertEquals(listOf("a", "b", "c"), sorted(SourceSort.MOST, isLoading = true))
    }

    @Test
    fun `the site with more videos is first and not the one that has loaded more`() {
        val counts = linkedMapOf(
            "loaded" to SearchTotals.Count(25, hasMore = true),
            "few" to SearchTotals.Count(16, hasMore = true),
            "all" to SearchTotals.Count(25),
            "most" to SearchTotals.Count(25_000, isGuess = true),
        ).mapValues { it.value.rank }
        assertEquals(
            listOf("most", "loaded", "all", "few"),
            SourceOrder.sorted(counts, false, SourceSort.MOST, emptyList())
        )
    }

    @Test
    fun `fastest preserves strict arrival order without reordering top sites`() {
        val counts = linkedMapOf(
            "two" to SearchTotals.Count(2),
            "more" to SearchTotals.Count(2, hasMore = true),
            "one" to SearchTotals.Count(1),
            "three" to SearchTotals.Count(3),
        ).mapValues { it.value.rank }
        assertEquals(
            listOf("two", "more", "one", "three"),
            SourceOrder.sorted(counts, true, SourceSort.FASTEST, emptyList())
        )
    }

    @Test
    fun pluginsWithOneVideoMoveToTheEnd() {
        val items = listOf("one" to 1, "many" to 5, "none" to 0, "single" to 1, "two" to 2)
        assertEquals(
            listOf("many", "none", "two", "one", "single"),
            SourceOrder.withSinglesLast(items, true) { it.second }.map { it.first }
        )
        assertEquals(items, SourceOrder.withSinglesLast(items, false) { it.second })
    }

    @Test
    fun pluginReturnsToItsPlaceWhenItFindsMoreVideos() {
        val first = listOf("a" to 1, "b" to 3, "c" to 4)
        val later = listOf("a" to 2, "b" to 3, "c" to 4)
        assertEquals(
            listOf("b", "c", "a"),
            SourceOrder.withSinglesLast(first, true) { it.second }.map { it.first }
        )
        assertEquals(later, SourceOrder.withSinglesLast(later, true) { it.second })
    }

    @Test
    fun movingKeepsHiddenPlugins() {
        assertEquals(
            listOf("c", "hidden", "a", "b"),
            SourceOrder.merge(listOf("a", "hidden", "b", "c"), listOf("c", "a", "b"))
        )
    }
}
