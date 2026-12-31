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

class PornTokProvider : ShortsProvider() {
    override var name = "PornTok"
    override var mainUrl = "https://porntok.io"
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
        val url = "$mainUrl/category/$genre" + if (page > 1) "?page=$page" else ""
        val html = runCatching { app.get(url, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull()
            ?: return emptyList<SearchResponse>() to false
        val norm = html.replace("\\/", "/")
        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        for (m in MP4_RE.findAll(norm)) {
            val mp4 = m.value
            if (!seen.add(mp4)) continue
            val id = mp4.substringAfterLast('/').substringBefore('.')
            val cardUrl = "$mainUrl/video/$id"
            val tags = cleanShortsTags(listOf(genre))
            val title = "$genre #$id".replaceFirstChar { it.uppercase() }
            if (isUnsafe(title, *tags.toTypedArray())) continue
            cachedVideos[cardUrl] = mp4
            rememberShortsInfo(cardUrl, tags, null, null)
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW)
        }
        return cards to (cards.size >= 6)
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
        val video = cachedVideos[data] ?: run {
            val html = runCatching { app.get(data, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull().orEmpty()
            MP4_RE.find(html.replace("\\/", "/"))?.value
        } ?: return false
        callback(newExtractorLink(name, name, video, ExtractorLinkType.VIDEO) { referer = "$mainUrl/" })
        return true
    }

    companion object {
        private val MP4_RE = Regex("""https?://media\.porntok\.io/[^"'\s<>\\]+\.mp4""", RegexOption.IGNORE_CASE)
        private val GENRES = arrayOf(
            "amateur|Amateur",
            "bdsm|BDSM",
            "anal|Anal",
            "asian|Asian",
            "ebony|Ebony",
            "cosplay|Cosplay",
            "gay|Gay",
            "latina|Latina",
            "petite|Petite",
            "redhead|Redhead",
            "public-outdoor|Public/Outdoor",
            "indian|Indian / Desi",
            "creators|Popular Creators",
            "porn-for-women|Porn for Women",
            "ethical-porn|Ethical & Healthy Porn",
        )
    }
}
