package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Test

class CardTitleTest {
    @Test
    fun onlyLongTitlesAreShortened() {
        assertEquals("One two three four five", cardTitle("One two three four five"))
        assertEquals("One two three four five…", cardTitle("One two three four five six"))
        assertEquals("One two three four - five…", cardTitle("One two three four - five six"))
        assertEquals("One, two, three, four, five…", cardTitle("One,two,three,four,five,six"))
        assertEquals("One two three four five…", cardTitle("One_two_three_four_five_six"))
        assertEquals("Один, два; три. чотири, п’ять…", cardTitle("Один, два; три. чотири, п’ять, шість"))
    }
}
