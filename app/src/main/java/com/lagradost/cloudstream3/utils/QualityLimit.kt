package com.lagradost.cloudstream3.utils

/** Nothing above 1080p, unless it is turned on in the settings */
object QualityLimit {
    const val LIMIT = 1080

    /** The longer side of 1080p, vertical videos have it as their height */
    const val MAX_SIDE = 1920

    fun <T> apply(
        list: List<T>, isAllowed: Boolean = PlusSettings.above1080, quality: (T) -> Int?
    ): List<T> {
        if (isAllowed) return list
        // A video that only exists in more than this is better than none
        return list.filter { (quality(it) ?: 0) <= LIMIT }.ifEmpty { list }
    }
}
