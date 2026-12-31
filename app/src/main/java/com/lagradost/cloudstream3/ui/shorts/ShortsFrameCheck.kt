package com.lagradost.cloudstream3.ui.shorts

import android.graphics.Bitmap
import android.view.TextureView

/** Fast, allocation-light detector for black/near-black video frames and black-intro skip logic. */
object ShortsFrameCheck {
    const val SAMPLE_SIZE = 24
    const val BLACK_INTRO_MAX_POS_MS = 500L
    const val BLACK_INTRO_MIN_DURATION_MS = 2_500L
    const val BLACK_INTRO_MAX_NUDGES = 2
    const val BLACK_INTRO_FIRST_SEEK_MS = 1_200L
    const val BLACK_INTRO_SECOND_SEEK_MS = 2_200L

    private const val MAX_AVG_LUMA = 14
    private const val NON_DARK_LUMA = 24
    private const val BRIGHT_LUMA = 48
    private const val MAX_NON_DARK_RATIO = 0.05f
    private const val MAX_BRIGHT_RATIO = 0.02f

    /** Fast integer Rec.601 luma in [0, 255] from an ARGB_8888 pixel. */
    fun luma(pixel: Int): Int {
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        return (r * 77 + g * 150 + b * 29) ushr 8
    }

    /** True when the sampled ARGB pixels represent a solid black or near-black fade-in frame. */
    fun isMostlyBlack(pixels: IntArray): Boolean {
        if (pixels.isEmpty()) return true
        var sumLuma = 0L
        var nonDark = 0
        var bright = 0
        for (pixel in pixels) {
            val y = luma(pixel)
            sumLuma += y
            if (y > NON_DARK_LUMA) {
                nonDark++
                if (y > BRIGHT_LUMA) bright++
            }
        }
        val count = pixels.size
        val avgLuma = sumLuma / count
        val nonDarkRatio = nonDark.toFloat() / count
        val brightRatio = bright.toFloat() / count
        return avgLuma <= MAX_AVG_LUMA &&
            nonDarkRatio < MAX_NON_DARK_RATIO &&
            brightRatio < MAX_BRIGHT_RATIO
    }

    /** Samples up to a [SAMPLE_SIZE]x[SAMPLE_SIZE] grid from [bitmap] without allocating a scaled copy. */
    fun isMostlyBlack(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled) return true
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        if (w <= SAMPLE_SIZE && h <= SAMPLE_SIZE) {
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            return isMostlyBlack(pixels)
        }
        val cols = minOf(w, SAMPLE_SIZE)
        val rows = minOf(h, SAMPLE_SIZE)
        val pixels = IntArray(cols * rows)
        var idx = 0
        for (ry in 0 until rows) {
            val y = (ry * h + h / 2) / rows
            for (rx in 0 until cols) {
                val x = (rx * w + w / 2) / cols
                pixels[idx++] = bitmap.getPixel(x.coerceIn(0, w - 1), y.coerceIn(0, h - 1))
            }
        }
        return isMostlyBlack(pixels)
    }

    /**
     * Checks whether the current frame on a [TextureView] is mostly black using a tiny 24x24 bitmap.
     * Returns null if the view is not ready to sample.
     */
    fun isTextureMostlyBlack(view: TextureView): Boolean? {
        if (!view.isAvailable || view.width <= 0 || view.height <= 0) return null
        val sample = try {
            view.getBitmap(SAMPLE_SIZE, SAMPLE_SIZE)
        } catch (_: Throwable) {
            null
        } ?: return null
        return try {
            isMostlyBlack(sample)
        } finally {
            sample.recycle()
        }
    }

    /**
     * Decides where to nudge playback when the first rendered frame is mostly black.
     * Returns the target position in ms, or null if we should not seek (already nudged enough,
     * user manually seeked, past intro window, or video is too short).
     */
    fun nextBlackIntroSeekMs(
        currentPositionMs: Long,
        durationMs: Long,
        nudgesUsed: Int,
        userSeeked: Boolean,
    ): Long? {
        if (userSeeked) return null
        if (nudgesUsed < 0 || nudgesUsed >= BLACK_INTRO_MAX_NUDGES) return null
        if (durationMs <= BLACK_INTRO_MIN_DURATION_MS) return null
        val target = when (nudgesUsed) {
            0 -> {
                if (currentPositionMs >= BLACK_INTRO_MAX_POS_MS) return null
                BLACK_INTRO_FIRST_SEEK_MS
            }
            1 -> {
                if (currentPositionMs >= BLACK_INTRO_SECOND_SEEK_MS - 200L) return null
                BLACK_INTRO_SECOND_SEEK_MS
            }
            else -> return null
        }
        return target.takeIf { it < durationMs - 500L }
    }
}
