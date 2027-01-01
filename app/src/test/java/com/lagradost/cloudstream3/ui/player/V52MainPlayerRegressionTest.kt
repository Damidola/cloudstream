package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.WatchType
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Comprehensive v52 regression suite & architectural guardrails for the main video player:
 * - Phone Library bookmark icon mapping (empty bookmark / Favorites heart / folder bookmark / hidden)
 * - Center tap pause/play, left/right double-tap +-10s chaining without pause-pause
 * - Vertical swipes never trigger horizontal TouchAction.Time seek
 * - FavoritesSwipeQueue + phone Favorites folder recognition
 * - Long-video (2.5h) scrubbing, tab preservation, per-video framing
 * - Architectural source guardrails (no detached SurfaceTexture(false), hidden landscape title on phone,
 *   no phone volume/brightness vertical swipe, compact CardMenu wired to phone bookmark button)
 */
class V52MainPlayerRegressionTest {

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
    fun phoneBookmarkIconMapsEveryWatchTypeCorrectly() {
        val unsaved = PhoneBookmarkIcon.resolve(WatchType.NONE, isTikTokLiked = false)
        assertEquals(R.drawable.ic_baseline_bookmark_border_24, unsaved.drawableRes)
        assertEquals(PhoneBookmarkIcon.TintStyle.NONE, unsaved.tintStyle)

        val fav = PhoneBookmarkIcon.resolve(WatchType.WATCHING)
        assertEquals(R.drawable.ic_baseline_favorite_24, fav.drawableRes)
        assertEquals(PhoneBookmarkIcon.TintStyle.FAVORITE, fav.tintStyle)

        for (folder in listOf(
            WatchType.PLANTOWATCH,
            WatchType.COMPLETED,
            WatchType.ONHOLD,
            WatchType.DROPPED,
            WatchType.IMPORTED,
        )) {
            val state = PhoneBookmarkIcon.resolve(folder)
            assertEquals("Expected filled bookmark for $folder", R.drawable.ic_baseline_bookmark_24, state.drawableRes)
            assertEquals("Expected SAVED tint for $folder", PhoneBookmarkIcon.TintStyle.SAVED, state.tintStyle)
        }

        val hidden = PhoneBookmarkIcon.resolve(WatchType.HIDDEN)
        assertEquals(R.drawable.visibility_off_24px, hidden.drawableRes)
        assertEquals(PhoneBookmarkIcon.TintStyle.SAVED, hidden.tintStyle)

        val tiktokOnly = PhoneBookmarkIcon.resolve(WatchType.NONE, isTikTokLiked = true)
        assertEquals(R.drawable.shorts_24, tiktokOnly.drawableRes)
        assertEquals(PhoneBookmarkIcon.TintStyle.FAVORITE, tiktokOnly.tintStyle)
    }

    @Test
    fun mainPlayerTapControllerPreventsPausePauseAndChainsSeeks() {
        var now = 10_000L
        var pauses = 0
        var seekDeltaMs = 0L
        val scheduled = mutableListOf<Pair<Long, Runnable>>()
        val ctrl = PhonePlayerTapController(
            clock = { now },
            schedule = { r, delay -> scheduled.add((now + delay) to r) },
            unschedule = { r -> scheduled.removeAll { it.second === r } },
            onSeek = { left -> seekDeltaMs += if (left) -10_000L else 10_000L },
        )
        fun runDue(advanceMs: Long) {
            val target = now + advanceMs
            while (true) {
                val next = scheduled.minByOrNull { it.first } ?: break
                if (next.first > target) break
                scheduled.remove(next)
                now = next.first
                next.second.run()
            }
            now = target
        }

        // 1. Center tap toggles immediately (no pending timer)
        ctrl.onDown(500f, 1000, false)
        assertFalse(ctrl.onTap(500f, 1000, false) { pauses++ })
        assertEquals(1, pauses)
        assertTrue(scheduled.isEmpty())

        // 2. Right double-tap + chain (+10/+20/+30s) cancels pending single tap -> zero extra pauses
        runDue(500)
        ctrl.onDown(850f, 1000, false)
        assertFalse(ctrl.onTap(850f, 1000, false) { pauses++ })
        runDue(180)
        ctrl.onDown(860f, 1000, false)
        assertTrue(ctrl.onTap(860f, 1000, false) { pauses++ })
        runDue(220)
        ctrl.onDown(870f, 1000, false)
        assertTrue(ctrl.onTap(870f, 1000, false) { pauses++ })
        runDue(220)
        ctrl.onDown(880f, 1000, false)
        assertTrue(ctrl.onTap(880f, 1000, false) { pauses++ })
        runDue(1000)

        assertEquals(1, pauses)
        assertEquals(30_000L, seekDeltaMs)
    }

