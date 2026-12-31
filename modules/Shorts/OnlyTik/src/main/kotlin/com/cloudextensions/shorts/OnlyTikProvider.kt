package com.cloudextensions.shorts

import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.util.concurrent.ConcurrentHashMap

class OnlyTikProvider : ShortsProvider() {
    override var name = "OnlyTik"
    override var mainUrl = "https://onlytik.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private val cachedVideos = ConcurrentHashMap<String, String>()

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val html = runCatching { app.get("$mainUrl/", headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull()
            ?: return emptyList<SearchResponse>() to false
        val norm = html.replace("\\/", "/")
        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        for (m in ITEM_RE.findAll(norm)) {
            val vid = m.groupValues[1]
            val mp4 = m.groupValues[2]
            val user = m.groupValues[3].ifBlank { null }
            if (!seen.add(vid)) continue
            val cardUrl = "$mainUrl/video/$vid"
            val title = user?.let { "@$it" } ?: "OnlyTik #$vid"
            val tags = cleanShortsTags(if (genre == "trending") emptyList() else listOf(genre))
            if (isUnsafe(title, *tags.toTypedArray())) continue
            cachedVideos[cardUrl] = mp4
            rememberShortsInfo(cardUrl, tags, null, user)
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW)
        }
        return cards to (page < 8 && cards.isNotEmpty())
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (cards, hasNext) = listing(request.data, page)
        return newHomePageResponse(request.name, cards, hasNext)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val picked = picked()
        val genre = picked[(page - 1).mod(picked.size)]
        val (cards, hasNext) = listing(genre, (page - 1) / picked.size + 1)
        return newSearchResponseList(cards, hasNext || picked.size > 1)
    }

    override suspend fun load(url: String): LoadResponse? =
        withShortsInfo(newMovieLoadResponse(name, url, TvType.NSFW, url), url, emptyList())

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val mp4 = cachedVideos[data] ?: run {
            val html = runCatching { app.get(data, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull().orEmpty()
            MP4_RE.find(html.replace("\\/", "/"))?.value
        } ?: return false
        callback(newExtractorLink(name, name, mp4, ExtractorLinkType.VIDEO) { referer = "$mainUrl/" })
        return true
    }

    companion object {
        private val ITEM_RE = Regex("\"video_id\":\"([^\"]+)\".*?\"url\":\"(https?://[^\"]+\\.mp4[^\"]*)\",\"username\":\"([^\"]*)\"")
        private val MP4_RE = Regex("""https?://cdn2?\.onlytik\.com/videos/[^"'\s<>\\]+\.mp4""")
        private val GENRES = arrayOf(
            "trending|Trending",
            "amateur|Amateur",
            "bdsm|BDSM",
            "big-tits|Big Tits",
            "big-ass|Big Ass",
            "anal|Anal",
            "blowjob|Blowjob",
            "solo|Solo",
            "cosplay|Cosplay",
            "asian|Asian",
            "latina|Latina",
            "milf|MILF",
            "lesbian|Lesbian",
            "trans|Trans",
            "gay|Gay",
            "pegging|Pegging",
        )
    }
}
