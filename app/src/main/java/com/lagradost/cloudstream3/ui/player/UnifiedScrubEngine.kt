package com.lagradost.cloudstream3.ui.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.SeekParameters
import kotlin.math.abs

/**
 * One scrubbing policy for TikTok/Shorts and the regular phone player.
 * Drag previews snap to the closest keyframe. When releasing after a drag preview, playback continues directly
 * from the rendered frame on screen without jumping to a different timestamp.
 */
internal object UnifiedScrubEngine {
    const val THROTTLE_MS = 33L
    const val RELEASE_TOLERANCE_MS = 150L
    const val TAP_TOLERANCE_MS = 30L
    const val SETTLE_MS = 800L

    @UnstableApi
    fun dragSeekParameters(): SeekParameters = SeekParameters.CLOSEST_SYNC

    /** Direct taps and relative double-tap seeks remain exact. */
    @UnstableApi
    fun releaseSeekParameters(wasDrag: Boolean): SeekParameters =
        if (wasDrag) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT

    fun previewAvailable(previewIssued: Boolean, frameRendered: Boolean, playerReady: Boolean): Boolean =
        previewIssued && (frameRendered || playerReady)

    fun needsDragReleaseSeek(
        previewIssued: Boolean,
        previewRendered: Boolean,
        currentPositionMs: Long,
        fingerPositionMs: Long,
    ): Boolean {
        if (previewIssued && previewRendered && currentPositionMs >= 0L) return false
        return needsFinalSeek(currentPositionMs, fingerPositionMs, afterPreview = false)
    }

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

    /**
     * Resolves the exact resume position on scrub release:
     * - If a live preview frame was already rendered during drag ([afterPreview] && [renderedPositionMs] >= 0),
     *   return [renderedPositionMs] so playback continues from the EXACT frame visible on screen
     *   with zero backward/forward jump.
     * - Otherwise (e.g. a direct tap on the seekbar with no drag preview), return [fingerPositionMs].
     */
    fun resolveExactReleasePosition(
        afterPreview: Boolean,
        renderedPositionMs: Long,
        fingerPositionMs: Long,
    ): Long {
        val clampedFinger = fingerPositionMs.coerceAtLeast(0L)
        if (afterPreview && renderedPositionMs >= 0L) {
            return renderedPositionMs
        }
        return clampedFinger
    }

    /**
     * Returns true only when an additional seek is needed on release.
     * After a live drag preview with a valid rendered frame, we NEVER jump away from the visible frame.
     */
    fun needsReleaseSeek(
        afterPreview: Boolean,
        renderedPositionMs: Long,
        fingerPositionMs: Long,
    ): Boolean {
        if (afterPreview && renderedPositionMs >= 0L) return false
        return needsFinalSeek(renderedPositionMs, fingerPositionMs, afterPreview = false)
    }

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
