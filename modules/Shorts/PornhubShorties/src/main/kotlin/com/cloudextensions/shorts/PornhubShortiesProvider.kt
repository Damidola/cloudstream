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

class PornhubShortiesProvider : ShortsProvider() {
    override var name = "Pornhub Shorties"
    override var mainUrl = "https://www.pornhub.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private val cachedStreams = ConcurrentHashMap<String, List<Pair<String, Boolean>>>()

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val url = if (genre == "shorties" || genre.isBlank()) "$mainUrl/shorties"
        else "$mainUrl/shorties?search=$genre"
        val html = runCatching { app.get(url, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull()
            ?: return emptyList<SearchResponse>() to false
        val norm = html.replace("\\/", "/")
        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        val blocks = norm.split("\"vkey\":\"").drop(1)
        for (block in blocks) {
            val vkey = block.substringBefore('"').trim()
            if (vkey.length < 5 || !seen.add(vkey)) continue
            val title = TITLE_RE.find(block)?.groupValues?.get(1)?.trim().orEmpty().ifBlank { "Pornhub Shortie" }
            val poster = POSTER_RE.find(block)?.groupValues?.get(1)
            val streams = ArrayList<Pair<String, Boolean>>()
            for (m in VIDEO_RE.findAll(block.take(4000))) {
                val u = m.groupValues[1]
                streams += u to u.contains(".m3u8", true)
            }
            if (streams.isEmpty()) continue
            val tags = cleanShortsTags(if (genre == "shorties") emptyList() else listOf(genre))
            if (isUnsafe(title, *tags.toTypedArray()) || isSpam(title)) continue
            val cardUrl = "$mainUrl/shorties/$vkey"
            cachedStreams[cardUrl] = streams
            rememberShortsInfo(cardUrl, tags, null, null)
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW) { posterUrl = poster }
        }
        return cards to (page < 10 && cards.isNotEmpty())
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
        val streams = cachedStreams[data] ?: return false
        val ordered = streams.sortedByDescending { it.second }
        for ((u, isHls) in ordered) {
            callback(
                newExtractorLink(
                    name, name, u,
                    if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) { referer = "$mainUrl/" }
            )
        }
        return ordered.isNotEmpty()
    }

    companion object {
        private val TITLE_RE = Regex("\"videoTitle\":\"([^\"]+)\"")
        private val POSTER_RE = Regex("\"(?:imageUrl|thumb)\":\"(https?://[^\"]+)\"")
        private val VIDEO_RE = Regex("\"videoUrl\":\"(https?://[^\"]+\\.(?:m3u8|mp4)[^\"]*)\"")
        private val GENRES = arrayOf(
            "shorties|All Shorties",
            "amateur|Amateur",
            "homemade|Homemade",
            "bdsm|BDSM",
            "bondage|Bondage",
            "anal|Anal",
            "blowjob|Blowjob",
            "big-tits|Big Tits",
            "big-ass|Big Ass",
            "pov|POV",
            "creampie|Creampie",
            "milf|MILF",
            "lesbian|Lesbian",
            "threesome|Threesome",
            "solo|Solo",
            "squirt|Squirt",
            "asian|Asian",
            "latina|Latina",
            "ebony|Ebony",
            "russian|Russian",
            "cosplay|Cosplay",
            "rough|Rough",
            "transgender|Transgender",
            "gay|Gay",
            "pegging|Pegging",
        )
    }
}
