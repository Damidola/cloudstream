package com.lagradost.cloudstream3.ui.shorts

import kotlin.math.abs

/**
 * In-flight seek coalescer for frame-by-frame Shorts scrubbing with [SeekParameters.EXACT].
 *
 * Ensures at most ONE exact seek is in flight at any time so rapid finger movement never floods
 * or stalls ExoPlayer's MediaCodec decoder. Intermediate finger positions overwrite [pendingMs],
 * and the instant the current seek finishes rendering (or the safety timer elapses), the latest
 * finger position is immediately issued.
 */
internal class ShortsScrubCoalescer {
    var inFlight: Boolean = false
        private set

    var lastIssuedMs: Long = -1L
        private set

    var pendingMs: Long? = null
        private set

    /**
     * Records a scrub move to [positionMs].
     * @return the target position to seek to immediately, or null if a seek is already in flight
     *         (in which case [positionMs] is stored as the latest pending target) or unchanged.
     */
    fun requestSeek(positionMs: Long): Long? {
        val target = positionMs.coerceAtLeast(0L)
        if (!inFlight) {
            if (target == lastIssuedMs) return null
            inFlight = true
            lastIssuedMs = target
            pendingMs = null
            return target
        }
        pendingMs = target
        return null
    }

    /**
     * Called when the in-flight seek settles (STATE_READY / onRenderedFirstFrame / safety timeout).
     * @return the latest pending target to seek to next, or null if the decoder is caught up.
     */
    fun onSeekSettled(): Long? {
        inFlight = false
        val next = pendingMs
        pendingMs = null
        if (next != null && next != lastIssuedMs) {
            inFlight = true
            lastIssuedMs = next
            return next
        }
        return null
    }

    fun reset() {
        inFlight = false
        lastIssuedMs = -1L
        pendingMs = null
    }

    companion object {
        internal const val SAFETY_TIMEOUT_MS = 140L
        internal const val EXACT_RESUME_TOLERANCE_MS = 30L

        /** Returns true when a final exact seek is needed on finger release so playback starts on the exact frame. */
        internal fun needsFinalSeek(
            currentPositionMs: Long,
            finalPositionMs: Long,
            toleranceMs: Long = EXACT_RESUME_TOLERANCE_MS,
        ): Boolean = abs(currentPositionMs - finalPositionMs.coerceAtLeast(0L)) > toleranceMs
    }
}
