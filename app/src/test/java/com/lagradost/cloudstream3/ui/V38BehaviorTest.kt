package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.home.NextVideos
import com.lagradost.cloudstream3.ui.search.PluginSiteBrowserDialog
import com.lagradost.cloudstream3.ui.search.SearchFilters
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class V38BehaviorTest {
    private class FakeCard(
        override val name: String,
        override val url: String,
        override val apiName: String,
        override var posterUrl: String? = "https://example.com/thumb.jpg",
        override var type: TvType? = TvType.NSFW,
        override var posterHeaders: Map<String, String>? = null,
        override var id: Int? = null,
        override var quality: SearchQuality? = null,
        override var score: Score? = null
    ) : SearchResponse

    @Before
    fun setUp() {
        HiddenVideos.setKeysForTest(emptySet())
    }

    @After
    fun tearDown() {
        HiddenVideos.setKeysForTest(null)
    }

    @Test
    fun keysOfNormalizesSchemeHostTrailingSlashAndFragment() {
        val k1 = HiddenVideos.keysOf("NoodleMagazine", "https://noodlemagazine.com/watch/-123_456/", "Nurse Video Title")
        val k2 = HiddenVideos.keysOf("NoodleMagazine", "http://m.noodlemagazine.com/watch/-123_456#top", "Nurse Video Title")
        val k3 = HiddenVideos.keysOf("NoodleMagazine", "/watch/-123_456", "Short")
        assertEquals(k1.first(), k2.first())
        assertEquals(k1.first(), k3.first())
    }

    @Test
    fun hideImmediatelyRemovesMatchingCardAcrossUrlVariants() {
        val c1 = FakeCard("Nurse video one", "https://example.com/video/101/", "SiteA")
        val c2 = FakeCard("Another video", "https://example.com/video/202", "SiteA")
        val c1Variant = FakeCard("Nurse video one", "https://mirror.example.com/video/101#player", "SiteA")

        HiddenVideos.hide(c1.apiName, c1.url, c1.name)

        assertTrue(HiddenVideos.isHidden(c1))
        assertTrue(HiddenVideos.isHidden(c1Variant))
        assertFalse(HiddenVideos.isHidden(c2))

        val remaining = HiddenVideos.filter(listOf(c1, c2, c1Variant))
        assertEquals(listOf(c2), remaining)
    }

    @Test
    fun pluginSiteBrowserFiltersHiddenVideosImmediately() {
        val c1 = FakeCard("Hidden clip title here", "https://site.test/watch/1", "SiteA")
        val c2 = FakeCard("Visible clip title here", "https://site.test/watch/2", "SiteA")

        assertEquals(2, PluginSiteBrowserDialog.filterCards(listOf(c1, c2), SearchFilters()).size)

        HiddenVideos.hide(c1.apiName, c1.url, c1.name)

        val afterHide = PluginSiteBrowserDialog.filterCards(listOf(c1, c2), SearchFilters())
        assertEquals(listOf(c2), afterHide)
    }

    @Test
    fun pluginSiteBrowserSwipeIncludesSearchTabAtIndexZero() {
        // From Search (0) -> Category 1
        assertEquals(1, PluginSiteBrowserDialog.swipeTargetTab(0, +1, 4))
        assertNull(PluginSiteBrowserDialog.swipeTargetTab(0, -1, 4))
        // From Category 1 -> swipe right back to Search (0)!
        assertEquals(0, PluginSiteBrowserDialog.swipeTargetTab(1, -1, 4))
        assertEquals(2, PluginSiteBrowserDialog.swipeTargetTab(1, +1, 4))
        // Bounds at last tab
        assertNull(PluginSiteBrowserDialog.swipeTargetTab(3, +1, 4))
        assertEquals(2, PluginSiteBrowserDialog.swipeTargetTab(3, -1, 4))
    }

    @Test
    fun nextVideosPurgesStaleFilePosterSnapshots() {
        val stale = FakeCard("Old Noodle", "https://noodlemagazine.com/watch/1", "NoodleMagazine", posterUrl = "file:///data/cache/noodle_1.jpg")
        val staleUpper = FakeCard("Old Noodle 2", "https://noodlemagazine.com/watch/2", "NoodleMagazine", posterUrl = "FILE:///data/cache/noodle_2.jpg")
        val fresh = FakeCard("Fresh Noodle", "https://noodlemagazine.com/watch/3", "NoodleMagazine", posterUrl = "https://cdn.noodlemagazine.com/thumb.jpg")
        val result = NextVideos.purgeStaleFilePosters(listOf(stale, staleUpper, fresh))
        assertEquals(listOf(fresh), result)
    }
}
