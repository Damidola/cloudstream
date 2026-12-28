package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Test

class CardTitleTest {
    @Test
    fun onlyLongTitlesAreShortened() {
        assertEquals("One two three four five", cardTitle("One two three four five"))
        assertEquals("One two three four five…", cardTitle("One two  three four five six"))
        assertEquals("One two three four…", cardTitle("One two three four - five six"))
    }
}
