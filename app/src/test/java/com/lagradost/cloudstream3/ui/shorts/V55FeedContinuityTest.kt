package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.*
import org.junit.Test

class V55FeedContinuityTest {
    @Test
    fun newCycleRevisitsEarlyPagesButDoesNotRepeatPagesWithinCycle() {
        val cycle = ShortsPageCycle(100)
        assertTrue(cycle.claim("tiktok", 1))
        assertFalse(cycle.claim("tiktok", 1))
        assertTrue(cycle.claim("other", 1))
        cycle.finish("tiktok", nextPage = 2, lastPage = 100, hasNext = false)

        cycle.nextCycle()
        assertEquals(1, cycle.start("tiktok"))
        assertTrue(cycle.claim("tiktok", 1))
        assertTrue(cycle.claim("tiktok", 2))
        assertFalse(cycle.claim("tiktok", 2))
    }

    @Test
    fun longSourcesContinueDeeperInsteadOfRereadingTheBeginning() {
        val cycle = ShortsPageCycle(100)
        cycle.finish("long", nextPage = 101, lastPage = 100, hasNext = true)

        cycle.nextCycle()
        assertEquals(101, cycle.start("long"))
        cycle.finish("long", nextPage = 201, lastPage = 200, hasNext = true, startedAt = 101)

        cycle.nextCycle()
        // v57: never back to page 1 while deeper pages exist
        assertEquals(201, cycle.start("long"))
        cycle.finish("long", nextPage = 301, lastPage = 300, hasNext = true, startedAt = 201)

        cycle.nextCycle()
        assertEquals(301, cycle.start("long"))
    }

    @Test
    fun exhaustedSourceStartsAgainAtTheBeginningForNewUploads() {
        val cycle = ShortsPageCycle(100)
        cycle.finish("short", nextPage = 4, lastPage = 100, hasNext = false)
        cycle.nextCycle()
        assertEquals(1, cycle.start("short"))
    }

    @Test
    fun failedUnseenCardCanBeRetriedOnceWithoutReleasingShownVideos() {
        val d = ShortsDeduplicator()
        assertTrue(d.tryClaimCard("site", "https://site.test/v/1", "First video title"))
        assertTrue(d.tryClaimCard("site", "https://site.test/v/2", "Second video title"))
        assertTrue(d.tryClaimMedia("https://cdn.test/v/2.mp4?token=a"))

        assertTrue(d.releaseForRetry("site", "https://site.test/v/1", "First video title"))
        assertFalse(d.isSeen("site", "https://site.test/v/1", "First video title"))
        assertTrue(d.tryClaimCard("site", "https://site.test/v/1", "First video title"))
        assertFalse(d.releaseForRetry("site", "https://site.test/v/1", "First video title"))

        assertTrue(d.isSeen("site", "https://site.test/v/2", "Second video title"))
        assertFalse(d.tryClaimMedia("https://cdn.test/v/2.mp4?token=b"))
    }

    @Test
    fun failedCardsAreQueuedOnceAfterDelayWithoutWaitingForAnotherPage() {
        val d = ShortsDeduplicator()
        val discovered = HashSet<String>()
        val queue = ShortsRetryQueue<String>(capacity = 2, delayMs = 3000L)
        val url = "https://site.test/v/failed"
        assertTrue(discovered.add(url))
        assertTrue(d.tryClaimCard("slow", url, "Failed video title"))
        assertTrue(d.releaseForRetry("slow", url, "Failed video title"))
        assertTrue(queue.add("failed", "slow", 100L))
        assertTrue(queue.add("other", "fast", 200L))
        assertFalse(queue.add("overflow", "fast", 300L))

        assertNull(queue.take(3099L) { true })
        // A failing site must not block retries from other sites.
        assertEquals("other", queue.take(3200L) { it != "slow" })
        assertNull(queue.take(3200L) { it != "slow" })
        assertEquals("failed", queue.take(3200L) { true })
        assertNull(queue.take(10000L) { true })

        assertTrue(d.tryClaimCard("slow", url, "Failed video title"))
        assertFalse(d.releaseForRetry("slow", url, "Failed video title"))
        assertFalse(d.tryClaimCard("slow", url, "Failed video title"))
    }
}
