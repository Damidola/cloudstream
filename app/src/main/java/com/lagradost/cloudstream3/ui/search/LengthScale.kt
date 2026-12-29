package com.lagradost.cloudstream3.ui.search

import org.json.JSONObject
import kotlin.math.abs

/** Positions of the slider for the length. The differences between short videos matter more, so
 * the steps are not the same size. Everything is in seconds. */
object LengthScale {
    private val steps = listOf(0, 10, 20, 30, 45, 60, 90) + listOf(
        2, 3, 4, 5, 6, 7, 8, 10, 12, 15, 20, 25, 30, 40, 50, 60, 75, 90, 120, 150, 180
    ).map { it * 60 }

    /** The position behind the last number, where there is no limit */
    val last = steps.size

    private fun nearest(value: Int) = steps.indices.minByOrNull { abs(steps[it] - value) } ?: 0

    fun positionOfMin(value: Int?): Int = value?.let { nearest(it) } ?: 0
    fun positionOfMax(value: Int?): Int = value?.let { nearest(it).coerceAtLeast(1) } ?: last

    /** @return null if there is no limit */
    fun minAt(position: Int): Int? = steps.getOrNull(position)?.takeIf { it > 0 }
    fun maxAt(position: Int): Int? = steps.getOrNull(position)
}

/** @param end "min" or "max". Older versions saved minutes. */
internal fun JSONObject.length(end: String): Int? =
    (optInt(end + "Seconds").takeIf { it > 0 } ?: (optInt(end + "Minutes") * 60)).takeIf { it > 0 }
