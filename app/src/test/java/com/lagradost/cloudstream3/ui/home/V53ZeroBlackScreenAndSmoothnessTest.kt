package com.lagradost.cloudstream3.ui.home

import androidx.media3.exoplayer.SeekParameters
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.player.PlaybackLoadControl
import com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine
import com.lagradost.cloudstream3.ui.search.SiteBrowserTabColors
import com.lagradost.cloudstream3.ui.search.SiteSkeletonCard
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v53 regression & quality suite covering:
 * 1. Home disk snapshot serialization, update survival (filesDir, non-versioned), and startup priority
 * 2. Site browser category tabs never using black text (high-contrast pill for bright/yellow accents)
 * 3. Site browser non-empty dark-gray skeleton cards (#2E2E36 + #42424D stroke) + always-visible search icon + i+1/i+2 preload
 * 4. TikTok tab & saved TikTok zero-black-screen poster/freeze guards + CLOSEST_SYNC zero-freeze scrubbing
 * 5. Regular long-video PreExtractedLinkCache + first-link-wins + low playback buffer
 */
class V53ZeroBlackScreenAndSmoothnessTest {

    private fun readRepoFile(relPath: String): String {
        val candidates = listOf(
            File(relPath),
            File("../$relPath"),
            File("app/$relPath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun homeDiskSnapshotRoundTripsAndSurvivesAppUpdatesInFilesDir() {
        val tmpDir = Files.createTempDirectory("home-snapshot-test").toFile()
        try {
            fun card(name: String, url: String, poster: String?): SearchResponse = object : SearchResponse {
                override var name: String = name
                override var url: String = url
                override var apiName: String = "TestSite"
                override var type: TvType? = TvType.NSFW
                override var posterUrl: String? = poster
                override var posterHeaders: Map<String, String>? = null
                override var id: Int? = null
                override var quality: SearchQuality? = null
                override var score: com.lagradost.cloudstream3.Score? = null
            }
            val cards = listOf(
                card("Video A", "https://example.com/a", "https://cdn.example.com/a.jpg"),
                card("Stale File Video", "https://example.com/stale", "file:///data/user/0/old/thumb.jpg"),
            )
            val list = HomePageList("Trending", cards, isHorizontalImages = true)
            HomeDiskSnapshot.save(tmpDir, "TestSite", listOf(list))

            // Saved in app-private filesDir under a non-versioned filename (survives updates)
            val savedFile = File(tmpDir, HomeDiskSnapshot.FILE_NAME)
            assertTrue("Snapshot file must exist in filesDir", savedFile.exists())
            assertFalse("Snapshot filename must not be keyed to versionCode", HomeDiskSnapshot.FILE_NAME.contains("version"))

            val loaded = HomeDiskSnapshot.load(tmpDir)
            assertNotNull("Snapshot must deserialize cleanly", loaded)
            assertEquals("TestSite", loaded!!.apiName)
            assertEquals(1, loaded.rows.size)
            assertEquals("Trending", loaded.rows[0].name)
            assertTrue(loaded.rows[0].isHorizontalImages)
            assertEquals(1, loaded.rows[0].videos.size)
            assertEquals("https://example.com/a", loaded.rows[0].videos[0].url)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun homeHydratesImmediatelyAndGatesBackgroundSiteWarmup() {
        val vmSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeViewModel.kt")
        val fragSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeFragment.kt")
        val adapterSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeParentItemAdapter.kt")

        assertTrue("HomeViewModel must hydrate snapshot on init", vmSrc.contains("hydrateInitialSnapshot()"))
        assertTrue("HomeFragment must wait for HomeStart.isShown before SitePreviewCache.warmFromStartup", fragSrc.contains("while (!HomeStart.isShown)"))
        assertTrue("HomeParentItemAdapter must render gray skeleton cards in bindPlace", adapterSrc.contains("SiteSkeletonCard.SKELETON_COLOR"))
    }

    @Test
    fun siteBrowserTabStripNeverUsesBlackTextEvenOnYellowAccent() {
        assertEquals(0xFFFFFFFF.toInt(), SiteBrowserTabColors.ACTIVE_TEXT)
        assertEquals(0xFFC0C0C8.toInt(), SiteBrowserTabColors.INACTIVE_TEXT)
        assertNotEquals(0xFF000000.toInt(), SiteBrowserTabColors.ACTIVE_TEXT)

        // Bright yellow accent must map to rich amber pill so white text stays crisp
        val yellowPill = SiteBrowserTabColors.activePillBackground(0xFFFFD600.toInt())
        assertEquals(SiteBrowserTabColors.RICH_AMBER_PILL, yellowPill)

        // Dark purple/blue accent stays intact
        val darkBlue = 0xFF1E3A8A.toInt()
        assertEquals(darkBlue, SiteBrowserTabColors.activePillBackground(darkBlue))

        val tabsSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/search/SiteBrowserTabs.kt")
        assertFalse("SiteBrowserTabs must not switch activeText to Color.BLACK", tabsSrc.contains("Color.BLACK"))
    }

    @Test
    fun siteBrowserSkeletonsSearchButtonAndRightCategoryPreloadHold() {
        assertEquals(0xFF2E2E36.toInt(), SiteSkeletonCard.SKELETON_COLOR)
        assertEquals(0xFF42424D.toInt(), SiteSkeletonCard.SKELETON_STROKE_COLOR)
        val batch = SiteSkeletonCard.batch(SiteSkeletonCard.INITIAL_SKELETON_COUNT)
        assertEquals(12, batch.size)
        assertTrue(batch.all { SiteSkeletonCard.isSkeleton(it) })

        val adaptorSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchAdaptor.kt")
        assertTrue("SearchAdaptor must guard skeleton height in onBindContent", adaptorSrc.contains("coverHeight.coerceAtLeast((140f * density).roundToInt())"))
        assertTrue("SearchAdaptor must draw 1dp stroke on skeleton cards", adaptorSrc.contains("SKELETON_STROKE_COLOR"))

        val dialogSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/search/PluginSiteBrowserDialog.kt")
        assertTrue("Search icon must be explicitly visible in topBar", dialogSrc.contains("topBar.addView(searchIcon)"))
        assertTrue("ViewPager2 must keep right categories ready with offscreenPageLimit = 2", dialogSrc.contains("offscreenPageLimit = 2"))
        assertTrue("Right categories i+1 and i+2 must preload immediately", dialogSrc.contains("val rightNext = currentTabIndex + 1") && dialogSrc.contains("val rightNext2 = currentTabIndex + 2"))
    }

    @Test
    fun shortsZeroBlackScreenAndZeroFreezeScrubGuardsHold() {
        val fragSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/shorts/ShortsFragment.kt")
        val adapterSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/shorts/ShortsAdapter.kt")

        assertTrue("Saved TikToks must always show poster on cover", fragSrc.contains("hasPicture = true"))
        assertTrue("ShortsFragment must freeze live frame on onHiddenChanged(true)", fragSrc.contains("override fun onHiddenChanged(hidden: Boolean)"))
        assertTrue("ShortsAdapter.freeze must reset isRendered = false", adapterSrc.contains("fun freeze()") && adapterSrc.contains("isRendered = false"))
        assertTrue("ShortsAdapter.showPoster must fall back to posterUrl when frame is null", adapterSrc.contains("poster.loadImage(posterUrl, currentVideo.card.posterHeaders)"))

        assertEquals(SeekParameters.CLOSEST_SYNC, UnifiedScrubEngine.shortsReleaseSeekParameters())
        assertEquals(400L, UnifiedScrubEngine.SHORTS_RELEASE_TOLERANCE_MS)
        assertFalse(UnifiedScrubEngine.needsShortsReleaseSeek(true, 10_000L, 10_350L, true))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, 10_000L, 10_500L, true))
    }

    @Test
    fun regularLongVideosUseFastLinkCacheAndLowInitialBuffer() {
        val repoGenSrc = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/player/RepoLinkGenerator.kt")
        assertTrue("RepoLinkGenerator must check PreExtractedLinkCache", repoGenSrc.contains("PreExtractedLinkCache.get(current.data)"))
        assertTrue("RepoLinkGenerator must populate PreExtractedLinkCache", repoGenSrc.contains("PreExtractedLinkCache.put("))
        assertTrue("Initial playback buffer must be <= 400ms", PlaybackLoadControl.BUFFER_FOR_PLAYBACK_MS <= 400)
    }
}
