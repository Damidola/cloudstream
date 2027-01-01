package com.lagradost.cloudstream3.ui.player

import androidx.media3.exoplayer.SeekParameters
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V51PlayerTapsTest {
    private class Fixture {
        var now = 1_000L
        var pauses = 0
        var position = 60_000L
        private val tasks = mutableListOf<Pair<Long, Runnable>>()
        val controller = PhonePlayerTapController(
            clock = { now },
            schedule = { r, delay -> tasks.add((now + delay) to r) },
            unschedule = { r -> tasks.removeAll { it.second === r } },
            onSeek = { left -> position += if (left) -10_000L else 10_000L },
        )

        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val next = tasks.minByOrNull { it.first } ?: break
                if (next.first > end) break
                tasks.remove(next)
                now = next.first
                next.second.run()
            }
            now = end
        }

        fun down(x: Float) = controller.onDown(x, 1000, false)
        fun up(x: Float, locked: Boolean = false) =
            controller.onTap(x, 1000, locked) { pauses++ }

        fun tap(x: Float, hold: Long = 60L): Boolean {
            down(x)
            advance(hold)
            return up(x)
        }

        fun capturedTimers(): List<Runnable> = tasks.map { it.second }
    }

    @Test
    fun centerTapTogglesImmediatelyIncludingBoundaries() {
        for (x in listOf(350f, 500f, 650f)) {
            val f = Fixture()
            assertFalse(f.tap(x))
            assertEquals(1, f.pauses)
            assertTrue(f.capturedTimers().isEmpty())
            f.advance(80)
            f.tap(x)
            assertEquals(2, f.pauses)
            f.advance(1000)
            assertEquals(2, f.pauses)
            assertEquals(60_000L, f.position)
        }
    }

    @Test
    fun leftAndRightDoubleTapsAt200And260MillisecondsSeek() {
        for (gap in listOf(200L, 260L, 279L)) {
            for (left in listOf(true, false)) {
                val f = Fixture()
                f.tap(if (left) 30f else 970f)
                f.advance(gap)
                // The second finger starts before the timeout and lifts after it.
                val x = if (left) 330f else 670f
                f.down(x)
                f.advance(100)
                assertEquals(0, f.pauses)
                assertTrue(f.up(x))
                f.advance(1000)
                assertEquals(if (left) 50_000L else 70_000L, f.position)
                assertEquals(0, f.pauses)
            }
        }
    }

    @Test
    fun repeatedTapsContinueSeekingImmediatelyOnBothSides() {
        for (left in listOf(true, false)) {
            val f = Fixture()
            val x = if (left) 150f else 850f
            f.tap(x)
            f.advance(200)
            assertTrue(f.tap(x))
            for (n in 2..4) {
                f.advance(550)
                assertTrue(f.tap(x))
                assertEquals(60_000L + (if (left) -1 else 1) * n * 10_000L, f.position)
                assertEquals(0, f.pauses)
                assertTrue(f.capturedTimers().isEmpty())
            }
            f.advance(651)
            assertFalse(f.tap(x))
            f.advance(280)
            assertEquals(1, f.pauses)
            f.advance(1000)
            assertEquals(1, f.pauses)
        }
    }

    @Test
    fun singleSideTapTogglesExactlyOnceAfter280Milliseconds() {
        for (x in listOf(100f, 349f, 651f, 900f)) {
            val f = Fixture()
            assertFalse(f.tap(x))
            f.advance(279)
            assertEquals(0, f.pauses)
            f.advance(1)
            assertEquals(1, f.pauses)
            f.advance(1000)
            assertEquals(1, f.pauses)
            assertEquals(60_000L, f.position)
        }
    }

    @Test
    fun canceledTimerCannotRaceWithSecondTap() {
        val f = Fixture()
        f.tap(100f)
        val stale = f.capturedTimers().single()
        f.advance(260)
        f.down(200f)
        assertTrue(f.capturedTimers().isEmpty())
        stale.run()
        assertEquals(0, f.pauses)
        f.advance(80)
        assertTrue(f.up(200f))
        stale.run()
        f.advance(1000)
        assertEquals(0, f.pauses)
        assertEquals(50_000L, f.position)
    }

    @Test
    fun swipePinchOrCancellationClearsPendingTapsAndChains() {
        val f = Fixture()
        f.tap(100f)
        val stale = f.capturedTimers().single()
        f.advance(100)
        f.down(100f)
        f.controller.reset()
        stale.run()
        f.advance(1000)
        assertEquals(0, f.pauses)
        assertEquals(60_000L, f.position)

        f.tap(900f)
        f.advance(100)
        f.tap(900f)
        assertEquals(70_000L, f.position)
        f.controller.reset()
        f.advance(100)
        assertFalse(f.tap(900f))
        f.advance(280)
        assertEquals(1, f.pauses)
        assertEquals(70_000L, f.position)
    }

    @Test
    fun oppositeSidesDoNotFormADoubleTapAndCenterRemainsImmediate() {
        val f = Fixture()
        f.tap(100f)
        f.advance(100)
        assertFalse(f.tap(900f))
        assertEquals(1, f.pauses)
        assertEquals(60_000L, f.position)
        f.advance(280)
        assertEquals(2, f.pauses)

        f.tap(900f)
        f.advance(100)
        f.tap(900f)
        assertEquals(70_000L, f.position)
        f.advance(100)
        assertFalse(f.tap(500f))
        assertEquals(3, f.pauses)
        f.advance(100)
        assertFalse(f.tap(900f))
        f.advance(280)
        assertEquals(4, f.pauses)
        assertEquals(70_000L, f.position)
    }

    @Test
    fun lateTapAfterSingleTapStartsNewIndependentTap() {
        val f = Fixture()
        f.tap(100f)
        f.advance(281)
        assertEquals(1, f.pauses)
        assertFalse(f.tap(100f))
        assertEquals(1, f.pauses)
        f.advance(280)
        assertEquals(2, f.pauses)
        assertEquals(60_000L, f.position)
    }

    @Test
    fun lockedPlayerDoesNotSeek() {
        val f = Fixture()
        f.tap(100f)
        f.advance(100)
        f.controller.onDown(100f, 1000, true)
        assertFalse(f.up(100f, locked = true))
        f.advance(1000)
        assertEquals(60_000L, f.position)
        assertEquals(1, f.pauses)
    }

    private fun source(path: String): String =
        listOf(File("src/main/java/com/lagradost/cloudstream3/ui/$path"),
            File("app/src/main/java/com/lagradost/cloudstream3/ui/$path"))
            .first { it.exists() }.readText()

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun shortsRelativeSeekIsBoundedAndManualScrubbingRemainsExact() {
        val p = UnifiedScrubEngine.shortsDoubleTapSeekParameters()
        assertEquals(500_000L, p.toleranceBeforeUs)
        assertEquals(500_000L, p.toleranceAfterUs)
        assertEquals(SeekParameters.CLOSEST_SYNC, UnifiedScrubEngine.shortsReleaseSeekParameters())
        val shorts = source("shorts/ShortsAdapter.kt")
        val seek = shorts.substringAfter("private fun seekByDoubleTap").substringBefore("/** Two touches like it")
        assertTrue(seek.indexOf("p.setSeekParameters(fastSeek)") < seek.indexOf("p.seekTo(target)"))
        assertTrue(seek.indexOf("p.seekTo(target)") < seek.indexOf("p.setSeekParameters(engine.shortsReleaseSeekParameters())"))
        assertFalse(seek.contains("setScrubbingModeEnabled"))
    }

    @Test
    fun gestureAndTitleIntegrationAreConnected() {
        val gesture = source("player/PlayerGestureHelper.kt")
        assertTrue(gesture.contains("phoneTaps.onDown(currentTouch.x, view.width, isLocked)"))
        assertTrue(gesture.contains("if (isLayout(PHONE) && currentTouchAction != null)"))
        assertTrue(gesture.contains("isLayout(PHONE) && doubleTapEnabled && event.pointerCount >= 2"))
        val full = source("player/FullScreenPlayer.kt")
        assertTrue(full.contains("val visible = phoneTitleRequested && orientation != Configuration.ORIENTATION_LANDSCAPE"))
        assertTrue(full.contains("updatePhoneTitleVisibility(newConfig.orientation)"))
        assertTrue(source("player/GeneratorPlayer.kt").contains("setPhoneTitleRequested(showPhoneTitle)"))
    }
}
