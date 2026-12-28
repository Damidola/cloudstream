package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Test

class LengthStoreTest {
    @Test
    fun `lengths are the same after a restart`() {
        val lengths = mapOf("a".hashCode() to 754, "b/c".hashCode() to -600, Int.MIN_VALUE to 1)
        assertEquals(lengths, LengthStore.fromText(LengthStore.toText(lengths)))
    }

    @Test
    fun `broken lines are left out`() {
        assertEquals(mapOf(10 to 60), LengthStore.fromText("a 60\n\nxyz\nb 0\n! 5"))
    }
}
