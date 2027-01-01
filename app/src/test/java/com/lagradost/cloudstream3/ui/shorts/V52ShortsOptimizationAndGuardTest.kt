package com.lagradost.cloudstream3.ui.shorts

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive v52 regression & optimization test suite for TikTok/Shorts:
 * - Adaptive per-source EWMA speed & reliability scorer + exponential cooldown + auto-recovery
 * - SitePool speed-weight biasing toward fast sources
 * - 300ms cold-start disk reserve shield + dynamic worker boost when remainingAhead <= 10
 * - ExoPlayer pool cap, +-5s double-tap seek, gear pause/resume, scrub precision, no play triangle,
 *   freeze-frame guard, and CI workflow unit-test gate before APK release
 */
class V52ShortsOptimizationAndGuardTest {

    private fun readRepoFile(relPath: String): String {
        val candidates = listOf(
            File(relPath),
            File("../$relPath"),
            File("app/$relPath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun ewmaScorerBiasesFastReliableSourcesAndCoolsDownFailingOnes() {
        val scorer = ShortsSourceScorer()
        var now = 10_000L

        // Fast, reliable source
        repeat(4) { scorer.recordSuccess("FastSite", latencyMs = 600L, nowMs = now) }
        // Slow source
        repeat(4) { scorer.recordSuccess("SlowSite", latencyMs = 8_000L, nowMs = now) }

        assertTrue(scorer.isFastByLatency("FastSite"))
        assertFalse(scorer.isFastByLatency("SlowSite"))
        val fastMult = scorer.speedMultiplier("FastSite", now)
        val slowMult = scorer.speedMultiplier("SlowSite", now)
        assertTrue("FastSite ($fastMult) must outscore SlowSite ($slowMult)", fastMult > slowMult * 2.0)

        // Failing source enters exponential cooldown after 2+ failures and auto-recovers
        scorer.recordFailure("FlakySite", latencyMs = 9_000L, nowMs = now)
        assertFalse("1 failure should not cool down yet", scorer.isCoolingDown("FlakySite", now))

        scorer.recordFailure("FlakySite", latencyMs = 9_000L, nowMs = now)
        assertTrue("2 consecutive failures must trigger cooldown", scorer.isCoolingDown("FlakySite", now))
        assertEquals(ShortsSourceScorer.MIN_MULTIPLIER, scorer.speedMultiplier("FlakySite", now), 0.001)

        // Advance past 5s cooldown -> auto-recovers
        now += 5_500L
        assertFalse("Cooldown should expire cleanly", scorer.isCoolingDown("FlakySite", now))

        // Next failure doubles cooldown (10s)
        scorer.recordFailure("FlakySite", latencyMs = 9_000L, nowMs = now)
        assertTrue(scorer.isCoolingDown("FlakySite", now + 8_000L))
        assertFalse(scorer.isCoolingDown("FlakySite", now + 10_500L))

        // Success resets failure streak & cooldown immediately
        scorer.recordSuccess("FlakySite", latencyMs = 700L, nowMs = now + 11_000L)
        assertEquals(0, scorer.statsOf("FlakySite")!!.consecutiveFailures)
        assertFalse(scorer.isCoolingDown("FlakySite", now + 11_000L))
    }

    @Test
    fun sitePoolBiasesFastWeightedSourcesOverSlowOnes() {
        val pool = SitePool(
            sites = listOf("Fast", "Slow"),
            recycle = true,
            speedWeight = { if (it == "Fast") 2.4 else 0.3 },
        ) { null }

        var fastPicks = 0
        var slowPicks = 0
        repeat(400) {
            val picked = pool.take()!!
            if (picked == "Fast") fastPicks++ else slowPicks++
            pool.give(picked, SitePool.Answer.FOUND)
        }
        assertTrue("Fast ($fastPicks) should be picked significantly more than Slow ($slowPicks)", fastPicks > slowPicks * 2)
        assertTrue("Slow source ($slowPicks) should still get background turns", slowPicks > 0)
    }

    @Test
    fun coldStartReserveAndStarvationShieldWorkerBoostWork() {
        val timer = ShortsReserveTimer()
        // Cold start (empty feed): triggers at 300ms
        assertFalse(timer.shouldFill(ahead = 0, now = 1_000L, lastFresh = 1_000L, isEmpty = true))
        assertFalse(timer.shouldFill(ahead = 0, now = 1_250L, lastFresh = 1_000L, isEmpty = true))
        assertTrue(timer.shouldFill(ahead = 0, now = 1_300L, lastFresh = 1_000L, isEmpty = true))

        // Non-empty feed: respects 1500ms threshold
        timer.reset()
        assertFalse(timer.shouldFill(ahead = 0, now = 2_000L, lastFresh = 2_000L, isEmpty = false))
        assertFalse(timer.shouldFill(ahead = 0, now = 3_000L, lastFresh = 2_000L, isEmpty = false))
        assertTrue(timer.shouldFill(ahead = 0, now = 3_500L, lastFresh = 2_000L, isEmpty = false))

        // Starvation shield dynamically boosts workers when remainingAhead <= 10
        assertEquals(10, ShortsFeedFlow.activeWorkers(ahead = 5, isOpen = true))
        assertEquals(10, ShortsFeedFlow.activeWorkers(ahead = 10, isOpen = true))
        assertEquals(7, ShortsFeedFlow.activeWorkers(ahead = 15, isOpen = true))
        assertEquals(2, ShortsFeedFlow.activeWorkers(ahead = 25, isOpen = true))
        assertEquals(2, ShortsFeedFlow.activeWorkers(ahead = 3, isOpen = false))

        // Strict MediaCodec safety cap
        assertEquals(2, ShortsFeedFlow.MAX_PREPARED_PLAYERS)
    }

    @Test
    fun shortsPlayerInvariantsAndCiGuardrailHold() {
        val adapter = readRepoFile("app/src/main/java/com/lagradost/cloudstream3/ui/shorts/ShortsAdapter.kt")
        val itemLayout = readRepoFile("app/src/main/res/layout/item_short.xml")
        val workflow = readRepoFile(".github/workflows/build.yml")

        // ExoPlayer pool cap stays strictly bounded (PREPARED = 2)
        assertTrue(adapter.contains("private const val PREPARED = 2"))
        // Gear pauses on open and resumes only if it was playing
        assertTrue(adapter.contains("fun pauseForSources(): Boolean"))
        assertTrue(adapter.contains("fun finishSourcesPause(wasPlaying: Boolean)"))
        // Freeze-frame guard exists
        assertTrue(adapter.contains("fun freeze()"))
        // No visible center play triangle in item_short.xml
        assertFalse(itemLayout.contains("@+id/short_play_icon"))

        // Scrub release zero-freeze CLOSEST_SYNC policy (400ms skip tolerance for Shorts)
        assertEquals(
            androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC,
            com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine.shortsReleaseSeekParameters()
        )
        assertTrue(com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine.needsShortsReleaseSeek(true, 41_500L, 42_000L, true))
        assertFalse(com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine.needsShortsReleaseSeek(true, 41_650L, 42_000L, true))

        // CI guardrail: unit tests MUST run before Build APK / Create release in build.yml
        val testIdx = workflow.indexOf("testStableDebugUnitTest")
        val buildIdx = workflow.indexOf("assembleStableRelease")
        val releaseIdx = workflow.indexOf("gh release create")
        assertTrue("CI workflow must run testStableDebugUnitTest", testIdx >= 0)
        assertTrue("CI tests must run BEFORE assembleStableRelease", testIdx < buildIdx)
        assertTrue("assembleStableRelease must run BEFORE gh release create", buildIdx < releaseIdx)
    }
}
