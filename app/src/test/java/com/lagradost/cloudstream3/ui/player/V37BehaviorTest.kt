package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.home.HomeChildItemAdapter
import com.lagradost.cloudstream3.ui.home.HomeStart
import com.lagradost.cloudstream3.ui.library.LibraryUrlAdder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V37BehaviorTest {
    private class FakeCard(
        override val name: String,
        override val url: String,
        override val apiName: String,
        override var posterUrl: String?,
        override var type: TvType? = TvType.NSFW,
        override var posterHeaders: Map<String, String>? = null,
        override var id: Int? = null,
        override var quality: SearchQuality? = null,
        override var score: Score? = null
    ) : SearchResponse

    @Test
    fun warmPlayerWaitBudgetCoversFirstFrameRender() {
        assertTrue(WarmPlayerHandoff.MAX_PREWARM_WAIT_MS >= 2_000L)
    }

    @Test
    fun homeStartUsesHorizontalDimensionsForHorizontalRows() {
        HomeChildItemAdapter.minPosterSize = 200
        HomeChildItemAdapter.maxPosterSize = 360
        val card = FakeCard(
            name = "Noodle video",
            url = "https://noodlemagazine.com/watch/1",
            apiName = "NoodleMagazine",
            posterUrl = "https://example.com/thumb.jpg",
            type = TvType.NSFW
        )
        assertTrue(HomeStart.isHorizontalRow(listOf(card)))
        val horiz = HomeStart.coverOf(card, isHorizontal = true)
        val vert = HomeStart.coverOf(card, isHorizontal = false)
        assertNotNull(horiz)
        assertNotNull(vert)
        assertEquals(360, horiz!!.width)
        assertEquals(200, horiz.height)
        assertEquals(200, vert!!.width)
        assertEquals(360, vert.height)
    }

    @Test
    fun homeStartDetectsVerticalMovieRows() {
        val card = FakeCard(
            name = "Movie",
            url = "https://example.com/m/1",
            apiName = "Movies",
            posterUrl = "https://example.com/m.jpg",
            type = TvType.Movie
        )
        assertFalse(HomeStart.isHorizontalRow(listOf(card)))
    }

    @Test
    fun libraryUrlAdderParsesIsoAndClockDurations() {
        assertEquals(754, LibraryUrlAdder.parseIso8601DurationSeconds("PT12M34S"))
        assertEquals(3665, LibraryUrlAdder.parseIso8601DurationSeconds("PT1H1M5S"))
        assertEquals(754, LibraryUrlAdder.parseClockDurationSeconds("12:34"))
        assertEquals(3665, LibraryUrlAdder.parseClockDurationSeconds("1:01:05"))
    }
}
