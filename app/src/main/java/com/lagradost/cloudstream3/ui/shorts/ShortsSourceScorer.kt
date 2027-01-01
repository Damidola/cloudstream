package com.lagradost.cloudstream3.ui.shorts

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Adaptive per-source EWMA latency & reliability scorer for TikTok/Shorts feed workers.
 * Fast, high-success sources get higher selection weight so the front of the queue stays full;
 * slow or failing sources enter exponential backoff cooldown and auto-recover cleanly.
 */
class ShortsSourceScorer(
    private val latencyAlpha: Double = 0.35,
    private val successAlpha: Double = 0.30,
) {
    companion object {
        const val DEFAULT_LATENCY_MS = 2_500.0
        const val FAST_LATENCY_MS = 2_200.0
        const val BASE_COOLDOWN_MS = 5_000L
        const val MAX_COOLDOWN_MS = 60_000L
        const val MIN_MULTIPLIER = 0.25
        const val MAX_MULTIPLIER = 2.5
    }

    data class Stats(
        val ewmaLatencyMs: Double = DEFAULT_LATENCY_MS,
        val ewmaSuccess: Double = 0.75,
        val samples: Int = 0,
        val consecutiveFailures: Int = 0,
        val cooldownUntilMs: Long = 0L,
    )

    private val table = ConcurrentHashMap<String, Stats>()

    fun statsOf(site: String): Stats? = table[site]

    fun recordSuccess(site: String, latencyMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val safeLatency = latencyMs.coerceIn(50L, 30_000L).toDouble()
        table.compute(site) { _, prev ->
            if (prev == null) {
                Stats(
                    ewmaLatencyMs = safeLatency,
                    ewmaSuccess = 0.85,
                    samples = 1,
                    consecutiveFailures = 0,
                    cooldownUntilMs = 0L,
                )
            } else {
                Stats(
                    ewmaLatencyMs = latencyAlpha * safeLatency + (1.0 - latencyAlpha) * prev.ewmaLatencyMs,
                    ewmaSuccess = successAlpha * 1.0 + (1.0 - successAlpha) * prev.ewmaSuccess,
                    samples = prev.samples + 1,
                    consecutiveFailures = 0,
                    cooldownUntilMs = 0L,
                )
            }
        }
    }

    fun recordFailure(site: String, latencyMs: Long = 5_000L, nowMs: Long = System.currentTimeMillis()) {
        val safeLatency = latencyMs.coerceIn(100L, 30_000L).toDouble()
        table.compute(site) { _, prev ->
            val base = prev ?: Stats()
            val fails = base.consecutiveFailures + 1
            val cooldown = if (fails >= 2) {
                val shift = (fails - 2).coerceAtMost(5)
                min(MAX_COOLDOWN_MS, BASE_COOLDOWN_MS shl shift)
            } else 0L
            Stats(
                ewmaLatencyMs = latencyAlpha * safeLatency + (1.0 - latencyAlpha) * base.ewmaLatencyMs,
                ewmaSuccess = successAlpha * 0.0 + (1.0 - successAlpha) * base.ewmaSuccess,
                samples = base.samples + 1,
                consecutiveFailures = fails,
                cooldownUntilMs = if (cooldown > 0L) nowMs + cooldown else base.cooldownUntilMs,
            )
        }
    }

    fun isCoolingDown(site: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val stats = table[site] ?: return false
        return stats.cooldownUntilMs > nowMs
    }

    fun isFastByLatency(site: String): Boolean {
        val stats = table[site] ?: return false
        return stats.samples >= 2 && stats.ewmaLatencyMs <= FAST_LATENCY_MS && stats.ewmaSuccess >= 0.55
    }

    /**
     * Selection weight multiplier in [MIN_MULTIPLIER, MAX_MULTIPLIER].
     * Cooling-down sources drop to MIN_MULTIPLIER until their cooldown expires, then auto-recover.
     */
    fun speedMultiplier(site: String, nowMs: Long = System.currentTimeMillis()): Double {
        val stats = table[site] ?: return 1.0
        if (stats.cooldownUntilMs > nowMs) return MIN_MULTIPLIER
        val speedFactor = (DEFAULT_LATENCY_MS / stats.ewmaLatencyMs.coerceAtLeast(250.0)).coerceIn(0.35, 2.2)
        val reliabilityFactor = (0.35 + 0.9 * stats.ewmaSuccess).coerceIn(0.35, 1.25)
        return (speedFactor * reliabilityFactor).coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER)
    }

    fun reset() {
        table.clear()
    }
}
