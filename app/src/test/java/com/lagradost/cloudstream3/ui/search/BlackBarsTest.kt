package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlackBarsTest {
    private val gray = 0xFF808080.toInt()
    private val black = 0xFF050505.toInt()

    @Test
    fun findsThePictureBetweenTheBars() {
        assertEquals(
            Inner(101, 0, 98, 200),
            BlackBars.find(300, 200) { x, _ -> if (x in 100 until 200) gray else black }
        )
        assertEquals(
            Inner(0, 21, 300, 158),
            BlackBars.find(300, 200) { _, y -> if (y in 20 until 180) gray else black }
        )
    }

    @Test
    fun keepsOtherPictures() {
        assertNull(BlackBars.find(300, 200) { _, _ -> gray })
        assertNull(BlackBars.find(300, 200) { _, _ -> black })
        // Only one side is dark
        assertNull(BlackBars.find(300, 200) { x, _ -> if (x > 100) gray else black })
    }
}
