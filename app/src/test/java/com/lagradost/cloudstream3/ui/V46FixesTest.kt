package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.ui.download.UniversalStreamExtractor
import com.lagradost.cloudstream3.ui.player.PlayerTabPreserver
import com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine
import com.lagradost.cloudstream3.ui.result.ShortsCardSeed
import com.lagradost.cloudstream3.ui.search.SitePreviewCache
import com.lagradost.cloudstream3.ui.search.SourceOrder
import com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine
import com.lagradost.cloudstream3.utils.AnrWatchdog
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class V46FixesTest {

    @Test
    fun `custom global tag not in CURATED_GLOBAL_TAGS normalizes and builds cleanly without loop`() {
        val customRaw = "#MyCustomBrandNewTag2027"
        val norm = ShortsTagEngine.normalizeKey(customRaw)
        assertEquals("mycustombrandnewtag2027", norm)
        assertTrue(ShortsTagEngine.CURATED_GLOBAL_TAGS.none { it.first == norm })

        val pinned = ShortsTagEngine.togglePin(emptyList(), norm)
        assertEquals(1, ShortsTagEngine.pinRankOf(pinned, customRaw))

        val profile = ShortsTagEngine.TagProfile(
            globalPinned = pinned,
            globalIncluded = setOf(norm),
        )
        assertTrue(ShortsTagEngine.scoreMatch("Best MyCustomBrandNewTag2027 clip", emptyList(), profile) >= 800)
    }

    @Test
    fun `PlayerTabPreserver skips loadingLinks observer when restored and active`() {
        assertTrue(PlayerTabPreserver.shouldSkipLoadingObserver(restoredFromPreserver = true, isPlayerActive = true))
        assertFalse(PlayerTabPreserver.shouldSkipLoadingObserver(restoredFromPreserver = false, isPlayerActive = true))
        assertFalse(PlayerTabPreserver.shouldSkipLoadingObserver(restoredFromPreserver = true, isPlayerActive = false))
    }

    @Test
    fun `UnifiedScrubEngine never issues redundant seek after drag preview and seeks on direct tap`() {
        // After drag preview: continue from exact rendered frame with zero extra seek
        assertFalse(
            UnifiedScrubEngine.needsReleaseSeek(
                afterPreview = true,
                renderedPositionMs = 42_150L,
                fingerPositionMs = 42_400L,
            )
        )
        assertEquals(
            42_150L,
            UnifiedScrubEngine.resolveExactReleasePosition(
                afterPreview = true,
                renderedPositionMs = 42_150L,
                fingerPositionMs = 42_400L,
            )
        )
        // Direct tap without preview: seek once to finger position
        assertTrue(
            UnifiedScrubEngine.needsReleaseSeek(
                afterPreview = false,
                renderedPositionMs = 10_000L,
                fingerPositionMs = 42_000L,
            )
        )
        assertEquals(
            42_000L,
            UnifiedScrubEngine.resolveExactReleasePosition(
                afterPreview = false,
                renderedPositionMs = 10_000L,
                fingerPositionMs = 42_000L,
            )
        )
    }

    @Test
    fun `AnrWatchdog formats report with main thread first and readLatestLog picks newest`() {
        val mainThread = Thread("main")
        val workerThread = Thread("IO-Worker-1")
        val traces = mapOf(
            workerThread to arrayOf(StackTraceElement("com.example.Worker", "run", "Worker.kt", 12)),
            mainThread to arrayOf(StackTraceElement("com.example.Ui", "onClick", "Ui.kt", 45)),
        )
        val report = AnrWatchdog.formatAnrReport(
            timestamp = "2027-01-01 00:45:00 +0200",
            blockedMs = 4100L,
            versionName = "4.6.0",
            versionCode = 46,
            androidRelease = "14 (API 34)",
            deviceModel = "Google Pixel 8",
            topActivity = "MainActivity",
            jvmUsedMb = 120,
            jvmMaxMb = 512,
            nativeHeapMb = 64,
            threadTraces = traces,
        )
        val mainIdx = report.indexOf("--- Thread: main")
        val workerIdx = report.indexOf("--- Thread: IO-Worker-1")
        assertTrue("main thread must appear before worker threads", mainIdx in 0 until workerIdx)
        assertTrue(report.contains("Main thread blocked: ~4100ms"))
        assertTrue(report.contains("Top Activity: MainActivity"))

        val tmpDir = Files.createTempDirectory("anr_watchdog_test").toFile()
        try {
            val crashFile = File(tmpDir, CloudStreamApp.LAST_CRASH_LOG_FILE).apply {
                writeText("OLD CRASH")
                setLastModified(1_000L)
            }
            val anrFile = AnrWatchdog.writeAnrFile(tmpDir, report).apply {
                setLastModified(2_000L)
            }
            assertTrue(anrFile.exists())
            assertTrue(crashFile.exists())
            assertEquals(report, AnrWatchdog.readLatestLog(tmpDir))

            crashFile.setLastModified(3_000L)
            assertEquals("OLD CRASH", AnrWatchdog.readLatestLog(tmpDir))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `SourceOrder defaults to 7 columns`() {
        assertEquals(7, SourceOrder.DEFAULT_COLUMNS)
    }

    @Test
    fun `SitePreviewCache disk snapshot round-trips and enforces categoryKey match`() {
        val stubApi = object : MainAPI() { override var name = "TubeSafari" }
        val item = stubApi.newMovieSearchResponse("Demo Clip", "https://example.com/v/1", TvType.NSFW, false) {
            this.posterUrl = "https://example.com/p/1.jpg"
        }
        val entry = SitePreviewCache.Entry(
            siteName = "TubeSafari",
            items = listOf(item),
            lastPage = 2,
            hasNext = true,
            fetchedAtMs = 1000L,
            categoryKey = "https://tubesafari.com/categories/bdsm",
            mainPageIndex = 5,
            fromDisk = false,
        )
        val json = SitePreviewCache.serializeDiskSnapshots(mapOf("TubeSafari" to entry))
        val parsed = SitePreviewCache.deserializeDiskSnapshots(json)
        val restored = parsed["TubeSafari"]
        assertNotNull(restored)
        assertEquals("https://tubesafari.com/categories/bdsm", restored!!.categoryKey)
        assertEquals(2, restored.lastPage)
        assertTrue(restored.hasNext)
        assertTrue(restored.fromDisk)
        assertEquals(1, restored.items.size)
        assertEquals("https://example.com/v/1", restored.items.first().url)

        SitePreviewCache.putForTest(entry)
        assertNotNull(SitePreviewCache.getFreshForCategory("TubeSafari", "https://tubesafari.com/categories/bdsm", nowMs = 2000L))
        assertNull(SitePreviewCache.getFreshForCategory("TubeSafari", "https://tubesafari.com/categories/popular", nowMs = 2000L))
    }

    @Test
    fun `UniversalStreamExtractor skips 5s trailer and extracts real embedUrl from meta and iframe srcdoc`() {
        assertEquals(5, UniversalStreamExtractor.parseIsoDurationSeconds("PT5S"))
        assertEquals(1800, UniversalStreamExtractor.parseIsoDurationSeconds("P0DT0H30M0S"))
        assertTrue(UniversalStreamExtractor.isLikelyPreviewOrTrailer("https://pnpvideos.online/wp-content/uploads/video.mp4", 5))
        assertTrue(UniversalStreamExtractor.isLikelyPreviewOrTrailer("https://cdn.example.com/video_trailer.mp4", null))
        assertFalse(UniversalStreamExtractor.isLikelyPreviewOrTrailer("https://cdn.example.com/full_1080p.m3u8", 1800))

        val html = """
            <html><body>
              <meta itemprop="duration" content="P0DT0H30M0S" />
              <meta itemprop="embedUrl" content="https://www.xvideos.com/embedframe/66373249" />
              <iframe srcdoc="&lt;html&gt;&lt;body&gt;&lt;iframe src=&quot;https://www.xvideos.com/embedframe/66373249&quot;&gt;&lt;/iframe&gt;&lt;/body&gt;&lt;/html&gt;"></iframe>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://pnpvideos.online/post/")
        val embeds = UniversalStreamExtractor.extractEmbedUrlsFromHtml(doc)
        assertEquals(listOf("https://www.xvideos.com/embedframe/66373249"), embeds)
    }

    @Test
    fun `ShortsCardSeed delivers metadata once for matching URL`() {
        ShortsCardSeed.put(
            url = "https://example.com/short/42",
            quality = 1080,
            durationMs = 37_000L,
            tags = listOf("Amateur", "POV"),
            frame = null,
        )
        assertNull(ShortsCardSeed.consume("https://example.com/short/other"))
        val consumed = ShortsCardSeed.consume("https://example.com/short/42")
        assertNotNull(consumed)
        assertEquals(1080, consumed!!.quality)
        assertEquals(37_000L, consumed.durationMs)
        assertEquals(listOf("Amateur", "POV"), consumed.tags)
        assertNull(ShortsCardSeed.consume("https://example.com/short/42"))
    }
}
