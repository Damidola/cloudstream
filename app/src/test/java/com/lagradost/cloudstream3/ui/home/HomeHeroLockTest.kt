package com.lagradost.cloudstream3.ui.home

import org.junit.Assert.*
import org.junit.Test

class HomeHeroLockTest {
    @Test fun firstCandidateStaysUntilRefresh() {
        val lock = HomeHeroLock()
        lock.begin("home", false)
        assertEquals(listOf("a", "b"), lock.order(listOf("a", "b")) { it })
        assertTrue(lock.lock("a"))
        assertFalse(lock.lock("b"))
        assertEquals(listOf("a", "b", "c"), lock.order(listOf("b", "a", "c")) { it })
        assertEquals("a", lock.lockedUrl)
    }

    @Test fun refreshChoosesDifferentVideoAndInvalidatesOldLoad() {
        val lock = HomeHeroLock()
        val old = lock.begin("home", true)
        lock.lock("a")
        val next = lock.begin("home", true)
        assertNotEquals(old, next)
        assertFalse(lock.isLocked)
        assertEquals("a", lock.previousUrl)
        assertEquals(listOf("b", "a"), lock.order(listOf("a", "b")) { it })
        assertEquals(listOf("a"), lock.order(listOf("a")) { it })
        assertEquals(emptyList<String>(), lock.order(emptyList<String>()) { it })
    }

    @Test fun automaticLoadKeepsHeroButSourceChangeDoesNot() {
        val lock = HomeHeroLock()
        lock.begin("home", true)
        lock.lock("a")
        lock.begin("home", false)
        assertEquals("a", lock.lockedUrl)
        lock.begin("other", false)
        assertFalse(lock.isLocked)
        assertEquals("a", lock.previousUrl)
    }
}
