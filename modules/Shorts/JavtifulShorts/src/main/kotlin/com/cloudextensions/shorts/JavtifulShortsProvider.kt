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

class JavtifulShortsProvider : ShortsProvider() {
    override var name = "Javtiful Shorts"
    override var mainUrl = "https://javtiful.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private val cachedHls = ConcurrentHashMap<String, String>()

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val url = "$mainUrl/shorts" + if (page > 1) "?page=$page" else ""
        val html = runCatching { app.get(url, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull()
            ?: return emptyList<SearchResponse>() to false
        val norm = html.replace("\\/", "/")
        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        for (m in ITEM_RE.findAll(norm)) {
            val uid = m.groupValues[1]
            val caption = m.groupValues[2].ifBlank { "JAV Short" }
            val media = m.groupValues[3]
            val poster = m.groupValues[4].ifBlank { null }
            if (!seen.add(uid)) continue
            val cardUrl = "$mainUrl/shorts/$uid"
            val tags = cleanShortsTags(listOf("jav", "asian") + if (genre != "shorts") listOf(genre) else emptyList())
            if (isUnsafe(caption, *tags.toTypedArray())) continue
            cachedHls[cardUrl] = media
            rememberShortsInfo(cardUrl, tags, null, null)
            cards += newMovieSearchResponse(caption, cardUrl, TvType.NSFW) { posterUrl = poster }
        }
        return cards to (cards.size >= 5)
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
        val hls = cachedHls[data] ?: return false
        callback(newExtractorLink(name, name, hls, ExtractorLinkType.M3U8) { referer = "$mainUrl/" })
        return true
    }

    companion object {
        private val ITEM_RE = Regex("\"uid\":\"([^\"]+)\",\"caption\":\"([^\"]*)\".*?\"media\":\"(https?://[^\"]+\\.m3u8[^\"]*)\",\"poster\":\"(https?://[^\"]*)\"")
        private val GENRES = arrayOf(
            "shorts|All JAV Shorts",
            "amateur|Amateur",
            "censored|Censored",
            "uncensored|Uncensored",
            "creampie|Creampie",
            "big-tits|Big Tits",
            "blowjob|Blowjob",
            "bdsm|BDSM",
            "cosplay|Cosplay",
            "milf|MILF",
            "lesbian|Lesbian",
            "anal|Anal",
        )
    }
}
