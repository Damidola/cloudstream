package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Test

class IdleSiteOrderTest {
    private val defaults = listOf("A", "B", "C", "D")

    @Test
    fun noSavedOrderKeepsDefault() {
        assertEquals(defaults, IdleSiteOrder.sort(defaults, ""))
    }

    @Test
    fun savedOrderSurvivesAndNewSitesFollow() {
        val saved = IdleSiteOrder.save(listOf("C", "A, site", "B"), "")
        assertEquals(
            listOf("C", "A, site", "B", "New 1", "New 2"),
            IdleSiteOrder.sort(listOf("New 1", "B", "A, site", "New 2", "C"), saved)
        )
    }

    @Test
    fun hiddenSitesKeepTheirPlace() {
        val first = IdleSiteOrder.save(defaults, "")
        val second = IdleSiteOrder.save(listOf("D", "A", "C"), first)
        assertEquals("D\nB\nA\nC", second)
        assertEquals(listOf("D", "B", "A", "C"), IdleSiteOrder.sort(defaults, second))
    }
}
