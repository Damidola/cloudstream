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
import java.net.URLEncoder

class EpawgProvider : ShortsProvider() {
    override var name = "Epawg"
    override var mainUrl = "https://epawg.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val url = when {
            genre == "latest" || genre.isBlank() ->
                if (page <= 1) "$mainUrl/latest-updates/" else "$mainUrl/latest-updates/$page/"
            genre == "popular" ->
                if (page <= 1) "$mainUrl/most-popular/" else "$mainUrl/most-popular/$page/"
            genre == "top-rated" ->
                if (page <= 1) "$mainUrl/top-rated/" else "$mainUrl/top-rated/$page/"
            genre.startsWith("cat:") -> {
                val slug = genre.removePrefix("cat:")
                if (page <= 1) "$mainUrl/categories/$slug/" else "$mainUrl/categories/$slug/$page/"
            }
            genre.startsWith("search:") -> {
                val q = URLEncoder.encode(genre.removePrefix("search:").trim(), "UTF-8").replace("+", "-")
                if (page <= 1) "$mainUrl/search/$q/" else "$mainUrl/search/$q/$page/"
            }
            else -> {
                val slug = genre.removePrefix("tag:").lowercase()
                if (page <= 1) "$mainUrl/tags/$slug/" else "$mainUrl/tags/$slug/$page/"
            }
        }
        val doc = runCatching {
            app.get(url, headers = mapOf("Referer" to "$mainUrl/")).document
        }.getOrNull() ?: return emptyList<SearchResponse>() to false

        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        for (item in doc.select("div.list-videos div.item")) {
            val a = item.selectFirst("a[href*=/videos/]") ?: continue
            val href = a.absUrl("href").ifBlank { a.attr("href") }.trim()
            if (!href.contains("/videos/") || !seen.add(href)) continue
            // Private videos can only be watched by logged-in members, there is no stream for us
            if (item.selectFirst(".line-private, .ico-private") != null) continue
            val title = shortsText(
                item.selectFirst("strong.title")?.text()
                    ?: a.attr("title")
                    ?: "Epawg"
            ) ?: "Epawg"
            val img = item.selectFirst("img")
            val poster = img?.attr("data-original")?.ifBlank { null }
                ?: img?.attr("data-src")?.ifBlank { null }
                ?: img?.attr("src")?.takeIf { !it.startsWith("data:") }
            val genreTag = genre.removePrefix("cat:").removePrefix("tag:").removePrefix("search:")
                .takeIf { it !in setOf("latest", "popular", "top-rated") }
            val tags = cleanShortsTags(listOfNotNull(genreTag))
            if (isUnsafe(title, *tags.toTypedArray()) || isSpam(title)) continue
            rememberShortsInfo(href, tags, null, null)
            cards += newMovieSearchResponse(title, href, TvType.NSFW) { posterUrl = poster }
        }
        val hasNext = doc.selectFirst("div.pagination li.next a[href], a[data-action=ajax][title*=Next]") != null ||
            (cards.size >= 16 && page < 25)
        return cards to hasNext
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (cards, hasNext) = listing(request.data, page)
        return newHomePageResponse(request.name, cards, hasNext)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val clean = query.trim()
        val (cards, hasNext) = if (clean.isNotEmpty()) {
            listing("search:$clean", page)
        } else {
            val picked = picked()
            val genre = picked[(page - 1).mod(picked.size)]
            listing(genre, (page - 1) / picked.size + 1)
        }
        return newSearchResponseList(cards, hasNext)
    }

    override suspend fun load(url: String): LoadResponse? {
        val resp = runCatching {
            app.get(url, headers = mapOf("Referer" to "$mainUrl/"))
        }.getOrNull()
        val html = resp?.text.orEmpty()
        val title = shortsText(
            VIDEO_TITLE_RE.find(html)?.groupValues?.get(1)
                ?: resp?.document?.selectFirst("h1")?.text()
        ) ?: name
        val poster = PREVIEW_RE.find(html)?.groupValues?.get(1)
        val cats = VIDEO_CATS_RE.find(html)?.groupValues?.get(1)
            ?.split(',')?.map { it.trim() }.orEmpty()
        val tags = VIDEO_TAGS_RE.find(html)?.groupValues?.get(1)
            ?.split(',')?.map { it.trim() }.orEmpty()
        return withShortsInfo(
            newMovieLoadResponse(title, url, TvType.NSFW, url) { posterUrl = poster },
            url,
            cats + tags,
            null,
            null,
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val pageResp = runCatching {
            app.get(data, headers = mapOf("Referer" to "$mainUrl/"))
        }.getOrNull() ?: return false
        val html = pageResp.text
        val rawUrls = LinkedHashSet<String>()
        for (re in listOf(VIDEO_URL_RE, VIDEO_ALT_URL_RE)) {
            for (m in re.findAll(html)) {
                m.groupValues[1].trim().replace("\\/", "/").takeIf { it.startsWith("http") }?.let { rawUrls += it }
            }
        }
        if (rawUrls.isEmpty()) return false

        // Resolve KVS get_file redirect with page cookies + Referer to obtain direct CDN MP4 URL
        val finals = LinkedHashSet<String>()
        for (rawUrl in rawUrls) {
            val redirectResp = runCatching {
                app.get(
                    rawUrl,
                    cookies = pageResp.cookies,
                    headers = mapOf("Referer" to data),
                    allowRedirects = false,
                )
            }.getOrNull()
            val location = redirectResp?.let { it.headers["location"] ?: it.headers["Location"] }?.trim()
            val resolved = when {
                location.isNullOrBlank() -> rawUrl
                location.startsWith("http") -> location
                location.startsWith("/") -> "$mainUrl$location"
                else -> rawUrl
            }
            if (resolved.contains("/fu.mp4", true)) continue
            finals += resolved
        }

        for (finalUrl in finals) {
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name MP4",
                    url = finalUrl,
                    type = if (finalUrl.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO,
                ) {
                    referer = "$mainUrl/"
                }
            )
        }
        return finals.isNotEmpty()
    }

    companion object {
        private val VIDEO_URL_RE = Regex("""\bvideo_urls*:\s*'([^']+)'""")
        private val VIDEO_ALT_URL_RE = Regex("""\bvideo_alt_url\d*\s*:\s*'([^']+)'""")
        private val VIDEO_TITLE_RE = Regex("""\bvideo_titles*:\s*'([^']+)'""")
        private val VIDEO_CATS_RE = Regex("""\bvideo_categoriess*:\s*'([^']*)'""")
        private val VIDEO_TAGS_RE = Regex("""\bvideo_tagss*:\s*'([^']*)'""")
        private val PREVIEW_RE = Regex("""\bpreview_urls*:\s*'([^']+)'""")

        private val GENRES = arrayOf(
            "latest|Latest",
            "popular|Most Popular",
            "top-rated|Top Rated",
            // All 24 real Epawg categories (/categories/<slug>/)
            "cat:onlyfans|OnlyFans",
            "cat:manyvids|ManyVids",
            "cat:patreon|Patreon",
            "cat:anal|Anal",
            "cat:anal-play|Anal Play",
            "cat:double-penetration|Double Penetration",
            "cat:dildo-sex|Dildo Sex",
            "cat:masturbation|Masturbation",
            "cat:squirt|Squirt",
            "cat:creampie|Creampie",
            "cat:creamy|Creamy",
            "cat:cowgirl|Cowgirl",
            "cat:cosplay|Cosplay",
            "cat:role-play|Role Play",
            "cat:dirty-talk|Dirty Talk",
            "cat:fetish|Fetish",
            "cat:kink|Kink",
            "cat:panty-fetish|Panty Fetish",
            "cat:feet|Feet",
            "cat:hairy|Hairy",
            "cat:oil|Oil",
            "cat:tattooed|Tattooed",
            "cat:web-cam|Web Cam",
            "cat:asian|Asian",
            // Verified real Epawg tags (/tags/<slug>/)
            "amateur|Amateur",
            "bdsm|BDSM",
            "bondage|Bondage",
            "big-tits|Big Tits",
            "big-ass|Big Ass",
            "pawg|PAWG",
            "blowjob|Blowjob",
            "deepthroat|Deepthroat",
            "milf|MILF",
            "lesbian|Lesbian",
            "threesome|Threesome",
            "pov|POV",
            "dildo|Dildo",
            "solo|Solo",
            "lingerie|Lingerie",
            "rough|Rough",
            "hardcore|Hardcore",
            "public|Public",
            "cumshot|Cumshot",
            "facial|Facial",
            "doggy|Doggy",
            "latina|Latina",
            "ebony|Ebony",
            "blonde|Blonde",
            "brunette|Brunette",
            "redhead|Redhead",
            "petite|Petite",
            "curvy|Curvy",
            "bbw|BBW",
            "chubby|Chubby",
            "tattoos|Tattoos",
            "piercings|Piercings",
            "shaved|Shaved",
            "natural|Natural",
            "homemade|Homemade",
            "selfie|Selfie",
            "nude|Nude",
            "strip|Strip",
            "twerk|Twerk",
            "joi|JOI",
            "asmr|ASMR",
            "roleplay|Roleplay",
            "cuckold|Cuckold",
            "interracial|Interracial",
            "bbc|BBC",
            "gangbang|Gangbang",
            "dp|DP",
            "fisting|Fisting",
            "pegging|Pegging",
            "strapon|Strapon",
            "trans|Trans",
            "shemale|Shemale",
            "ladyboy|Ladyboy",
            "tranny|Tranny",
            "femboy|Femboy",
            "sissy|Sissy",
            "gay|Gay",
        )
    }
}
