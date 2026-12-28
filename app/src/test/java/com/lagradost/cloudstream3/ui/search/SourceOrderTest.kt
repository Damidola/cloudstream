package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceOrderTest {
    private val counts = linkedMapOf("a" to 5, "b" to 30, "c" to 10)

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
    fun movingKeepsHiddenPlugins() {
        assertEquals(
            listOf("c", "hidden", "a", "b"),
            SourceOrder.merge(listOf("a", "hidden", "b", "c"), listOf("c", "a", "b"))
        )
    }
}
