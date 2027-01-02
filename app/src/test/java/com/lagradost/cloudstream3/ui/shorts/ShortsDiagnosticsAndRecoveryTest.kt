package com.lagradost.cloudstream3.ui.shorts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ShortsDiagnosticsAndRecoveryTest {

    @Before
    fun setUp() {
        ShortsDiagnostics.clearAllForTest()
    }

    @Test
    fun sitePoolAddSitesDynamicallyAddsLatePluginsWithoutDuplicates() {
        val pool = SitePool(
            sites = listOf("BdsmPorn", "Semyana"),
            recycle = true,
            isFast = { it == "OnlyTik" || it == "TikPinay" },
        ) { null }

        assertEquals(2, pool.addSites(listOf("BdsmPorn", "OnlyTik", "TikPinay", "OnlyTik")))
        assertEquals(0, pool.addSites(listOf("OnlyTik", "Semyana")))

        val fast = pool.take(preferFast = true, fastOnly = true)
        assertTrue(fast == "OnlyTik" || fast == "TikPinay")
    }

    @Test
    fun unknownDurationNeverDroppedByFilterLimit() {
        assertTrue(ShortsFilter.mayFit(seconds = null, isExact = true, limit = 180, minLimit = 10))
        assertTrue(ShortsFilter.mayFit(seconds = null, isExact = false, limit = 60, minLimit = 30))
        assertFalse(ShortsFilter.mayFit(seconds = 540, isExact = true, limit = 180, minLimit = 10))
        assertTrue(ShortsFilter.mayFit(seconds = 90, isExact = true, limit = 180, minLimit = 10))
    }

    @Test
    fun diagnosticsRingBufferCapsAtMaxLinesAndSummarizesSites() {
        for (i in 1..(ShortsDiagnostics.MAX_LINES + 50)) {
            ShortsDiagnostics.log("event-$i")
        }
        val report = ShortsDiagnostics.buildReport(null)
        assertTrue(report.contains("Events (" + ShortsDiagnostics.MAX_LINES + ")"))
        assertFalse(report.contains("event-1\n"))
        assertTrue(report.contains("event-" + (ShortsDiagnostics.MAX_LINES + 50)))

        val st = ShortsDiagnostics.stats("OnlyTik")
        st.attempts.incrementAndGet()
        st.cardsLoaded.addAndGet(12)
        st.filteredDuration.addAndGet(3)
        st.filteredProbeFail.addAndGet(2)
        ShortsDiagnostics.recordErrorText("OnlyTik", "SocketTimeoutException: timeout")
        ShortsDiagnostics.fallbackActive = true
        ShortsDiagnostics.fallbackReason = "выбранные сайты не дали видео -> все Shorts (10)"

        val ui = ShortsDiagnostics.formatUiSummary()
        assertTrue(ui.contains("Автопереключение"))
        assertTrue(ui.contains("OnlyTik"))
        assertTrue(ui.contains("cards=12"))
        assertTrue(ui.contains("dur:3"))
        assertTrue(ui.contains("probe:2"))
        assertTrue(ui.contains("SocketTimeoutException"))
    }
}
