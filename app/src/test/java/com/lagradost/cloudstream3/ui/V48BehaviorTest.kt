package com.lagradost.cloudstream3.ui

import androidx.media3.exoplayer.SeekParameters
import com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine
import com.lagradost.cloudstream3.ui.search.SiteBrowserLoading
import com.lagradost.cloudstream3.ui.search.SiteBrowserMotion
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V48BehaviorTest {
    private fun source(path: String): String =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }.readText()

    private fun kotlin(path: String) = source("java/com/lagradost/cloudstream3/$path")

    @Test
    fun tabsFollowTheFingerAndStayWithinScrollBounds() {
        val p = SiteBrowserMotion.position(1, 0.25f, 4)
        assertEquals(1, p.first)
        assertEquals(2, p.second)
        assertEquals(0.75f, SiteBrowserMotion.activation(1, p), 0.001f)
        assertEquals(0.25f, SiteBrowserMotion.activation(2, p), 0.001f)
        assertEquals(0f, SiteBrowserMotion.activation(3, p), 0.001f)
        assertEquals(0, SiteBrowserMotion.centeredScroll(0f, 100f, 400, 1000))
        assertEquals(600, SiteBrowserMotion.centeredScroll(950f, 50f, 400, 1000))
        assertEquals(0, SiteBrowserMotion.centeredScroll(0f, 100f, 400, 200))
        assertEquals(350, SiteBrowserMotion.interpolatedScroll(400f, 100f, 600f, 100f, 0.5f, 400, 1000))
        assertEquals(1f, SiteBrowserMotion.depth(0f).alpha, 0.001f)
        assertEquals(1f, SiteBrowserMotion.depth(0f).scale, 0.001f)
        val dialog = kotlin("ui/search/PluginSiteBrowserDialog.kt")
        assertTrue(dialog.contains("SiteBrowserPageTransformer("))
        assertTrue(dialog.contains("chipStrip.showPosition(visualPosition)"))
        assertTrue(dialog.contains("navigateSiteBrowserTab(pager, idx, visualPosition)"))
    }

    @Test
    fun paginationCountsOnlyNewFilteredVideosAndStartsEarly() {
        assertEquals(12, SiteBrowserLoading.BATCH_SIZE)
        assertEquals(8, SiteBrowserLoading.requiredNew(4, initial = true))
        assertEquals(12, SiteBrowserLoading.requiredNew(12, initial = false))
        assertEquals(2, SiteBrowserLoading.newCount(listOf("old", "a", "a", "b"), setOf("old")))
        assertTrue(SiteBrowserLoading.shouldLoadMore(lastVisible = 4, itemCount = 12, columns = 1))
        assertFalse(SiteBrowserLoading.shouldLoadMore(lastVisible = 3, itemCount = 12, columns = 1))
        assertFalse(SiteBrowserLoading.shouldLoadMore(lastVisible = -1, itemCount = 0, columns = 3))
        assertEquals(listOf(3, 1, 4, 0), SiteBrowserLoading.preloadOrder(2, 5))
        val dialog = kotlin("ui/search/PluginSiteBrowserDialog.kt")
        val load = dialog.substringAfter("fun loadMore(tabIndex: Int)").substringBefore("// Preload covers of the newly collected post-filter cards")
        assertTrue(load.contains("applyFilterAndSort(tab.items)"))
        assertTrue(load.contains("while (tab.hasNext"))
        assertTrue(load.contains("pagesFetched < SiteBrowserLoading.MAX_PAGES_PER_BATCH"))
        assertTrue(dialog.contains("SitePreviewCache.refreshInBackground(activity, siteName)"))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun shortsResumeAtTheReleasedPosition() {
        assertEquals(SeekParameters.CLOSEST_SYNC, UnifiedScrubEngine.dragSeekParameters())
        assertEquals(SeekParameters.EXACT, UnifiedScrubEngine.shortsReleaseSeekParameters())
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, 40_000L, 42_000L, true))
        assertEquals(42_000L, UnifiedScrubEngine.resolveShortsReleasePosition(true, 40_000L, 42_000L, true))
        assertFalse(UnifiedScrubEngine.needsShortsReleaseSeek(true, 41_650L, 42_000L, true))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, 41_649L, 42_000L, true))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(false, 42_000L, 42_000L, true))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, 42_000L, 42_000L, false))
        val shorts = kotlin("ui/shorts/ShortsAdapter.kt")
        val end = shorts.substringAfter("private fun end(position: Long)").substringBefore("fun updateProgress()")
        assertTrue(end.indexOf("hideSeeking(wasDrag)") < end.indexOf("engine.needsShortsReleaseSeek"))
        assertTrue(end.contains("player.setSeekParameters(engine.shortsReleaseSeekParameters())"))
        assertTrue(shorts.contains("player.setScrubbingModeEnabled(true)"))
    }

    @Test
    fun settingsPauseAndRestoreThePreviousPlaybackState() {
        val fragment = kotlin("ui/shorts/ShortsFragment.kt")
        val picker = fragment.substringAfter("private fun pickSites()").substringBefore("override fun onResume()")
        assertTrue(picker.indexOf("pausedAdapter?.pauseForSources()") < picker.indexOf("SourcesDialog("))
        assertTrue(picker.contains("finally"))
        assertTrue(picker.contains("pausedAdapter?.finishSourcesPause(wasPlaying && !pendingStop)"))
        val shorts = kotlin("ui/shorts/ShortsAdapter.kt")
        val finish = shorts.substringAfter("fun finishSourcesPause").substringBefore("fun savePositions()")
        assertTrue(finish.contains("if (!wasPlaying && !isWaiting) isStopped = true"))
        assertTrue(shorts.contains("!isStopped && !isWaiting && !pausedForSources"))
        // User-controlled pause and resume remain separate from opening settings.
        val pause = shorts.substringAfter("fun stop()").substringBefore("fun resume()")
        assertTrue(pause.contains("isStopped = true"))
        val resume = shorts.substringAfter("fun resume()").substringBefore("/** The page is visible */")
        assertTrue(resume.contains("isStopped = false"))
        assertTrue(shorts.contains("player.playWhenReady = isPlaying && !isSeeking"))
    }

    @Test
    fun previousScreenSurvivesRotationUntilThePlayerRenders() {
        val picture = kotlin("ui/ScreenPicture.kt")
        val fullscreen = kotlin("ui/player/FullScreenPlayer.kt")
        val main = kotlin("MainActivity.kt")
        assertTrue(main.contains("if (!ScreenPicture.isHoldingPlayer) ScreenPicture.remove()"))
        val config = fullscreen.substringAfter("override fun onConfigurationChanged").substringBefore("override fun")
        assertTrue(config.contains("if (!com.lagradost.cloudstream3.ui.ScreenPicture.isHoldingPlayer)"))
        val first = fullscreen.substringAfter("override fun onFirstFrameRendered()").substringBefore("override fun playerDimensionsLoaded")
        assertTrue(first.contains("picture.remove()"))
        assertTrue(picture.contains("visibleDialog(activity)"))
        assertTrue(picture.contains("if (holdingPlayer) return true"))
        val direct = kotlin("ui/result/ResultViewModel2.kt")
        assertTrue(direct.contains("mainActivity.openPlayerPage("))
        assertTrue(kotlin("utils/UIHelper.kt").contains("openPlayerPage(controller)"))
        assertTrue(kotlin("ui/player/CS3IPlayer.kt").contains("event(FirstFrameRenderedEvent())"))
        val error = fullscreen.substringAfter("override fun playerError").substringBefore("protected var phoneCoverFrameRendered")
        assertTrue(error.contains("ScreenPicture.remove()"))
        assertTrue(source("res/layout/fragment_player.xml").contains("app:shutter_background_color=\"@android:color/transparent\""))
    }
}
