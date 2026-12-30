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
import org.json.JSONObject

/** Vertical shorts of xHamster, https://xhamster.com/categories/<genre>/shorts */
class XHamsterShortsProvider : ShortsProvider() {
    override var name = "xHamster Shorts"
    override var mainUrl = "https://xhamster.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(*genreList().map { it.first to it.second }.toTypedArray())

    private val headers = mapOf(
        "User-Agent" to MOBILE_AGENT,
        "Accept-Language" to "en-US,en;q=0.9",
    )

    private fun listingUrl(genre: String, page: Int) =
        "$mainUrl/categories/$genre/shorts" + if (page > 1) "/$page" else ""

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val html = app.get(listingUrl(genre, page), headers = headers).text
        val start = html.indexOf("window.initials=")
        if (start < 0) return emptyList<SearchResponse>() to false
        val json = html.substring(start + "window.initials=".length).trimStart()
        val root = runCatching { JSONObject(json.substring(0, jsonObjectEnd(json))) }.getOrNull()
            ?: return emptyList<SearchResponse>() to false
        val list = root.optJSONObject("layoutPage")?.optJSONObject("trendingVideoListProps")
            ?.optJSONArray("videoThumbProps") ?: return emptyList<SearchResponse>() to false
        val cards = ArrayList<SearchResponse>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val url = item.optString("pageURL")
            val title = item.optString("title").trim()
            if (!url.contains("/shorts/") || title.isEmpty() || isUnsafe(title)) continue
            val tags = shortsJsonTags(item)
            if (isUnsafe(*tags.toTypedArray())) continue
            rememberShortsInfo(
                url, tags, jsonText(item, "description"),
                jsonText(item.optJSONObject("landing"), "name"),
            )
            cards += newMovieSearchResponse(title, url, TvType.NSFW) {
                posterUrl = item.optString("imageURL").ifBlank { item.optString("thumbURL") }
                    .ifBlank { null }
            }
        }
        return cards to (list.length() >= 20)
    }

    /** The end of the first JSON object, strings and escapes are respected */
    private fun jsonObjectEnd(text: String): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for ((index, c) in text.withIndex()) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth == 0) return index + 1
                }
            }
        }
        return text.length
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (cards, hasNext) = listing(request.data, page)
        return newHomePageResponse(request.name, cards, hasNext)
    }

    /** Every picked genre in turn, one page of each after the other */
    override suspend fun search(query: String, page: Int): SearchResponseList {
        val picked = picked()
        val genre = picked[(page - 1).mod(picked.size)]
        val (cards, hasNext) = listing(genre, (page - 1) / picked.size + 1)
        return newSearchResponseList(cards, hasNext || picked.size > 1)
    }

    override suspend fun load(url: String): LoadResponse? {
        val html = app.get(url, headers = headers).text
        val title = Regex("""<meta property="og:title" content="([^"]*)"""").find(html)
            ?.groupValues?.get(1)?.trim().orEmpty().ifEmpty { "Short" }
        if (isUnsafe(title)) return null
        val poster = Regex("""<meta property="og:image" content="([^"]*)"""").find(html)
            ?.groupValues?.get(1)
        val start = html.indexOf("window.initials=")
        val moment = if (start < 0) null else runCatching {
            val json = html.substring(start + "window.initials=".length).trimStart()
            org.json.JSONObject(json.substring(0, jsonObjectEnd(json)))
                .optJSONObject("layoutPage")?.optJSONObject("momentProps")
        }.getOrNull()
        val known = knownShortsInfo(url)
        val info = if (moment == null) htmlShortsInfo(org.jsoup.Jsoup.parse(html)) else null
        val document = org.jsoup.Jsoup.parse(html)
        val structured = info ?: htmlShortsInfo(document)
        val tags = (if (moment != null) shortsJsonTags(moment) else emptyList()) + structured.tags
        val author = jsonText(moment?.optJSONObject("landing"), "name")
            ?: jsonText(moment?.optJSONObject("commentsTarget")?.optJSONObject("publisher"), "name")
            ?: known?.author ?: info?.author
        return withShortsInfo(
            newMovieLoadResponse(
                org.jsoup.parser.Parser.unescapeEntities(title, false), url, TvType.NSFW, url
            ) { posterUrl = poster },
            url, tags,
            jsonText(moment, "description") ?: info?.description,
            author,
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val html = app.get(data, headers = headers).text
        val start = html.indexOf("window.initials=")
        if (start < 0) return false
        val json = html.substring(start + "window.initials=".length).trimStart()
        val root = runCatching { JSONObject(json.substring(0, jsonObjectEnd(json))) }.getOrNull()
            ?: return false
        val sources = root.optJSONObject("layoutPage")?.optJSONObject("momentProps")
            ?.optJSONObject("sources") ?: root.optJSONObject("xplayerSettings")
            ?.optJSONObject("sources") ?: return false
        val found = LinkedHashMap<String, ExtractorLinkType>()
        fun add(url: String?) {
            if (url.isNullOrBlank() || !url.startsWith("http")) return
            found[url] = if (url.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        }
        sources.optJSONObject("hls")?.optJSONObject("h264")?.let {
            add(it.optString("url"))
            add(it.optString("fallback"))
        }
        val standard = sources.optJSONObject("standard")?.optJSONArray("h264")
        if (standard != null) for (i in 0 until standard.length()) {
            val item = standard.optJSONObject(i) ?: continue
            add(item.optString("url"))
        }
        for ((url, type) in found) {
            callback(
                newExtractorLink(name, name, url, type) {
                    referer = "$mainUrl/"
                    headers = mapOf("Referer" to "$mainUrl/")
                }
            )
        }
        return found.isNotEmpty()
    }

    companion object {
        private const val MOBILE_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Mobile Safari/537.36"

        private val GENRES = arrayOf(
            "amateur|Amateur",
            "homemade|Homemade",
            "pov|POV",
            "big-tits|Big Tits",
            "big-ass|Big Ass",
            "anal|Anal",
            "blowjob|Blowjob",
            "creampie|Creampie",
            "cumshot|Cumshot",
            "milf|MILF",
            "mature|Mature",
            "lesbian|Lesbian",
            "threesome|Threesome",
            "blonde|Blonde",
            "brunette|Brunette",
            "redhead|Redhead",
            "asian|Asian",
            "latina|Latina",
            "ebony|Ebony",
            "russian|Russian",
            "solo|Solo",
            "masturbation|Masturbation",
            "squirt|Squirt",
            "hardcore|Hardcore",
            "public|Public",
            "lingerie|Lingerie",
            "cosplay|Cosplay",
            "hentai|Hentai",
            "bdsm|BDSM",
            "bondage|Bondage",
            "spanking|Spanking",
            "femdom|Femdom",
            "fetish|Fetish",
            "latex|Latex",
            "feet|Feet",
        )
    }
}
