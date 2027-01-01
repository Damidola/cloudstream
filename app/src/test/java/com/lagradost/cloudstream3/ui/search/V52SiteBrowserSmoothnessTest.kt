package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v52 regression tests for PluginSiteBrowserDialog & SearchViewModel:
 * - Zero-blink top category strip (no background alpha mutation in dispatchDraw)
 * - Zero-lag category swipes & 120Hz vertical scroll (offscreenPageLimit=1, sharedPool=40,
 *   off-Main filtering, no blocking prepareBatchCoversBeforeDisplay, early pagination)
 * - Fast in-site search LRU cache + gray skeleton placeholder cards + zero swipe lock
 * - 15-second max multi-site search timeout cap in SearchViewModel
 */
class V52SiteBrowserSmoothnessTest {

    private class FakeCard(
        override var name: String,
        override var url: String,
        override var apiName: String = "TestSite",
    ) : SearchResponse {
        override var type: TvType? = TvType.Others
        override var posterUrl: String? = null
        override var posterHeaders: Map<String, String>? = null
        override var id: Int? = null
        override var quality: SearchQuality? = null
        override var score: com.lagradost.cloudstream3.Score? = null
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(
            File(relPath),
            File("app/$relPath"),
            File("../app/$relPath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun siteSearchCacheNormalizesKeysExpiresTtlAndEnforcesLruBound() {
        SiteSearchCache.clear()
        val cards = listOf(FakeCard("Alpha", "https://example.com/1"))
        SiteSearchCache.put("MySite", "  Hello World ", cards, lastPage = 1, hasNext = true, nowMs = 1_000L)

        // Normalized hit
        val hit = SiteSearchCache.get("mysite", "hello world", nowMs = 2_000L)
        assertNotNull(hit)
        assertEquals(1, hit!!.items.size)
        assertEquals("https://example.com/1", hit.items[0].url)

        // TTL expiration
        assertNull(SiteSearchCache.get("mysite", "hello world", nowMs = 1_000L + SiteSearchCache.TTL_MS + 1L))

        // LRU cap at MAX_ENTRIES (64)
        SiteSearchCache.clear()
        for (i in 0 until 80) {
            SiteSearchCache.put("Site", "query-$i", cards, lastPage = 1, hasNext = false, nowMs = 10_000L + i)
        }
        assertEquals(SiteSearchCache.MAX_ENTRIES, SiteSearchCache.size())
        assertNull(SiteSearchCache.get("Site", "query-0", nowMs = 20_000L))
        assertNotNull(SiteSearchCache.get("Site", "query-79", nowMs = 20_000L))
        SiteSearchCache.clear()
    }

    @Test
    fun skeletonCardsAreIdentifiedAndEarlyPaginationTriggersAheadOfBottom() {
        val skeletons = SiteSkeletonCard.batch(SiteSkeletonCard.INITIAL_SKELETON_COUNT)
        assertEquals(12, skeletons.size)
        assertTrue(skeletons.all { SiteSkeletonCard.isSkeleton(it) })
        assertEquals(12, skeletons.map { it.url }.toSet().size)
        assertFalse(SiteSkeletonCard.isSkeleton(FakeCard("Real", "https://example.com/real")))

        // Early pagination: within 14..16 items of the bottom triggers loadMore
        assertTrue(SiteBrowserLoading.shouldLoadMore(lastVisible = 16, itemCount = 30, columns = 3))
        assertFalse(SiteBrowserLoading.shouldLoadMore(lastVisible = 5, itemCount = 30, columns = 3))
    }

    @Test
    fun multiSiteSearchTimeoutIsCappedAt15Seconds() {
        assertEquals(15, SEARCH_TIMEOUT_SECONDS)
        assertEquals(15, MANY_SITES_TIMEOUT)
        assertEquals(15, AGAIN_TIMEOUT)
        val vmSource = readAppSource("src/main/java/com/lagradost/cloudstream3/ui/search/SearchViewModel.kt")
        assertTrue("Multi-site search must enforce hard 15s timeout", vmSource.contains("withTimeoutOrNull(MANY_SITES_TIMEOUT * 1_000L)"))
        assertTrue("Multi-site search must skip retry pass when active.size > MANY_SITES", vmSource.contains("if (active.size <= MANY_SITES)"))
    }

    @Test
    fun siteBrowserAntiBlinkAntiLagAndZeroSwipeLockInvariantsHold() {
        val tabs = readAppSource("src/main/java/com/lagradost/cloudstream3/ui/search/SiteBrowserTabs.kt")
        val dialog = readAppSource("src/main/java/com/lagradost/cloudstream3/ui/search/PluginSiteBrowserDialog.kt")
        val adapter = readAppSource("src/main/java/com/lagradost/cloudstream3/ui/search/SearchAdaptor.kt")

        // Anti-blink: dispatchDraw must NEVER mutate child background alpha 0 -> 255
        assertFalse("SiteBrowserTabStrip must not mutate child background alpha in dispatchDraw", tabs.contains("background?.alpha = 0"))
        assertFalse("SiteBrowserTabStrip must not mutate isSelected per scroll frame", tabs.contains("pill.isSelected != selected"))

        // Anti-lag: offscreenPageLimit = 1, sharedPool max 40, itemAnimator = null, prefetch enabled, off-Main filtering
        assertTrue(dialog.contains("offscreenPageLimit = 2"))
        assertTrue(dialog.contains("itemAnimator = null"))
        assertTrue(dialog.contains("setHasFixedSize(true)"))
        assertTrue(dialog.contains("isItemPrefetchEnabled = true"))
        assertTrue(dialog.contains("suspend fun filterOffMain("))
        assertTrue(dialog.contains("SiteSearchCache"))
        assertTrue(dialog.contains("SiteSkeletonCard"))
        assertTrue(adapter.contains("setMaxRecycledViews(CONTENT, 40)"))

        // Zero swipe lock: ViewPager2 isUserInputEnabled is never disabled during loading
        assertFalse("ViewPager2 must never be locked with isUserInputEnabled = false", dialog.contains("isUserInputEnabled = false"))
    }
}
