package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.ui.settings.testing.ImmutableTestResult
import com.lagradost.cloudstream3.ui.settings.testing.ProviderErrorReport
import com.lagradost.cloudstream3.ui.settings.testing.SortProviderTests
import com.lagradost.cloudstream3.utils.TestingUtils.Problem
import com.lagradost.cloudstream3.utils.TestingUtils.TestResultProvider
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class V33BehaviorTest {
    @Test
    fun onlyIntermediateShortsPositionsAreRestored() {
        assertEquals(12_345L, ShortsPositions.resumable(12_345L, 60_000L))
        assertNull(ShortsPositions.resumable(0L, 60_000L))
        assertNull(ShortsPositions.resumable(500L, 60_000L))
        assertNull(ShortsPositions.resumable(59_900L, 60_000L))
        assertNull(ShortsPositions.resumable(20_000L, 60_000L, ended = true))
        assertEquals(20_000L, ShortsPositions.resumable(20_000L, -1L))
    }

    @Test
    fun failedProvidersAreFirstAndRemainAlphabetical() {
        fun item(name: String, result: TestResultProvider? = null, loading: Boolean = false) =
            ImmutableTestResult(name, "en", null, Uuid.random(), isLoading = loading, result = result)
        val passed = TestResultProvider(true, null)
        val failed = TestResultProvider(false, Exception("Connection refused"), Problem.VIDEO)
        val list = listOf(
            item("Alpha", passed),
            item("Zulu", failed),
            item("Beta"),
            item("Gamma", loading = true),
            item("Delta", failed),
        )
        assertEquals(
            listOf("Delta", "Zulu", "Gamma", "Beta", "Alpha"),
            list.sortedWith(SortProviderTests()).map { it.name }
        )
        val report = ProviderErrorReport.format(
            listOf(ProviderErrorReport.Failure("Delta", "en", failed))
        )
        assertTrue(report.contains("Provider test errors (1)"))
        assertTrue(report.contains("Delta (en)"))
        assertTrue(report.contains("Connection refused"))
    }
}
