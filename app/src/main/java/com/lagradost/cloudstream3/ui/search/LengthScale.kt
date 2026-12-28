package com.lagradost.cloudstream3.ui.search

import kotlin.math.abs

/** Positions of the slider for the length. The differences between short videos matter more, so
 * the steps are not the same size. */
object LengthScale {
    private val minutes = listOf(
        0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 15, 20, 25, 30, 40, 50, 60, 75, 90, 120, 150, 180
    )

    /** The position behind the last number, where there is no limit */
    val last = minutes.size

    private fun nearest(value: Int) = minutes.indices.minByOrNull { abs(minutes[it] - value) } ?: 0

    fun positionOfMin(value: Int?): Int = value?.let { nearest(it) } ?: 0
    fun positionOfMax(value: Int?): Int = value?.let { nearest(it).coerceAtLeast(1) } ?: last

    /** @return null if there is no limit */
    fun minAt(position: Int): Int? = minutes.getOrNull(position)?.takeIf { it > 0 }
    fun maxAt(position: Int): Int? = minutes.getOrNull(position)
}
