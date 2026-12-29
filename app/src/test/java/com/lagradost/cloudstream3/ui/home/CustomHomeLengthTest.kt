package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.ui.home.CustomHome.LengthLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomHomeLengthTest {
    @Test
    fun onlyKnownLengthsAreLeftOut() {
        val limit = LengthLimit(5 * 60, 20 * 60)
        assertTrue(limit.fits(null))
        assertTrue(limit.fits(300))
        assertTrue(limit.fits(1200))
        assertFalse(limit.fits(299))
        assertFalse(limit.fits(1201))
        assertTrue(LengthLimit(null, 10).fits(3))
        assertTrue(LengthLimit(30, null).fits(100_000))
    }

    @Test
    fun limitsAreSaved() {
        val lengths = mapOf("" to LengthLimit(null, 10), "Site · Row" to LengthLimit(3, null))
        assertEquals(lengths, CustomHome.lengthsFromJson(CustomHome.lengthsToJson(lengths)))
        // Older versions saved minutes
        assertEquals(
            mapOf("Row" to LengthLimit(180, 600)),
            CustomHome.lengthsFromJson("""{"Row":{"min":3,"max":10}}""")
        )
        val none = mapOf("Row" to LengthLimit(null, null))
        assertEquals(emptyMap<String, LengthLimit>(), CustomHome.lengthsFromJson(CustomHome.lengthsToJson(none)))
    }
}
