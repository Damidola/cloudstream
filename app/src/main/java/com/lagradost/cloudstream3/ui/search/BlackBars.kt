package com.lagradost.cloudstream3.ui.search

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation

/** The part of a picture between two black bars */
data class Inner(val left: Int, val top: Int, val width: Int, val height: Int)

object BlackBars {
    private const val SAMPLES = 24
    private const val MAX_LIGHT = 26

    private fun isBlack(color: Int) = (color shr 16 and 0xFF) < MAX_LIGHT &&
            (color shr 8 and 0xFF) < MAX_LIGHT && (color and 0xFF) < MAX_LIGHT

    /** How much is black at both ends, 0 if that is most likely a part of the picture */
    private fun bars(size: Int, isBlackLine: (Int) -> Boolean): Pair<Int, Int> {
        val start = (0 until size).firstOrNull { !isBlackLine(it) } ?: return 0 to 0
        val end = (0 until size).first { !isBlackLine(size - 1 - it) }
        // Bars are always the same on both sides, dark rooms are not
        val isBar = minOf(start, end) * 50 >= size && kotlin.math.abs(start - end) * 25 <= size
        // The edge is blurred
        return if (isBar) start + 1 to end + 1 else 0 to 0
    }

    /** @return null if there are no bars */
    fun find(width: Int, height: Int, colorAt: (x: Int, y: Int) -> Int): Inner? {
        if (width < 20 || height < 20) return null
        fun line(length: Int, color: (Int) -> Int) =
            (0 until SAMPLES).all { isBlack(color((it * 2 + 1) * length / (SAMPLES * 2))) }

        val (left, right) = bars(width) { x -> line(height) { y -> colorAt(x, y) } }
        val (top, bottom) = bars(height) { y -> line(width) { x -> colorAt(x, y) } }
        val inner = Inner(left, top, width - left - right, height - top - bottom)
        if (left == 0 && top == 0) return null
        return inner.takeIf { it.width * 5 >= width && it.height * 5 >= height }
    }
}

/** Without the bars the picture fills its card */
object TrimBars : Transformation() {
    override val cacheKey = "TrimBars"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val inner = BlackBars.find(input.width, input.height) { x, y -> input.getPixel(x, y) }
            ?: return input
        return Bitmap.createBitmap(input, inner.left, inner.top, inner.width, inner.height)
    }
}
