package com.lagradost.cloudstream3.ui.search

internal object IdleSiteTileSize {
    fun height(
        defaultHeight: Int,
        gridHeight: Int,
        topPadding: Int,
        bottomPadding: Int,
        verticalMargins: Int,
        minHeight: Int,
        itemCount: Int,
        columns: Int,
    ): Int {
        val spans = columns.coerceAtLeast(1)
        val rows = (itemCount + spans - 1) / spans
        if (gridHeight <= 0 || rows <= 0) return defaultHeight
        val available = (gridHeight - topPadding - bottomPadding).coerceAtLeast(0)
        val fitted = available / rows - verticalMargins
        // Up to nine rows must always fit completely; longer grids may scroll
        val minimum = if (rows <= 9) 1 else minHeight
        return minOf(defaultHeight, maxOf(fitted, minimum)).coerceAtLeast(1)
    }
}
