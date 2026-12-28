package com.lagradost.cloudstream3.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopWordsTest {
    private fun has(name: String, vararg tags: String) =
        HiddenVideos.hasStopWord(listOf("car", "зим"), name, tags.toList())

    @Test
    fun findsTheBeginningOfWords() {
        assertTrue(has("Fast Cars"))
        assertTrue(has("Oscar has a car"))
        assertTrue(has("Дорога зимой"))
        assertTrue(has("Nothing", "road", "Car"))
        assertFalse(has("Oscar", "scar"))
        assertFalse(HiddenVideos.hasStopWord(emptyList(), "car", emptyList()))
    }
}
