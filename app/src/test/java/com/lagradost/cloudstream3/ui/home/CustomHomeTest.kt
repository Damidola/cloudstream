package com.lagradost.cloudstream3.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class CustomHomeTest {
    @Test
    fun keepsRowsAndOrder() {
        val rows = listOf(
            CustomHomeRow("B", "New"), CustomHomeRow("A", ""), CustomHomeRow("B", "Top · 1"),
            CustomHomeRow("C", "Other", "https://example.com/categories/other/")
        )
        assertEquals(rows, CustomHome.fromJson(CustomHome.toJson(rows)))
        assertEquals(listOf("B · New", "A", "B · Top · 1", "C · Other"), rows.map { it.label })
    }

    @Test
    fun randomRowsLoadEveryPageOnce() {
        assertEquals(listOf(4, 1, 2, 3, 5, 6), (1..6).map { CustomHome.pageOf(it, 4) })
        assertEquals(listOf(1, 2, 3), (1..3).map { CustomHome.pageOf(it, 1) })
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
