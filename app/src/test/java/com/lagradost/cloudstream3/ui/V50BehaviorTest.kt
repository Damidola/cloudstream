package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.ui.search.SiteBrowserLoading
import com.lagradost.cloudstream3.ui.search.SitePreviewCache
import com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine
import com.lagradost.cloudstream3.utils.PlusSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V50BehaviorTest {
    private fun source(path: String): String =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }.readText()

    private fun kotlin(path: String) = source("java/com/lagradost/cloudstream3/$path")

    @Test
    fun strictTagBlockingIsOffByDefaultAndUrlSlugsOnlyCountWhenOn() {
        PlusSettings.strictTagBlockingForTest = null
        assertFalse(PlusSettings.strictTagBlocking)
        val blocked = setOf("anal")
        val url = "https://site.test/watch/anal-clip-hd"
        assertFalse(ShortsTagEngine.isBlocked("Untitled clip", emptyList(), blocked, url))
        // Normal tag/title matching stays as before
        assertTrue(ShortsTagEngine.isBlocked("Hot anal clip", emptyList(), blocked))
        try {
            PlusSettings.strictTagBlockingForTest = true
            assertTrue(ShortsTagEngine.isBlocked("Untitled clip", emptyList(), blocked, url))
        } finally {
            PlusSettings.strictTagBlockingForTest = null
        }
        val shared = kotlin("ui/shorts/ShortsShared.kt")
        assertTrue(shared.contains("if (PlusSettings.strictTagBlocking) effectiveBlockedNormFor(site)"))
        val vm = kotlin("ui/shorts/ShortsViewModel.kt")
        assertTrue(vm.contains("PlusSettings.strictTagBlocking || PluginExtras.isShortsSource(site)"))
        val dialog = kotlin("ui/shorts/ShortsSharedDialog.kt")
        assertTrue(dialog.contains("PlusSettings.strictTagBlocking = isChecked"))
        assertTrue(source("res/layout/shorts_shared_settings.xml").contains("@+id/shared_strict_tag_blocking"))
        for (dir in listOf("values", "values-b+ru", "values-b+uk")) {
            assertTrue(source("res/$dir/strings.xml").contains("name=\"strict_tag_blocking\""))
        }
    }

    @Test
    fun tabPillsKeepOneTypefaceAndUpdateInPlace() {
        val dialog = kotlin("ui/search/PluginSiteBrowserDialog.kt")
        assertFalse(dialog.contains("Typeface.BOLD"))
        val settle = dialog.substringAfter("fun settleTab(idx: Int)").substringBefore("fun selectTab(")
        assertFalse(settle.contains("refreshChips()"))
        val strip = kotlin("ui/search/SiteBrowserTabs.kt")
        val show = strip.substringAfter("fun showPosition(value: Float)").substringBefore("fun scrollTarget(")
        assertFalse(show.contains("requestLayout"))
        assertFalse(show.contains("pill.background ="))
        assertFalse(show.contains("bg.setColor("))
        val scrolled = dialog.substringAfter("override fun onPageScrolled(").substringBefore("override fun onPageSelected(")
        assertFalse(scrolled.contains("smoothScroll"))
        assertFalse(scrolled.contains("centerAt("))
        val transformer = strip.substringAfter("override fun transformPage(").substringBefore("}\n")
        assertFalse(transformer.contains("depth.alpha"))
        assertFalse(transformer.contains("depth.scale"))
    }

    @Test
    fun twelveFilteredVideosAndNeighborTabsArePrepared() {
        assertEquals(12, SiteBrowserLoading.BATCH_SIZE)
        assertEquals(4, SiteBrowserLoading.MAX_PAGES_PER_BATCH)
        assertEquals(listOf(3, 1, 4), SiteBrowserLoading.neighborTabs(2, 6))
        assertEquals(listOf(1, 2), SiteBrowserLoading.neighborTabs(0, 3))
        assertEquals(listOf(3, 1), SiteBrowserLoading.neighborTabs(2, 4))
        val dialog = kotlin("ui/search/PluginSiteBrowserDialog.kt")
        assertTrue(dialog.contains("setHasFixedSize(true)"))
        assertTrue(dialog.contains("offscreenPageLimit = 1"))
        assertTrue(dialog.contains("prepareBatchCoversBeforeDisplay"))
        assertTrue(dialog.contains("async(Dispatchers.IO)"))
        val cache = kotlin("ui/search/SitePreviewCache.kt")
        assertTrue(cache.contains("pagesFetched < SiteBrowserLoading.MAX_PAGES_PER_BATCH"))
    }

    @Test
    fun startupWarmUpHydratesDiskAndUsesSixWorkers() {
        assertEquals(6, SitePreviewCache.MAX_CONCURRENT_BG)
        val cache = kotlin("ui/search/SitePreviewCache.kt")
        assertTrue(cache.contains("fun warmFromStartup("))
        assertTrue(cache.contains("ensureDiskLoaded(appCtx.filesDir)"))
        val home = kotlin("ui/home/HomeFragment.kt")
        assertTrue(home.contains("SitePreviewCache.warmFromStartup(ctx)"))
    }
}
