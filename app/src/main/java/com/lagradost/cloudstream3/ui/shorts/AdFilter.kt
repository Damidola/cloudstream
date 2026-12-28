package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.search.SearchTotals
import kotlin.math.abs

/** Sites put ads between the videos, and in front of them. Plugins can not tell them apart. */
object AdFilter {
    /** Longer ones are not played before a video */
    const val MAX_AD_SECONDS = 120

    private val host = Regex(
        """(?:^|\.)ads?\d*[.-]|adserv|adtng|adsterra|adnium|trafficjunky|trafficstars|tsyndicate|""" +
                """exoclick|exosrv|exdynsrv|magsrv|realsrv|orbsrv|juicyads|doubleclick|""" +
                """googlesyndication|popads|propeller|clickadu|hilltopads|ero-advertising"""
    )
    private val path = Regex("""(?:^|[/_-])(?:ads?|adverts?|advertising|vast|vpaid|pre-?roll|banners?)[/_-]""")

    fun isAdLink(url: String): Boolean {
        val rest = url.lowercase().substringAfter("://").substringBefore('?')
        return host.containsMatchIn(rest.substringBefore('/')) ||
                path.containsMatchIn("/" + rest.substringAfter('/', ""))
    }

    /** If the video is not the one that the site has told the length of
     * @param stated null if the site does not say it
     * @param isExact False if it is only known in minutes */
    fun isOtherVideo(stated: Int?, isExact: Boolean, actual: Int?): Boolean {
        if (stated == null || actual == null) return false
        val tolerance = if (isExact) maxOf(10, stated * 15 / 100) else 90
        return abs(stated - actual) > tolerance
    }

    /** Leaves out what leads away from the site */
    fun dropAds(cards: List<SearchResponse>): List<SearchResponse> {
        fun siteOf(card: SearchResponse) =
            card.url.takeIf { it.startsWith("http") }?.let { SearchTotals.siteOf(it) }

        val (site, count) = cards.mapNotNull { siteOf(it) }.groupingBy { it }.eachCount()
            .maxByOrNull { it.value } ?: return cards
        if (count * 2 <= cards.size) return cards
        return cards.filter { siteOf(it).let { other -> other == null || other == site } }
    }
}
