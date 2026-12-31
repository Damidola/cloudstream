package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities

object ShortsFilter {
    private val types =
        setOf(ExtractorLinkType.VIDEO, ExtractorLinkType.M3U8, ExtractorLinkType.DASH)

    /** What can be picked, as the lowest one the first stands for any */
    val QUALITIES = listOf(144, 240, 360, 480, 720, 1080, 1440, 2160)

    /** The best one within the limits is first */
    fun sortLinks(links: List<ExtractorLink>, min: Int, max: Int): List<ExtractorLink> = links
        .filter { it.type in types && it.url.startsWith("http") }
        .distinctBy { it.url }
        .mapNotNull { link -> rank(link.quality, min, max)?.let { link to it } }
        .sortedBy { it.second }.map { it.first }

    /** @return Null if it is not good enough, the lowest is the best */
    fun rank(quality: Int, min: Int, max: Int): Int? = when {
        // The real one is only known after opening it
        quality <= 0 || quality == Qualities.Unknown.value ->
            (max - Qualities.Unknown.value).coerceAtLeast(1)

        quality < min -> null
        quality <= max -> max - quality
        // Better than nothing
        else -> 10_000 + quality - max
    }

    fun isVertical(width: Int, height: Int, rotation: Int): Boolean =
        if (rotation % 180 == 0) height > width else width > height

    /** Longest length in seconds that can be picked, 0 for any */
    val LENGTHS = listOf(10, 20, 30) + (1..10).map { it * 60 } + listOf(15, 20, 30, 45, 60).map { it * 60 } + 0

    /** Dual-slider range steps in seconds: index 0 = 0 (no min), includes 10s, last = 0 (∞ / no max) */
    val RANGE_LENGTHS = listOf(0, 10, 20, 30, 60, 120, 180, 300, 600, 900, 1800, 3600, 0)

    /** @param limit Longest allowed length in seconds, 0 for any
     * @param minLimit Shortest allowed length in seconds, 0 for any
     * @param seconds null if the site does not say it, then it has to be checked later */
    fun mayFit(seconds: Int?, isExact: Boolean, limit: Int, minLimit: Int = 0): Boolean {
        if (seconds == null) return true
        if (minLimit > 0 && isExact && seconds < minLimit) return false
        if (limit == 0) return true
        // Sites round to whole minutes, some of them up
        return seconds <= if (isExact) limit + 5 else limit + 60
    }
}
