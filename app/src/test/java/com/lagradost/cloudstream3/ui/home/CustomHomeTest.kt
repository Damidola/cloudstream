package com.lagradost.cloudstream3.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class CustomHomeTest {
    @Test
    fun keepsRowsAndOrder() {
        val rows = listOf(
            CustomHomeRow("B", "New"), CustomHomeRow("A", ""), CustomHomeRow("B", "Top · 1")
        )
        assertEquals(rows, CustomHome.fromJson(CustomHome.toJson(rows)))
        assertEquals(listOf("B · New", "A", "B · Top · 1"), rows.map { it.label })
    }

    @Test
    fun sitesWithoutNamedCategoriesHaveOneRow() {
        assertEquals(listOf(CustomHomeRow("A", "")), CustomHome.rowsOf("A", listOf("", "")))
        assertEquals(
            listOf(CustomHomeRow("A", "New"), CustomHomeRow("A", "Top")),
            CustomHome.rowsOf("A", listOf("New", "", "Top", "New"))
        )
    }
}
