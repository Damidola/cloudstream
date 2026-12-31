package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.ui.search.PluginSiteBrowserDialog
import com.lagradost.cloudstream3.ui.search.SourceOrder
import com.lagradost.cloudstream3.ui.search.SourceSort
import org.junit.Assert.assertEquals
import org.junit.Test

class V40BehaviorTest {
    @Test
    fun fastStartBufferAndAbrConstantsAreTuned() {
        assertEquals(100, CS3IPlayer.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(150, CS3IPlayer.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertEquals(1_500, CS3IPlayer.MIN_BUFFER_MS)
        assertEquals(30_000, CS3IPlayer.MAX_BUFFER_MS)
        assertEquals(700_000L, CS3IPlayer.INITIAL_BITRATE_ESTIMATE_BPS)
        assertEquals(2_000, CS3IPlayer.FAST_ABR_QUALITY_INCREASE_MS)
        assertEquals(3_200L, WarmPlayerHandoff.MAX_PREWARM_WAIT_MS)
    }

    @Test
    fun fastestSearchKeepsFirstThreePluginsPinnedInArrivalOrder() {
        val arrival = linkedMapOf(
            "fast1" to 3L,
            "fast2" to 2L,
            "fast3" to 1L,
            "slower4" to 500L,
            "slower5" to 900L,
        )
        assertEquals(
            listOf("fast1", "fast2", "fast3", "slower4", "slower5"),
            SourceOrder.sorted(arrival, isLoading = true, sort = SourceSort.FASTEST, order = emptyList())
        )
    }

    @Test
    fun siteBrowserAccumulatesAtLeastTwelvePostFilterVideos() {
        assertEquals(12, PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS)
    }
}
