package com.lagradost.cloudstream3.ui.player

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V45PlayerAndUiBehaviorTest {
    private fun source(path: String): String =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }.readText()

    @Test
    fun scrubReleaseAlwaysContinuesFromExactRenderedPreviewFrame() {
        // After a drag preview, never jump away from the rendered frame even if finger drifted
        assertEquals(
            12_340L,
            UnifiedScrubEngine.resolveExactReleasePosition(
                afterPreview = true,
                renderedPositionMs = 12_340L,
                fingerPositionMs = 13_900L,
            )
        )
        assertFalse(
            UnifiedScrubEngine.needsReleaseSeek(
                afterPreview = true,
                renderedPositionMs = 12_340L,
                fingerPositionMs = 13_900L,
            )
        )
        // Direct tap on seekbar (no drag preview) seeks to finger position
        assertEquals(
            18_000L,
            UnifiedScrubEngine.resolveExactReleasePosition(
                afterPreview = false,
                renderedPositionMs = 2_000L,
                fingerPositionMs = 18_000L,
            )
        )
        assertTrue(
            UnifiedScrubEngine.needsReleaseSeek(
                afterPreview = false,
                renderedPositionMs = 2_000L,
                fingerPositionMs = 18_000L,
            )
        )
    }

    @Test
    fun singleTapEligibilityIsReliableAndNeverBlockedByPreviousSwipe() {
        assertTrue(
            PlayerGestureHelper.isSingleTapEligible(
                currentTouchAction = null,
                hasTriggeredSpeedUp = false,
                holdTimeMs = 240L,
                maxHoldTimeMs = PlayerGestureHelper.PHONE_TAP_MAXIMUM_HOLD_TIME,
            )
        )
        assertFalse(
            PlayerGestureHelper.isSingleTapEligible(
                currentTouchAction = PlayerGestureHelper.TouchAction.Time,
                hasTriggeredSpeedUp = false,
                holdTimeMs = 100L,
                maxHoldTimeMs = PlayerGestureHelper.PHONE_TAP_MAXIMUM_HOLD_TIME,
            )
        )
        assertFalse(
            PlayerGestureHelper.isSingleTapEligible(
                currentTouchAction = null,
                hasTriggeredSpeedUp = true,
                holdTimeMs = 100L,
                maxHoldTimeMs = PlayerGestureHelper.PHONE_TAP_MAXIMUM_HOLD_TIME,
            )
        )
        assertFalse(
            PlayerGestureHelper.isSingleTapEligible(
                currentTouchAction = null,
                hasTriggeredSpeedUp = false,
                holdTimeMs = 450L,
                maxHoldTimeMs = PlayerGestureHelper.PHONE_TAP_MAXIMUM_HOLD_TIME,
            )
        )
    }

    @Test
    fun favoritesVerticalSwipeClassificationRequiresCleanVerticalGesture() {
        // Clean upward swipe -> -1 (next random Favorite)
        assertEquals(-1, PlayerGestureHelper.classifyFavoritesVerticalSwipe(dx = 12f, dy = -180f, minDistancePx = 100f))
        // Clean downward swipe -> +1 (previous / random Favorite)
        assertEquals(1, PlayerGestureHelper.classifyFavoritesVerticalSwipe(dx = -10f, dy = 180f, minDistancePx = 100f))
        // Short tap jitter -> 0 (not a swipe)
        assertEquals(0, PlayerGestureHelper.classifyFavoritesVerticalSwipe(dx = 4f, dy = -30f, minDistancePx = 100f))
        // Diagonal / horizontal swipe -> 0 (does not steal horizontal gestures)
        assertEquals(0, PlayerGestureHelper.classifyFavoritesVerticalSwipe(dx = 150f, dy = -140f, minDistancePx = 100f))
    }

    @Test
    fun favoritesSwipeQueueNeverImmediatelyRepeatsAndSupportsHistoryBackAndReshuffle() {
        val pool = listOf("a", "b", "c", "d")
        val queue = FavoritesSwipeQueue(
            pool = pool,
            initial = "a",
            keyOf = { it },
            random = Random(42),
        )
        assertTrue(queue.canSwipe)
        assertEquals("a", queue.current)

        val peeked = queue.peekNext()
        assertNotNull(peeked)
        assertNotEquals("a", peeked)

        val first = queue.nextRandom()
        assertEquals(peeked, first)
        assertNotEquals("a", first)

        val second = queue.nextRandom()
        assertNotNull(second)
        assertNotEquals(first, second)

        // Swiping back returns to previous video in session history
        assertEquals(first, queue.prevOrRandom())
        assertEquals("a", queue.prevOrRandom())

        // Swiping down at index 0 still moves cleanly to a random/next video
        val fromStart = queue.prevOrRandom()
        assertNotNull(fromStart)
        assertNotEquals("a", fromStart)

        // Exhaust multiple reshuffles without ever repeating back-to-back
        var prev = queue.current
        repeat(20) {
            val next = queue.nextRandom()!!
            assertNotEquals(prev, next)
            prev = next
        }
    }

    @Test
    fun favoritesSwipeQueueWithSingleItemCannotSwipe() {
        val queue = FavoritesSwipeQueue(pool = listOf("only"), initial = "only", keyOf = { it })
        assertFalse(queue.canSwipe)
        assertNull(queue.peekNext())
        assertNull(queue.nextRandom())
        assertNull(queue.prevOrRandom())
    }

    @Test
    fun playerTabPreservationStateMachinePreservesAcrossOtherTabsOnly() {
        val state = PlayerTabPreservationState()
        // Home -> Player -> Settings preserves for Home
        assertTrue(state.onLeavePlayerToTab(originTabId = 1, destinationTabId = 2))
        assertFalse(state.shouldRestoreOnTab(2))
        assertTrue(state.shouldRestoreOnTab(1))
        state.onRestored()
        assertFalse(state.shouldRestoreOnTab(1))

        // Home -> Player -> Home (same tab) closes player instead of preserving
        assertFalse(state.onLeavePlayerToTab(originTabId = 1, destinationTabId = 1))
        assertFalse(state.shouldRestoreOnTab(1))
    }

    @Test
    fun phonePlayerBarStaysSlimAndVolumeBrightnessSwipeDisabled() {
        val fsp = source("java/com/lagradost/cloudstream3/ui/player/FullScreenPlayer.kt")
        val gesture = source("java/com/lagradost/cloudstream3/ui/player/PlayerGestureHelper.kt")
        val lib = source("java/com/lagradost/cloudstream3/ui/library/LibraryFragment.kt")
        val vp = source("java/com/lagradost/cloudstream3/ui/library/ViewpagerAdapter.kt")
        val baseCompose = source("java/com/lagradost/cloudstream3/utils/BaseComposeFragment.kt")

        // Bottom time bar never thickens on scrub
        assertFalse(fsp.contains("phoneTiktokBar?.animate()?.scaleY(1f)"))
        // Volume/brightness swipe disabled on phone; single-tap clears previous touch action
        assertTrue(gesture.contains("currentLastTouchAction = null"))
        assertTrue(gesture.contains("Volume & brightness vertical swipes are disabled on phones"))
        // Library/Favorites disables stretch overscroll
        assertTrue(lib.contains("OVER_SCROLL_NEVER"))
        assertTrue(vp.contains("OVER_SCROLL_NEVER"))
        // BaseComposeFragment creates a fresh ComposeView (no stale keptComposeView black screen on Back)
        assertFalse(baseCompose.contains("keptComposeView"))
        // WarmPlayerHandoff never starts audio/playback on off-screen SurfaceTexture (zero audio blink)
        val warm = source("java/com/lagradost/cloudstream3/ui/player/WarmPlayerHandoff.kt")
        assertFalse(warm.contains("built.playWhenReady = true"))
        assertTrue(warm.contains("built.playWhenReady = false"))
    }
}
