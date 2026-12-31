package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.Covers
import org.junit.Assert.*
import org.junit.Test

class HomeStartColdStartTest {
    private class FakeCard(
        override val name: String,
        override val url: String,
        override val apiName: String,
        override var posterUrl: String?,
        override var type: TvType? = TvType.Movie,
        override var posterHeaders: Map<String, String>? = null,
        override var id: Int? = null,
        override var quality: SearchQuality? = null,
        override var score: Score? = null
    ) : SearchResponse

    @Test
    fun coverKeyMatchesHomeChildItemAdapter() {
        val card = FakeCard(
            name = "Sample",
            url = "https://example.com/v/1",
            apiName = "Test",
            posterUrl = "https://example.com/p/1.jpg"
        )
        val size = 320 to 500
        val warmed = HomeStart.coverOf(card, size)
        val bound = Covers.Cover(
            url = card.posterUrl!!,
            headers = card.posterHeaders,
            width = size.first,
            height = size.second,
            highQuality = false
        )
        assertNotNull(warmed)
        assertEquals(bound.key, warmed!!.key)
        assertFalse(warmed.highQuality)
    }

    @Test
    fun prioritizeHeroCandidatesPrefersPreparedThenRamThenDisk() {
        val items = listOf("remote1", "disk1", "ram1", "prepared", "remote2", "disk2")
        val ordered = HomeStart.prioritizeHeroCandidates(
            candidates = items,
            preparedUrl = "prepared",
            urlOf = { it },
            isReady = { it == "ram1" },
            isOnDisk = { it == "disk1" || it == "disk2" }
        )
        assertEquals(
            listOf("prepared", "ram1", "disk1", "disk2", "remote1", "remote2"),
            ordered
        )
    }

    @Test
    fun coldStartHeroAvoidsTheLastShownHero() {
        val candidates = listOf("last", "a", "b")
        assertEquals(listOf("a", "b"), HomeStart.withoutLastHero(candidates, "last") { it })
        assertEquals(candidates, HomeStart.withoutLastHero(candidates, null) { it })
        assertEquals(listOf("last"), HomeStart.withoutLastHero(listOf("last"), "last") { it })
    }

    @Test
    fun splashHoldWaitsForBothHomeRowsAndHero() {
        assertTrue(HomeStart.shouldHoldSplash(shown = false, heroReady = false, waitingCovers = false, elapsedMs = 200L))
        assertTrue(HomeStart.shouldHoldSplash(shown = true, heroReady = false, waitingCovers = false, elapsedMs = 200L))
        assertTrue(HomeStart.shouldHoldSplash(shown = false, heroReady = true, waitingCovers = false, elapsedMs = 200L))
        assertTrue(HomeStart.shouldHoldSplash(shown = true, heroReady = true, waitingCovers = true, elapsedMs = 200L))
        assertFalse(HomeStart.shouldHoldSplash(shown = true, heroReady = true, waitingCovers = false, elapsedMs = 200L))
        assertFalse(HomeStart.shouldHoldSplash(shown = false, heroReady = false, waitingCovers = true, elapsedMs = 2_000L))
    }

    @Test
    fun homeThumbCacheKeyIsStableAndDistinct() {
        val k1 = com.lagradost.cloudstream3.utils.HomeThumbCache.keyFor("https://example.com/a.jpg")
        val k2 = com.lagradost.cloudstream3.utils.HomeThumbCache.keyFor("https://example.com/a.jpg")
        val k3 = com.lagradost.cloudstream3.utils.HomeThumbCache.keyFor("https://example.com/b.jpg")
        assertEquals(32, k1.length)
        assertEquals(k1, k2)
        assertNotEquals(k1, k3)
    }
}
