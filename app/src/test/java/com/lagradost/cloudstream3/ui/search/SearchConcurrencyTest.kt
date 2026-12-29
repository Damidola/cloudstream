package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchConcurrencyTest {
    private val highEnd = SearchConcurrency.DeviceProfile(
        cores = 8, totalRamMb = 12_288, isLowRam = false
    )
    private val midRange = SearchConcurrency.DeviceProfile(
        cores = 6, totalRamMb = 4_096, isLowRam = false
    )
    private val lowRam = SearchConcurrency.DeviceProfile(
        cores = 4, totalRamMb = 2_048, isLowRam = true
    )

    @Test
    fun highEndFastWifiUsesHighConcurrency() {
        val n = SearchConcurrency.compute(highEnd, SearchConcurrency.NetworkTier.FAST_UNMETERED)
        assertEquals(20, n)
    }

    @Test
    fun highEndRegularWifiUses16() {
        val n = SearchConcurrency.compute(highEnd, SearchConcurrency.NetworkTier.UNMETERED)
        assertEquals(16, n)
    }

    @Test
    fun lowRamDeviceStaysWithinSafeCeiling() {
        val wifi = SearchConcurrency.compute(lowRam, SearchConcurrency.NetworkTier.FAST_UNMETERED)
        val slow = SearchConcurrency.compute(lowRam, SearchConcurrency.NetworkTier.SLOW)
        assertTrue("low-RAM Wi-Fi should be <= 10, was $wifi", wifi <= 10)
        assertTrue("low-RAM slow link should be >= 4, was $slow", slow >= 4)
        assertTrue("slow link should be lower than Wi-Fi", slow < wifi)
    }

    @Test
    fun cellularScalesBelowWifi() {
        val wifi = SearchConcurrency.compute(midRange, SearchConcurrency.NetworkTier.UNMETERED)
        val fastCell = SearchConcurrency.compute(midRange, SearchConcurrency.NetworkTier.FAST_CELLULAR)
        val cell = SearchConcurrency.compute(midRange, SearchConcurrency.NetworkTier.CELLULAR)
        val slow = SearchConcurrency.compute(midRange, SearchConcurrency.NetworkTier.SLOW)
        assertTrue(wifi > fastCell && fastCell > cell && cell > slow)
    }

    @Test
    fun adaptiveFeedbackReducesOnTimeoutsAndSlowResponses() {
        val baseline = SearchConcurrency.compute(highEnd, SearchConcurrency.NetworkTier.UNMETERED)
        val degraded = SearchConcurrency.compute(
            highEnd,
            SearchConcurrency.NetworkTier.UNMETERED,
            SearchConcurrency.SearchFeedback(medianMs = 4_500, timeoutRatio = 0.5f, sampleCount = 10)
        )
        assertTrue("degraded ($degraded) should be lower than baseline ($baseline)", degraded < baseline)
    }

    @Test
    fun adaptiveFeedbackIncreasesOnFastHealthyResponses() {
        val baseline = SearchConcurrency.compute(highEnd, SearchConcurrency.NetworkTier.UNMETERED)
        val boosted = SearchConcurrency.compute(
            highEnd,
            SearchConcurrency.NetworkTier.UNMETERED,
            SearchConcurrency.SearchFeedback(medianMs = 700, timeoutRatio = 0.05f, sampleCount = 12)
        )
        assertTrue("boosted ($boosted) should exceed baseline ($baseline)", boosted > baseline)
        assertTrue("boosted ($boosted) should not exceed 24", boosted <= 24)
    }

    @Test
    fun manualOverrideIsPreserved() {
        assertEquals(8, SearchConcurrency.effective(8, context = null))
        assertEquals(1, SearchConcurrency.effective(1, context = null))
        assertTrue(SearchConcurrency.effective(SearchConcurrency.AUTO, context = null) >= 4)
    }
}
