package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFilterEngineTest {
    private val api = object : MainAPI() {
        override var name = "Test"
        override var mainUrl = "https://example.com"
    }

    private fun item(name: String, year: Int? = null, quality: SearchQuality? = null) =
        api.newMovieSearchResponse(name, "/$name") {
            this.year = year
            this.quality = quality
        }

    private val items: List<SearchResponse> = listOf(
        item("short", 2020), item("unknown"), item("long", 2024), item("cam", 2010, SearchQuality.Cam)
    )
    private val meta = mapOf(
        "short" to SearchMeta(durationSeconds = 5 * 60, tags = listOf("Комедия")),
        "long" to SearchMeta(durationSeconds = 100 * 60, tags = listOf("Action")),
        "cam" to SearchMeta(durationSeconds = 50 * 60, tags = listOf("Боевик")),
    )

    private fun run(filters: SearchFilters) =
        SearchFilterEngine.apply(items, filters) { meta[it.name] }.map { it.name }

    @Test
    fun noFiltersKeepsEverything() {
        assertEquals(items.map { it.name }, run(SearchFilters()))
    }

    @Test
    fun sortsWithMissingValuesLast() {
        assertEquals(
            listOf("long", "cam", "short", "unknown"), run(SearchFilters(sort = SearchSort.LONGEST))
        )
        assertEquals(
            listOf("short", "cam", "long", "unknown"), run(SearchFilters(sort = SearchSort.SHORTEST))
        )
        assertEquals(
            listOf("long", "short", "cam", "unknown"), run(SearchFilters(sort = SearchSort.NEWEST))
        )
    }

    @Test
    fun filtersLengthAndUnknown() {
        val filters = SearchFilters(minSeconds = 1800, maxSeconds = 3600)
        assertEquals(listOf("unknown", "cam"), run(filters))
        assertEquals(listOf("cam"), run(filters.copy(showUnknown = false)))
    }

    @Test
    fun genresMatchAcrossLanguages() {
        val action = SearchFilterEngine.normalizeGenre("Боевик")
        assertEquals(
            listOf("long", "cam"), run(SearchFilters(genres = setOf(action), showUnknown = false))
        )
    }

    @Test
    fun pluginSortingIsOnlyADefault() {
        val short = PluginSearchSettings(minSeconds = 30, maxSeconds = 1200)
        assertEquals(30, SearchFilters().withDefaultsOf(short).minSeconds)
        assertEquals(1200, SearchFilters().withDefaultsOf(short).maxSeconds)
        // The search decides about both ends
        assertEquals(null, SearchFilters(minSeconds = 1800).withDefaultsOf(short).maxSeconds)
        assertEquals(short, PluginSearchSettings.fromJson(short.toJson()))
        val plugin = PluginSearchSettings(sort = SearchSort.LONGEST)
        assertEquals(SearchSort.LONGEST, SearchFilters().withDefaultsOf(plugin).sort)
        assertEquals(
            SearchSort.NAME, SearchFilters(sort = SearchSort.NAME).withDefaultsOf(plugin).sort
        )
    }

    @Test
    fun hidesCam() {
        assertFalse("cam" in run(SearchFilters(hideCam = true)))
    }

    @Test
    fun clock() {
        assertEquals("12:34", SearchFilterEngine.formatClock(754))
        assertEquals("1:01:01", SearchFilterEngine.formatClock(3661))
        assertEquals(754, SearchFilterEngine.parseClock(" 12:34 "))
        assertEquals(3661, SearchFilterEngine.parseClock("1:01:01"))
        assertNull(SearchFilterEngine.parseClock("HD"))
    }
}
