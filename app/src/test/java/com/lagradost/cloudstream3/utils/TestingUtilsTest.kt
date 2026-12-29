package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class TestingUtilsTest {
    @Test
    fun searchesForWordsOfTheSite() {
        assertEquals(
            listOf("mountain", "river", "girl", "over"),
            TestingUtils.queriesFrom(listOf("A big mountain", "2 of 3", "The River 4K", "Forest"), "en")
        )
        assertEquals(listOf("девушка", "дом"), TestingUtils.queriesFrom(listOf("Я и ты"), "ru"))
    }
}
