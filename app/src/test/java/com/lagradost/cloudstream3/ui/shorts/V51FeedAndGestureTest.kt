package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.ui.player.PlayerGestureHelper
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class V51FeedAndGestureTest {
    @Test
    fun twentyVideosAheadKeepAllWorkersActive() {
        assertEquals(20, ShortsFeedFlow.PREFETCH_AHEAD)
        assertTrue(ShortsFeedFlow.isHungry(12))
        assertTrue(ShortsFeedFlow.isHungry(19))
        assertFalse(ShortsFeedFlow.isHungry(20))
        assertTrue(ShortsFeedFlow.isDedicatedFastWorker(0))
        assertTrue(ShortsFeedFlow.isDedicatedFastWorker(1))
        assertFalse(ShortsFeedFlow.isDedicatedFastWorker(2))
    }

    @Test
    fun dedicatedWorkersWaitForNativeShortsWhileRegularSitesLoad() {
        val fast = setOf("fast1", "fast2")
        val pool = SitePool(
            listOf("regular1", "regular2", "fast1", "fast2"),
            now = { 0L },
            isFast = { it in fast },
            recycle = true,
        ) { null }
        val a = pool.take(fastOnly = true)!!
        val b = pool.take(fastOnly = true)!!
        assertEquals(fast, setOf(a, b))
        assertNull(pool.take(fastOnly = true))
        assertTrue(pool.take()!!.startsWith("regular"))
        pool.give(a, SitePool.Answer.FOUND)
        assertEquals(a, pool.take(fastOnly = true))

        val regularOnly = SitePool(listOf("regular"), now = { 0L }, recycle = true) { null }
        assertEquals("regular", regularOnly.take(fastOnly = true))
    }

    @Test
    fun recycledPoolNeverPermanentlyDropsSites() {
        var time = 0L
        val pool = SitePool(listOf("a"), now = { time }, recycle = true) { null }
        repeat(30) {
            val site = pool.take()
            assertEquals("a", site)
            pool.give(site!!, when (it % 3) {
                0 -> SitePool.Answer.DONE
                1 -> SitePool.Answer.BROKEN
                else -> SitePool.Answer.NOTHING
            })
            assertFalse(pool.isDone)
            time += 60_000L
        }
        assertEquals("a", pool.take())
        assertTrue(SitePool(emptyList(), recycle = true) { null }.isDone)
    }

    @Test
    fun reserveIsBoundedAndPrefersUnshownVideos() {
        val reserve = ShortsReserve<String>(key = { it })
        for (i in 1..55) reserve.put("v$i")
        assertEquals(50, reserve.snapshot().size)
        assertEquals("v6", reserve.snapshot().first())
        reserve.put("v6")
        assertEquals("v6", reserve.snapshot().last())

        val small = ShortsReserve<String>(key = { it })
        listOf("a", "b", "c", "d").forEach(small::put)
        assertEquals(listOf("d"), small.candidates(exclude = setOf("c"), seen = setOf("a", "b")))
        small.remove("d")
        assertEquals(emptyList<String>(), small.candidates(exclude = setOf("c"), seen = setOf("a", "b")))
        small.clear()
        assertTrue(small.snapshot().isEmpty())
    }

    @Test
    fun reserveStartsAfterOneAndHalfSecondsNearBottom() {
        val timer = ShortsReserveTimer()
        assertFalse(timer.shouldFill(2, 0, 0))
        assertFalse(timer.shouldFill(1, 100, 0))
        assertFalse(timer.shouldFill(0, 1599, 0))
        assertTrue(timer.shouldFill(0, 1600, 0))
        assertFalse(timer.shouldFill(0, 2000, 1800))
        assertTrue(timer.shouldFill(0, 3300, 1800))
        assertFalse(timer.shouldFill(3, 3400, 1800))
        assertFalse(timer.shouldFill(1, 3500, 1800))
    }

    @Test
    fun nativeDirectMp4SkipsProbeOnlyWhenKnownMetadataSatisfiesFilters() {
        fun check(
            native: Boolean = true,
            direct: Boolean = true,
            duration: Int? = 30,
            minQuality: Int = 0,
            vertical: Boolean? = true,
        ) = ShortsFeedFlow.canSkipNativeProbe(
            native = native, directMp4 = direct, duration = duration, exactDuration = true,
            maxSeconds = 300, minSeconds = 10, requireVertical = true, vertical = vertical,
            quality = 720, unknownQuality = -1, minQuality = minQuality, maxQuality = 1080,
        )
        assertTrue(check())
        assertFalse(check(native = false))
        assertFalse(check(direct = false))
        assertFalse(check(duration = null))
        assertFalse(check(duration = 400))
        assertFalse(check(duration = 5))
        assertFalse(check(minQuality = 1080))
        assertFalse(check(vertical = false))
    }

    @Test
    fun onlyClearlyHorizontalDragsStartSwipeSeeking() {
        assertTrue(PlayerGestureHelper.isHorizontalSeekDirection(200f, 20f))
        assertTrue(PlayerGestureHelper.isHorizontalSeekDirection(-200f, -20f))
        assertFalse(PlayerGestureHelper.isHorizontalSeekDirection(20f, -200f))
        assertFalse(PlayerGestureHelper.isHorizontalSeekDirection(-20f, 200f))
        assertFalse(PlayerGestureHelper.isHorizontalSeekDirection(100f, -100f))
        assertFalse(PlayerGestureHelper.isHorizontalSeekDirection(160f, 100f))
        assertFalse(PlayerGestureHelper.isHorizontalSeekDirection(0f, 0f))
        assertEquals(
            -1,
            PlayerGestureHelper.classifyFavoritesVerticalSwipe(dx = 20f, dy = -200f, minDistancePx = 48f)
        )
    }

    @Test
    fun feedReserveAndGenreDialogUseBackgroundAndBatchedWork() {
        fun source(path: String) = listOf(
            File("src/main/java/com/lagradost/cloudstream3/$path"),
            File("app/src/main/java/com/lagradost/cloudstream3/$path")
        ).first { it.exists() }.readText()

        val vm = source("ui/shorts/ShortsViewModel.kt")
        assertTrue(vm.contains("plus_shorts_reserve.json"))
        assertTrue(vm.contains("recycle = true"))
        assertTrue(vm.contains("fastOnly = ShortsDiversity.allowFastPreference(dedicated, dominated)"))
        assertTrue(vm.contains("fillFromReserve(reserveList)"))
        assertTrue(source("ui/shorts/ShortsShared.kt").contains("Dispatchers.IO"))
        val chips = source("ui/home/CategoryChips.kt")
        assertTrue(chips.contains("internal const val CHIP_RENDER_BATCH = 48"))
        assertTrue(chips.contains("setOnDismissListener { renderer.close() }"))
    }
}
