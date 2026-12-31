package com.lagradost.cloudstream3.ui.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedScrubEngineTest {
    private fun source(path: String): String =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }.readText()

    @Test
    fun releaseWithin150MsDoesNotSeekAgain() {
        assertFalse(UnifiedScrubEngine.needsFinalSeek(4_000L, 4_000L, afterPreview = true))
        assertFalse(UnifiedScrubEngine.needsFinalSeek(4_000L, 4_150L, afterPreview = true))
        assertFalse(UnifiedScrubEngine.needsFinalSeek(4_000L, 3_850L, afterPreview = true))
        assertTrue(UnifiedScrubEngine.needsFinalSeek(4_000L, 4_151L, afterPreview = true))
        assertTrue(UnifiedScrubEngine.needsFinalSeek(4_000L, 8_000L, afterPreview = false))
    }

    @Test
    fun previewThrottleIsOneFrame() {
        assertEquals(0L, UnifiedScrubEngine.delayUntilNext(false, 10L, 10L))
        assertEquals(33L, UnifiedScrubEngine.delayUntilNext(true, 10L, 10L))
        assertEquals(0L, UnifiedScrubEngine.delayUntilNext(true, 10L, 43L))
    }

    @Test
    fun timeTextStaysOnTheFingerUntilThePlayerCatchesUp() {
        assertTrue(UnifiedScrubEngine.holdsDisplayedTime(true, null, 1_000L, 0L, 0L))
        assertTrue(UnifiedScrubEngine.holdsDisplayedTime(false, 5_000L, 1_000L, 100L, 900L))
        assertFalse(UnifiedScrubEngine.holdsDisplayedTime(false, 5_000L, 5_080L, 100L, 900L))
        assertFalse(UnifiedScrubEngine.holdsDisplayedTime(false, 5_000L, 1_000L, 901L, 900L))
        assertFalse(UnifiedScrubEngine.holdsDisplayedTime(false, null, 1_000L, 0L, 0L))
    }

    @Test
    fun sharedLoadControlStartsQuickly() {
        assertEquals(100, PlaybackLoadControl.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(150, PlaybackLoadControl.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertEquals(100, CS3IPlayer.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(150, CS3IPlayer.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
    }

    @Test
    fun regularPlayerBindsItsOwnTextureView() {
        val view = source("java/com/lagradost/cloudstream3/ui/player/PlayerView.kt")
        val warm = source("java/com/lagradost/cloudstream3/ui/player/WarmPlayerHandoff.kt")
        val layout = source("res/layout/fragment_player.xml")
        assertFalse(view.contains("setSurfaceTexture"))
        assertFalse(view.contains("takeDetachedSurfaceTextureForHandoff"))
        assertFalse(warm.contains("SurfaceTexture(false)"))
        assertFalse(warm.contains("setSurfaceTexture"))
        assertTrue(warm.contains("SurfaceTexture(0)"))
        assertTrue(view.contains("exoPlayerView?.player = player"))
        assertTrue(layout.contains("app:surface_type=\"texture_view\""))
        assertTrue(layout.contains("app:shutter_background_color=\"@android:color/transparent\""))
    }

    @Test
    fun bothPlayersUseTheSharedScrubReleaseRule() {
        val shorts = source("java/com/lagradost/cloudstream3/ui/shorts/ShortsAdapter.kt")
        val regular = source("java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt")
        val phone = source("java/com/lagradost/cloudstream3/ui/player/FullScreenPlayer.kt")
        assertTrue(shorts.contains("PlaybackLoadControl.BUFFER_FOR_PLAYBACK_MS"))
        assertTrue(regular.contains("PlaybackLoadControl.BUFFER_FOR_PLAYBACK_MS"))
        assertTrue(regular.contains("UnifiedScrubEngine.needsFinalSeek"))
        assertTrue(phone.contains("UnifiedScrubEngine.holdsDisplayedTime"))
        assertTrue(phone.contains("heldScrubPositionMs = position"))
        assertFalse(phone.contains("renderPhoneScrubber((player.getPosition() ?: position)"))
    }
}
