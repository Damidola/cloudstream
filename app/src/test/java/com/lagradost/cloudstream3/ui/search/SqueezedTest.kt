package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class SqueezedTest {
    private val width = Squeezed.WIDTH
    private val height = 90

    /** Round waves, wider than high if [stretch] is more than 1 */
    private fun picture(stretch: Float) = FloatArray(width * height) {
        val x = it % width / stretch
        val y = (it / width).toFloat()
        128f + 60f * sin(x / 5f) + 60f * sin(y / 5f)
    }

    @Test
    fun findsWhatIsPressedIntoAWidePicture() {
        assertEquals(1f, Squeezed.stretch(picture(1f), width, height), 0.2f)
        assertEquals(3f, Squeezed.stretch(picture(3f), width, height), 0.6f)
        assertTrue(Squeezed.isSqueezed(picture(3f), width, height))
    }

    @Test
    fun keepsNormalPictures() {
        assertFalse(Squeezed.isSqueezed(picture(1f), width, height))
        assertFalse(Squeezed.isSqueezed(FloatArray(width * height) { 90f }, width, height))
    }
}
