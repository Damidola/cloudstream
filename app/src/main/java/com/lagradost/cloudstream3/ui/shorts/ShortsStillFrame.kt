package com.lagradost.cloudstream3.ui.shorts

import android.view.View

/**
 * When a paused (or not yet started) Short keeps the still frame it was left with, and how the live
 * video view is hidden while that still is shown.
 *
 * The video view carries the tap that pauses and unpauses. A view that is INVISIBLE or GONE never
 * gets touch events (View.canReceivePointerEvents), so hiding the live picture with
 * visibility = INVISIBLE made a paused Short impossible to unpause: the tap never reached it.
 * The picture is hidden with alpha instead, which keeps the view touchable.
 */

internal object ShortsStillFrame {
    /** The still is kept only while this video is not playing and nobody is looking for a place */
    fun holds(
        isSeeking: Boolean,
        isCurrent: Boolean,
        isResumed: Boolean,
        wantsPlay: Boolean,
        hasFrame: Boolean,
        posterVisible: Boolean,
    ): Boolean = !isSeeking && !(isCurrent && isResumed && wantsPlay) && hasFrame && posterVisible

    /** Alpha of the video view while the still is kept: hidden, but still VISIBLE for touches */
    const val HIDDEN_ALPHA = 0f

    /** Alpha of the video view whenever the still is not kept */
    const val SHOWN_ALPHA = 1f

    /** Visibility of the video view while the still is kept: VISIBLE, so the tap still arrives */
    const val VIDEO_VISIBILITY_WHILE_HELD = View.VISIBLE

    fun videoAlpha(holdsStill: Boolean): Float = if (holdsStill) HIDDEN_ALPHA else SHOWN_ALPHA
}
