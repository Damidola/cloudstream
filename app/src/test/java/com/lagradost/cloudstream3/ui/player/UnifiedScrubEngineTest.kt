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
        assertTrue(regular.contains("UnifiedScrubEngine.needsReleaseSeek"))
        assertTrue(phone.contains("UnifiedScrubEngine.holdsDisplayedTime"))
        assertTrue(phone.contains("heldScrubPositionMs = exactPos"))
        assertFalse(phone.contains("renderPhoneScrubber((player.getPosition() ?: position)"))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun dragUsesKeyframesAndDirectTapsRemainExact() {
        val drag = androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC
        val exact = androidx.media3.exoplayer.SeekParameters.EXACT
        assertEquals(drag, UnifiedScrubEngine.dragSeekParameters())
        assertEquals(drag, UnifiedScrubEngine.releaseSeekParameters(wasDrag = true))
        assertEquals(exact, UnifiedScrubEngine.releaseSeekParameters(wasDrag = false))

        assertTrue(UnifiedScrubEngine.needsDragReleaseSeek(true, true, 4_000L, 9_000L))
        assertTrue(UnifiedScrubEngine.needsDragReleaseSeek(true, false, 4_000L, 9_000L))
        assertTrue(UnifiedScrubEngine.needsDragReleaseSeek(false, false, -1L, 9_000L))
        assertFalse(UnifiedScrubEngine.needsDragReleaseSeek(true, false, 9_000L, 9_000L))

        val shorts = source("java/com/lagradost/cloudstream3/ui/shorts/ShortsAdapter.kt")
        val regular = source("java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt")
        val shortsDrag = shorts.substring(shorts.indexOf("private fun follow(position: Long)"), shorts.indexOf("private var shownTime"))
        val regularDrag = regular.substring(regular.indexOf("override fun beginPhoneScrub()"), regular.indexOf("override fun finishPhoneScrub("))
        assertTrue(shortsDrag.contains("UnifiedScrubEngine.dragSeekParameters()"))
        assertTrue(regularDrag.contains("UnifiedScrubEngine.dragSeekParameters()"))
        assertFalse(shortsDrag.contains("SeekParameters.EXACT"))
        assertFalse(regularDrag.contains("SeekParameters.EXACT"))
        val doubleTap = shorts.substring(shorts.indexOf("private fun seekByDoubleTap"), shorts.indexOf("private fun likeAt"))
        assertTrue(doubleTap.contains("engine.shortsDoubleTapSeekParameters()"))
        assertFalse(doubleTap.contains("setScrubbingModeEnabled"))
        assertFalse(doubleTap.contains("playWhenReady = false"))
    }


    @Test
    fun longVideoReleaseSeeksToFingerWhenPreviewIsStale() {
        val duration = 9_000_000L // 2.5 hours
        val finger = 4_200_000L // 1:10:00
        val stale = 5_000L // 0:00:05
        assertTrue(UnifiedScrubEngine.needsDragReleaseSeek(true, true, stale, finger, playerReady = true, durationMs = duration))
        assertEquals(finger, UnifiedScrubEngine.resolveExactReleasePosition(true, stale, finger, duration))
        assertTrue(UnifiedScrubEngine.needsReleaseSeek(true, stale, finger, playerReady = true, durationMs = duration))
        // Still buffering the preview that already reached the finger: no second seek (no micro-freeze)
        assertFalse(UnifiedScrubEngine.needsDragReleaseSeek(true, true, finger - 500L, finger, playerReady = false, durationMs = duration))
        // Buffering and the preview never got near the finger: seek to the finger
        assertTrue(UnifiedScrubEngine.needsDragReleaseSeek(true, false, stale, finger, playerReady = false, durationMs = duration))
        // Preview really arrived near the finger and player is ready: keep the rendered frame
        assertFalse(UnifiedScrubEngine.needsDragReleaseSeek(true, true, finger - 1_500L, finger, playerReady = true, durationMs = duration))
        assertEquals(finger - 1_500L, UnifiedScrubEngine.resolveExactReleasePosition(true, finger - 1_500L, finger, duration))
        assertEquals(5_000L, UnifiedScrubEngine.previewToleranceMs(duration))
    }

    @Test
    fun longVideoDragSeeksAreThrottled() {
        assertEquals(UnifiedScrubEngine.THROTTLE_MS, UnifiedScrubEngine.dragThrottleMs(120_000L))
        assertTrue(UnifiedScrubEngine.dragThrottleMs(9_000_000L) in 200L..250L)
        assertEquals(0L, UnifiedScrubEngine.delayUntilNext(false, 0L, 0L, 9_000_000L))
        assertTrue(UnifiedScrubEngine.delayUntilNext(true, 1_000L, 1_050L, 9_000_000L) > 0L)
    }
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun shortsReleaseCorrectsKeyframeAtFortySecondsToFortyTwo() {
        val finger = 42_000L
        val keyframe = 40_000L
        assertEquals(400L, UnifiedScrubEngine.SHORTS_RELEASE_TOLERANCE_MS)
        assertEquals(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC, UnifiedScrubEngine.shortsReleaseSeekParameters())
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, keyframe, finger, true))
        assertEquals(finger, UnifiedScrubEngine.resolveShortsReleasePosition(true, keyframe, finger, true))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, 44_000L, finger, true))

        for (offset in listOf(-400L, -1L, 0L, 1L, 400L)) {
            assertFalse(UnifiedScrubEngine.needsShortsReleaseSeek(true, finger + offset, finger, true))
            assertEquals(finger + offset, UnifiedScrubEngine.resolveShortsReleasePosition(true, finger + offset, finger, true))
        }
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, finger - 401L, finger, true))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, finger + 401L, finger, true))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, finger, finger, false))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(false, finger, finger, true))
        assertTrue(UnifiedScrubEngine.needsShortsReleaseSeek(true, -1L, 0L, true))

        val shorts = source("java/com/lagradost/cloudstream3/ui/shorts/ShortsAdapter.kt")
        val drag = shorts.substring(shorts.indexOf("private fun follow(position: Long)"), shorts.indexOf("private var shownTime"))
        assertTrue(drag.contains("setScrubbingModeEnabled(true)"))
        val release = shorts.substring(shorts.indexOf("private fun hideSeeking"), shorts.indexOf("        fun updateProgress()"))
        assertTrue(release.contains("it.setScrubbingModeEnabled(false)"))
        assertTrue(release.indexOf("it.setScrubbingModeEnabled(false)") < release.indexOf("player.seekTo(exactPos)"))
        assertEquals(2, Regex("engine.needsShortsReleaseSeek").findAll(release).count())
        assertEquals(2, release.split("setSeekParameters(engine.shortsReleaseSeekParameters())").size - 1)
        assertFalse(release.contains("engine.releaseSeekParameters"))
        assertTrue(release.contains("if (isCurrent && isResumed && !opensCard && !pausedForSources && this in active)"))
        assertTrue(release.contains("if (!isWaiting) player.playWhenReady = true"))
    }
}
