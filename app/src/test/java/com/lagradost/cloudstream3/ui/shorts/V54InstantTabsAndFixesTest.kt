package com.lagradost.cloudstream3.ui.shorts

import androidx.media3.exoplayer.SeekParameters
import com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V54InstantTabsAndFixesTest {
    private fun source(path: String): String =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }.readText()

    @Test
    fun deduplicatorNormalizesUrlsMediaAndTitles() {
        assertEquals(
            ShortsDeduplicator.normalizePageUrl("https://www.Example.com/video/123/?utm_source=x&ref=home"),
            ShortsDeduplicator.normalizePageUrl("http://example.com/video/123"),
        )
        assertEquals(
            ShortsDeduplicator.normalizeMediaUrl("https://cdn1.site.com/hls/clip42.mp4?token=aaa&expires=111"),
            ShortsDeduplicator.normalizeMediaUrl("https://cdn1.site.com/hls/clip42.mp4?token=bbb&expires=999"),
        )
        assertEquals(
            ShortsDeduplicator.normalizeTitleKey("SiteA", "Amazing Clip Title!!"),
            ShortsDeduplicator.normalizeTitleKey("sitea", "  amazing   clip title "),
        )
        // Short titles (<= 6 chars) are not used as fallback dedup keys
        assertEquals(null, ShortsDeduplicator.normalizeTitleKey("SiteA", "Short"))
    }

    @Test
    fun tenParallelWorkersProduceZeroDuplicatesAcrossExpiringCdnAndCycling() {
        val dedup = ShortsDeduplicator()
        val pool = Executors.newFixedThreadPool(10)
        val start = CountDownLatch(1)
        val uniqueClaims = AtomicInteger(0)
        val mediaClaims = AtomicInteger(0)
        val pageClaims = AtomicInteger(0)

        try {
            val tasks = (0 until 10).map { worker ->
                Callable {
                    start.await()
                    for (i in 0 until 40) {
                        val scheme = if (worker % 2 == 0) "https" else "http"
                        val url = "$scheme://site.example/v/$i/?utm_source=w$worker&t=$worker"
                        if (dedup.tryClaimCard("SiteA", url, "Video Number $i Extended Title")) {
                            uniqueClaims.incrementAndGet()
                        }
                        val cdn = "https://cdn.example/media/$i.mp4?token=tok_${worker}_$i&expires=${1000 + worker}"
                        if (dedup.tryClaimMedia(cdn)) {
                            mediaClaims.incrementAndGet()
                        }
                        if (dedup.tryClaimSourcePage("SiteA", "#0", (i % 5) + 1)) {
                            pageClaims.incrementAndGet()
                        }
                    }
                }
            }
            val futures = tasks.map { pool.submit(it) }
            start.countDown()
            futures.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(40, uniqueClaims.get())
        assertEquals(40, mediaClaims.get())
        assertEquals(5, pageClaims.get())
    }

    @Test
    fun reserveNeverReturnsSeenAndConsumesServedItems() {
        val reserve = ShortsReserve<String>(key = { it }, limit = 10)
        reserve.put("clip1")
        reserve.put("clip2")
        reserve.put("clip3")

        // Seen items are strictly excluded (never replayed as fallback)
        val firstPass = reserve.candidates(exclude = setOf("clip3"), seen = setOf("clip1"))
        assertEquals(listOf("clip2"), firstPass)

        // Consuming removes the clip permanently from the reserve
        assertTrue(reserve.consume("clip2"))
        assertFalse(reserve.consume("clip2"))
        assertEquals(emptyList<String>(), reserve.candidates(exclude = setOf("clip3"), seen = setOf("clip1")))
    }

    @Test
    fun tiktokLayoutAndAdapterPreventBlackFirstFrameAndSupportDualBackArrows() {
        val xml = source("res/layout/item_short.xml")
        val playerIdx = xml.indexOf("android:id=\"@+id/short_video\"")
        val posterIdx = xml.indexOf("android:id=\"@+id/short_poster\"")
        assertTrue("short_poster must be above short_video in item_short.xml", posterIdx > playerIdx && playerIdx > 0)
        assertTrue(xml.contains("app:shutter_background_color=\"@color/transparent\""))
        assertTrue("Top-left Back arrow must exist", xml.contains("android:id=\"@+id/short_back_top\""))
        assertTrue("Right-column Back arrow must exist", xml.contains("android:id=\"@+id/short_back\""))

        val adapter = source("java/com/lagradost/cloudstream3/ui/shorts/ShortsAdapter.kt")
        val bindSection = adapter.substring(adapter.indexOf("if (!isShown) {"), adapter.indexOf("val length = SearchMetaStore"))
        assertTrue(
            "showCard must run BEFORE showPoster in Holder.bind so shortPoster is never wiped",
            bindSection.indexOf("showCard(") in 0 until bindSection.indexOf("showPoster(")
        )
        assertTrue("FRAME_MAX_PX must be downscaled for fast tab switches", adapter.contains("private const val FRAME_MAX_PX = 360"))
        assertTrue("showInfo must diff shortTags text to prevent blinking", adapter.contains("if (shortTags.text?.toString() != joinedTags)"))

        val frag = source("java/com/lagradost/cloudstream3/ui/shorts/ShortsFragment.kt")
        assertTrue("Playlist mode wires dual Back arrows", frag.contains("if (viewModel.playlist != null)"))
        assertTrue(frag.contains("adapter.onBack = { dispatchBackPressed() }"))
    }

    @Test
    fun bottomTabSwitchingKeepsSettingsAliveWithZeroAnimations() {
        val settings2 = source("java/com/lagradost/cloudstream3/ui/settings/SettingsFragment2.kt")
        val baseCompose = source("java/com/lagradost/cloudstream3/utils/BaseComposeFragment.kt")
        val mainActivity = source("java/com/lagradost/cloudstream3/MainActivity.kt")
        val libFrag = source("java/com/lagradost/cloudstream3/ui/library/LibraryFragment.kt")

        // v56: a kept ComposeView stayed bound to the destroyed view lifecycle and drew nothing (black Settings)
        assertFalse(settings2.contains("keepsView"))
        assertFalse(baseCompose.contains("DisposeOnLifecycleDestroyed"))
        assertFalse(baseCompose.contains("retainedTabView"))
        assertTrue(baseCompose.contains("createComposeView(inflater, container, savedInstanceState)"))
        assertTrue(mainActivity.contains("if (instantCut || isLayout(PHONE)) builder"))
        assertFalse(mainActivity.contains(".setEnterAnim(R.anim.no_anim)"))
        assertTrue(libFrag.contains("postDelayed({") && libFrag.contains("ShownCovers.remember(\"library\", root)"))
    }

    @Test
    fun siteBrowserPinsToTopUntilUserScrolls() {
        val dialog = source("java/com/lagradost/cloudstream3/ui/search/PluginSiteBrowserDialog.kt")
        assertTrue(dialog.contains("var userScrolled: Boolean = false"))
        assertTrue(dialog.contains("scrollToPositionWithOffset(0, 0)"))
        assertTrue(dialog.contains("val shouldPinTop = scrollToTop || !tab.userScrolled"))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun regularPlayerScrubReleaseUsesClosestSyncForZeroFreeze() {
        assertEquals(SeekParameters.CLOSEST_SYNC, UnifiedScrubEngine.regularReleaseSeekParameters())
        val cs3 = source("java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt")
        assertTrue(cs3.contains("val parameters = UnifiedScrubEngine.regularReleaseSeekParameters()"))
        assertTrue(cs3.contains("if (source == PlayerEventSource.UI) return UnifiedScrubEngine.regularReleaseSeekParameters()"))
    }
}
