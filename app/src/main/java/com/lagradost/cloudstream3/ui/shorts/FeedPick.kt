package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.SearchResponse

/** Picks the videos of the feed that are more likely to be interesting */
object FeedPick {
    /** Shorter ones are mostly clips or something else than a video */
    const val MIN_SECONDS = 8

    /** Shorter names are often the same for different videos */
    private const val MIN_NAME = 16

    /** @param seconds null if the length is not known, then it is kept
     * @param isExact False if the site only tells whole minutes */
    fun isTooShort(seconds: Int?, isExact: Boolean): Boolean =
        seconds != null && isExact && seconds in 1..MIN_SECONDS

    private fun keyOf(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    /** Leaves out a video whose name is the same as that of one before it, or a part of it */
    fun withoutRepeats(cards: List<SearchResponse>): List<SearchResponse> {
        val keys = ArrayList<String>()
        return cards.filter { card ->
            val key = keyOf(card.name)
            if (key.length < MIN_NAME) return@filter true
            val isRepeat = keys.any { other ->
                other == key || (minOf(other.length, key.length) >= MIN_NAME &&
                        (other.contains(key) || key.contains(other)))
            }
            if (!isRepeat) keys += key
            !isRepeat
        }
    }
}
