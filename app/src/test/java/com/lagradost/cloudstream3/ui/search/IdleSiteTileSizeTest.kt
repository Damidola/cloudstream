package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleSiteTileSizeTest {
    private fun height(grid: Int, count: Int, columns: Int = 4) = IdleSiteTileSize.height(
        defaultHeight = 77,
        gridHeight = grid,
        topPadding = 4,
        bottomPadding = 6,
        verticalMargins = 4,
        minHeight = 58,
        itemCount = count,
        columns = columns
    )

    @Test
    fun nineRowsFitOnOneScreen() {
        for (count in listOf(33, 35, 36)) {
            for (grid in listOf(568, 600, 650, 710, 713)) {
                val h = height(grid, count)
                assertTrue("grid=$grid count=$count height=$h", h >= 58)
                assertTrue("grid=$grid count=$count height=$h", 9 * (h + 4) + 4 + 6 <= grid)
            }
        }
    }

    @Test
    fun nineRowsAlsoFitOnSmallScreens() {
        for (grid in listOf(360, 420, 480, 520)) {
            val h = height(grid, 35)
            assertTrue("grid=$grid height=$h", 9 * (h + 4) + 10 <= grid)
        }
    }

    @Test
    fun fewSitesKeepDefaultSize() {
        assertEquals(77, height(650, 8))
        assertEquals(77, height(650, 0))
        assertEquals(77, height(0, 35))
    }

    @Test
    fun manySitesKeepUsableHeightAndScroll() {
        assertEquals(58, height(650, 100))
        assertTrue(25 * (height(650, 100) + 4) + 10 > 650)
    }

    @Test
    fun changingColumnsRecalculatesHeight() {
        assertEquals(58, height(650, 35, 3))
        assertEquals(77, height(650, 35, 6))
    }
}
