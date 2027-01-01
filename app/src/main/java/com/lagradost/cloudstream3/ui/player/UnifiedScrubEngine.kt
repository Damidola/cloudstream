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

    /** Direct taps and relative double-tap seeks remain exact for legacy callers. */
    @UnstableApi
    fun releaseSeekParameters(wasDrag: Boolean): SeekParameters =
        if (wasDrag) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT

    /** Regular player fast-seek & scrub-release uses CLOSEST_SYNC so MediaCodec never stalls decoding inter-frames. */
    @UnstableApi
    fun regularReleaseSeekParameters(): SeekParameters = SeekParameters.CLOSEST_SYNC

    fun previewAvailable(previewIssued: Boolean, frameRendered: Boolean, playerReady: Boolean): Boolean =
        previewIssued && (frameRendered || playerReady)

    /** Long videos (> 3 min) get fewer drag seeks so CDNs are not flooded with Range requests */
    const val LONG_VIDEO_MS = 180_000L
    const val LONG_DRAG_THROTTLE_MS = 220L
    const val MIN_PREVIEW_TOLERANCE_MS = 2_500L
    const val MAX_PREVIEW_TOLERANCE_MS = 5_000L

    fun dragThrottleMs(durationMs: Long): Long =
        if (durationMs > LONG_VIDEO_MS) LONG_DRAG_THROTTLE_MS else THROTTLE_MS

    fun delayUntilNext(issued: Boolean, lastSeekMs: Long, nowMs: Long, durationMs: Long): Long {
        if (!issued) return 0L
        val throttle = dragThrottleMs(durationMs)
        return (throttle - (nowMs - lastSeekMs)).coerceIn(0L, throttle)
    }

    /** How far the rendered preview may be from the finger (keyframe snap) and still count as arrived */
    fun previewToleranceMs(durationMs: Long): Long =
        maxOf(MIN_PREVIEW_TOLERANCE_MS, durationMs / 100).coerceAtMost(MAX_PREVIEW_TOLERANCE_MS)

    /** The preview really shows the place under the finger */
    fun previewArrived(renderedPositionMs: Long, fingerPositionMs: Long, durationMs: Long): Boolean =
        renderedPositionMs >= 0L &&
            abs(renderedPositionMs - fingerPositionMs.coerceAtLeast(0L)) <= previewToleranceMs(durationMs)

    /**
     * @param playerReady the player is STATE_READY (not buffering, idle or ended)
     */
    fun needsDragReleaseSeek(
        previewIssued: Boolean,
        previewRendered: Boolean,
        currentPositionMs: Long,
        fingerPositionMs: Long,
        playerReady: Boolean = true,
        durationMs: Long = 0L,
    ): Boolean {
        // A drag preview was asked for and the player is already at (or seeking to) that keyframe:
        // seeking again, even while it is still buffering that frame, flushes the decoder and
        // freezes the picture for a moment. Only a preview that never arrived near the finger seeks.
        if (previewIssued && previewArrived(currentPositionMs, fingerPositionMs, durationMs)) return false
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
        durationMs: Long = 0L,
    ): Long {
        val clampedFinger = fingerPositionMs.coerceAtLeast(0L)
        // Only the frame that really arrived near the finger is kept; a stale frame is not the target
        if (afterPreview && previewArrived(renderedPositionMs, clampedFinger, durationMs)) {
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
        playerReady: Boolean = true,
        durationMs: Long = 0L,
    ): Boolean {
        if (afterPreview && playerReady && previewArrived(renderedPositionMs, fingerPositionMs, durationMs)) {
            return false
        }
        return needsFinalSeek(renderedPositionMs, fingerPositionMs, afterPreview = false)
    }

    /** Relative Shorts double-tap seeks may use a nearby keyframe, at most 500 ms away.
     * Manual scrubbing release keeps its own exact seek parameters. */
    const val SHORTS_DOUBLE_TAP_SYNC_TOLERANCE_US = 500_000L

    @UnstableApi
    fun shortsDoubleTapSeekParameters(): SeekParameters =
        SeekParameters(SHORTS_DOUBLE_TAP_SYNC_TOLERANCE_US, SHORTS_DOUBLE_TAP_SYNC_TOLERANCE_US)

    /**
     * Shorts drag and release both use CLOSEST_SYNC so fast sliding never stalls MediaCodec
     * decoding inter-frames; if the rendered preview is already within 400ms, skip any redundant seek.
     */
    const val SHORTS_RELEASE_TOLERANCE_MS = 400L

    @UnstableApi
    fun shortsReleaseSeekParameters(): SeekParameters = SeekParameters.CLOSEST_SYNC

    fun shortsPreviewNearFinger(renderedPositionMs: Long, fingerPositionMs: Long): Boolean =
        renderedPositionMs >= 0L &&
            abs(renderedPositionMs - fingerPositionMs.coerceAtLeast(0L)) <= SHORTS_RELEASE_TOLERANCE_MS

    fun needsShortsReleaseSeek(
        previewRendered: Boolean,
        renderedPositionMs: Long,
        fingerPositionMs: Long,
        playerReady: Boolean = true,
    ): Boolean = !(previewRendered && playerReady &&
        shortsPreviewNearFinger(renderedPositionMs, fingerPositionMs))

    fun resolveShortsReleasePosition(
        previewRendered: Boolean,
        renderedPositionMs: Long,
        fingerPositionMs: Long,
        playerReady: Boolean = true,
    ): Long =
        if (needsShortsReleaseSeek(previewRendered, renderedPositionMs, fingerPositionMs, playerReady))
            fingerPositionMs.coerceAtLeast(0L)
        else renderedPositionMs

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
