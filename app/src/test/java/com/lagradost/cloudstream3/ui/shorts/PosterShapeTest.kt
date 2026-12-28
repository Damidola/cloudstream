package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Test

class PosterShapeTest {
    private fun noise(x: Int, y: Int) = (x * 7919 + y * 104729) % 97 + 60

    @Test
    fun emptyOrBlurredSides() {
        fun picture(side: (Int, Int) -> Int) =
            PosterShape.guess(160, 90) { x, y -> if (x in 55..104) noise(x, y) else side(x, y) }
        assertEquals(1, picture { _, _ -> 0 })
        assertEquals(1, picture { x, y -> (x + y) / 4 })
        assertEquals(-1, picture { x, y -> noise(x, y) })
    }

    @Test
    fun otherShapes() {
        assertEquals(1, PosterShape.guess(90, 160) { x, y -> noise(x, y) })
        assertEquals(0, PosterShape.guess(160, 90) { _, _ -> 0 })
        assertEquals(0, PosterShape.guess(5, 5) { _, _ -> 0 })
    }
}
