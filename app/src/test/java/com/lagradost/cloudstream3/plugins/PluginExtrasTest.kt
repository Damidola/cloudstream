package com.lagradost.cloudstream3.plugins

import com.lagradost.cloudstream3.MainAPI
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginExtrasTest {
    class Plain : MainAPI()

    @Suppress("unused")
    class Counting : MainAPI() {
        suspend fun videoTotal(query: String): Int? {
            delay(10)
            if (query == "broken") throw IllegalStateException()
            return query.length
        }
    }

    @Test
    fun asksThePlugin() = runBlocking {
        assertEquals(3, PluginExtras.totalOf(Counting(), "cat"))
        assertNull(PluginExtras.totalOf(Counting(), ""))
        assertNull(PluginExtras.totalOf(Counting(), "broken"))
        assertNull(PluginExtras.totalOf(Plain(), "cat"))
    }
}
