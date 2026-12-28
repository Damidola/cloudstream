package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlin.math.abs

object ShortsFilter {
    private val types =
        setOf(ExtractorLinkType.VIDEO, ExtractorLinkType.M3U8, ExtractorLinkType.DASH)

    /** Fast to start, more is not visible on a phone */
    private const val BEST_QUALITY = 720

    fun sortLinks(links: List<ExtractorLink>): List<ExtractorLink> = links
        .filter { it.type in types && it.url.startsWith("http") }
        .distinctBy { it.url }
        .sortedBy { distance(it.quality) }

    fun distance(quality: Int): Int = abs(quality - BEST_QUALITY)

    fun isVertical(width: Int, height: Int, rotation: Int): Boolean =
        if (rotation % 180 == 0) height > width else width > height

    /** @param minutes Longest allowed length, 0 for any
     * @param seconds null if the site does not say it, then it has to be checked later */
    fun mayFit(seconds: Int?, isExact: Boolean, minutes: Int): Boolean {
        if (minutes == 0 || seconds == null) return true
        // Sites round to whole minutes, some of them up
        val limit = if (isExact) minutes * 60 + 5 else (minutes + 1) * 60
        return seconds <= limit
    }
}
