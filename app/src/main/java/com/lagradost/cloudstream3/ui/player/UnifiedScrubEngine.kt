package com.lagradost.cloudstream3.ui.player

import kotlin.math.abs

/**
 * One scrubbing policy for TikTok/Shorts and the regular phone player.
 * Previews are exact. Releasing within [RELEASE_TOLERANCE_MS] of the last preview
 * continues from that decoded frame without another seek.
 */
internal object UnifiedScrubEngine {
    const val THROTTLE_MS = 33L
    const val RELEASE_TOLERANCE_MS = 150L
    const val TAP_TOLERANCE_MS = 30L
    const val SETTLE_MS = 800L

    fun delayUntilNext(issued: Boolean, lastSeekMs: Long, nowMs: Long): Long =
        if (!issued) 0L else (THROTTLE_MS - (nowMs - lastSeekMs)).coerceIn(0L, THROTTLE_MS)

    fun needsFinalSeek(
        currentPositionMs: Long,
        finalPositionMs: Long,
        toleranceMs: Long = TAP_TOLERANCE_MS,
    ): Boolean = abs(currentPositionMs - finalPositionMs.coerceAtLeast(0L)) > toleranceMs

    fun needsFinalSeek(
        currentPositionMs: Long,
        finalPositionMs: Long,
        afterPreview: Boolean,
    ): Boolean = needsFinalSeek(
        currentPositionMs,
        finalPositionMs,
        if (afterPreview) RELEASE_TOLERANCE_MS else TAP_TOLERANCE_MS,
    )

    /** While dragging, and until the player catches the released frame, only the finger owns the time text. */
    fun holdsDisplayedTime(
        scrubbing: Boolean,
        heldPositionMs: Long?,
        playerPositionMs: Long?,
        nowMs: Long,
        holdUntilMs: Long,
    ): Boolean {
        if (scrubbing) return true
        val held = heldPositionMs ?: return false
        if (nowMs >= holdUntilMs) return false
        if (playerPositionMs != null && abs(playerPositionMs - held) <= RELEASE_TOLERANCE_MS) return false
        return true
    }
}

/** Shared low-latency start thresholds. */
internal object PlaybackLoadControl {
    const val BUFFER_FOR_PLAYBACK_MS = 100
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 150
}