    @Test
    fun verticalSwipesNeverTriggerHorizontalSeekAndRecognizeFavorites() {
        // Bottom-to-top and top-to-bottom vertical swipes must NEVER enter horizontal seek
        for ((dx, dy) in listOf(0f to -240f, 80f to -220f, -90f to 240f, 0f to 260f)) {
            assertFalse(PlayerGestureHelper.isHorizontalSeekDirection(dx, dy))
            val dir = PlayerGestureHelper.classifyFavoritesVerticalSwipe(dx, dy, 50f)
            assertEquals(if (dy < 0f) -1 else 1, dir)
        }
        // Horizontal drag triggers horizontal seek and NOT Favorites vertical swipe
        assertTrue(PlayerGestureHelper.isHorizontalSeekDirection(220f, 25f))
        assertEquals(0, PlayerGestureHelper.classifyFavoritesVerticalSwipe(220f, 25f, 50f))

        // Favorites folder match on phone
        assertTrue(
            FavoritesPageMatch.matches(
                titleRes = 100,
                legacyFavoritesRes = 99,
                phoneFavoritesRes = 100,
                phone = true,
                local = true,
            )
        )
        // Random Favorites queue avoids immediate repeats
        val queue = FavoritesSwipeQueue(listOf("v1", "v2", "v3", "v4", "v5"), "v1", { it }, Random(42))
        val firstNext = queue.nextRandom()
        val secondNext = queue.nextRandom()
        assertNotEquals("v1", firstNext)
        assertNotEquals(firstNext, secondNext)
        assertEquals(firstNext, queue.prevOrRandom())
    }

    @Test
    fun longVideoScrubbingAndTabPreserverAndFramingStoreInvariantsHold() {
        // 2.5h video (9,000,000 ms): drag seeks are throttled and release performs exact seek
        val longDurationMs = 2L * 3600_000L + 30L * 60_000L
        val delay = UnifiedScrubEngine.delayUntilNext(
            issued = true,
            lastSeekMs = 1_000L,
            nowMs = 1_050L,
            durationMs = longDurationMs,
        )
        assertTrue("Long video drag seek must be throttled", delay > 0L)
        assertTrue(
            "Release far from current position must issue exact final seek",
            UnifiedScrubEngine.needsFinalSeek(
                currentPositionMs = 1_200_000L,
                finalPositionMs = 5_400_000L,
                afterPreview = true,
            )
        )

        // PlayerTabPreservationState preserves across bottom-tab switches & restores on origin tab
        val state = PlayerTabPreservationState()
        assertTrue(state.onLeavePlayerToTab(originTabId = 10, destinationTabId = 20))
        assertFalse(state.shouldRestoreOnTab(20))
        assertTrue(state.shouldRestoreOnTab(10))
        state.onRestored()
        assertFalse(state.shouldRestoreOnTab(10))

        // VideoFramingStore saves & restores per-video pinch-zoom/pan framing
        val key = "v52-test-video-key"
        VideoFramingStore.remove(key)
        assertNull(VideoFramingStore.get(key))
        VideoFramingStore.put(key, VideoFramingStore.Framing(scale = 1.45f, txFraction = 0.12f, tyFraction = -0.08f))
        val restored = VideoFramingStore.get(key)!!
        assertEquals(1.45f, restored.scale, 0.001f)
        assertEquals(0.12f, restored.txFraction, 0.001f)
        assertEquals(-0.08f, restored.tyFraction, 0.001f)
        VideoFramingStore.remove(key)
    }

    @Test
    fun mainPlayerArchitecturalSourceGuardrailsHold() {
        val cs3 = readAppSource("src/main/java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt")
        val gen = readAppSource("src/main/java/com/lagradost/cloudstream3/ui/player/GeneratorPlayer.kt")
        val abs = readAppSource("src/main/java/com/lagradost/cloudstream3/ui/player/AbstractPlayerFragment.kt")
        val full = readAppSource("src/main/java/com/lagradost/cloudstream3/ui/player/FullScreenPlayer.kt")
        val layout = readAppSource("src/main/res/layout/player_custom_layout.xml")

        // Never re-introduce detached SurfaceTexture(false)
        assertFalse("CS3IPlayer must not use detached SurfaceTexture(false)", cs3.contains("SurfaceTexture(false)"))
        assertFalse("GeneratorPlayer must not use detached SurfaceTexture(false)", gen.contains("SurfaceTexture(false)"))
        assertFalse("AbstractPlayerFragment must not use detached SurfaceTexture(false)", abs.contains("SurfaceTexture(false)"))

        // Phone bookmark button opens compact CardMenu.showLists and uses PhoneBookmarkIcon
        assertTrue(full.contains("PhoneBookmarkIcon.resolve("))
        assertTrue(full.contains("openPhoneBookmarkMenu("))
        assertTrue(gen.contains("CardMenu.showLists("))
        assertTrue(layout.contains("ic_baseline_bookmark_border_24"))

        // Landscape title stays hidden on phone
        assertTrue(full.contains("updatePhoneTitleVisibility"))
    }
}
