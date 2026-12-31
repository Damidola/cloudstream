package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsScrubCoalescerTest {
    @Test
    fun firstMoveIssuesImmediatelyAndCoalescesWhileInFlight() {
        val c = ShortsScrubCoalescer()
        assertEquals(1_000L, c.requestSeek(1_000L))
        assertTrue(c.inFlight)

        // Rapid intermediate moves while in flight are coalesced without issuing duplicate seeks
        assertNull(c.requestSeek(1_200L))
        assertNull(c.requestSeek(1_450L))
        assertNull(c.requestSeek(1_800L))
        assertEquals(1_800L, c.pendingMs)

        // Once the in-flight seek settles, the latest finger position is issued immediately
        assertEquals(1_800L, c.onSeekSettled())
        assertTrue(c.inFlight)
        assertNull(c.pendingMs)

        // When that seek finishes with no more moves, coalescer goes idle
        assertNull(c.onSeekSettled())
        assertFalse(c.inFlight)
    }

    @Test
    fun duplicatePositionDoesNotReissueSeek() {
        val c = ShortsScrubCoalescer()
        assertEquals(2_500L, c.requestSeek(2_500L))
        assertNull(c.onSeekSettled())
        assertNull(c.requestSeek(2_500L))
        assertFalse(c.inFlight)
    }

    @Test
    fun resetClearsInFlightAndPendingState() {
        val c = ShortsScrubCoalescer()
        c.requestSeek(500L)
        c.requestSeek(900L)
        c.reset()
        assertFalse(c.inFlight)
        assertNull(c.pendingMs)
        assertEquals(500L, c.requestSeek(500L))
    }

    @Test
    fun needsFinalSeekChecksThirtyMsTolerance() {
        assertFalse(ShortsScrubCoalescer.needsFinalSeek(currentPositionMs = 5_000L, finalPositionMs = 5_020L))
        assertFalse(ShortsScrubCoalescer.needsFinalSeek(currentPositionMs = 5_000L, finalPositionMs = 4_970L))
        assertTrue(ShortsScrubCoalescer.needsFinalSeek(currentPositionMs = 5_000L, finalPositionMs = 5_031L))
        assertTrue(ShortsScrubCoalescer.needsFinalSeek(currentPositionMs = 5_000L, finalPositionMs = 4_900L))
    }
}
