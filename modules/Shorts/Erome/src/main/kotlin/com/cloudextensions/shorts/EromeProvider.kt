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

class EromeProvider : ShortsProvider() {
    override var name = "Erome"
    override var mainUrl = "https://www.erome.com"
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
            genre == "explore-hot" || genre.isBlank() ->
                if (page <= 1) "$mainUrl/explore" else "$mainUrl/explore?page=$page"
            genre == "explore-new" ->
                if (page <= 1) "$mainUrl/explore/new" else "$mainUrl/explore/new?page=$page"
            else -> {
                val q = URLEncoder.encode(genre.removePrefix("tag:").replace('-', ' '), "UTF-8")
                "$mainUrl/search?q=$q&o=new&page=$page"
            }
        }
        val doc = runCatching {
            app.get(url, headers = mapOf("Referer" to "$mainUrl/")).document
        }.getOrNull() ?: return emptyList<SearchResponse>() to false

        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        for (album in doc.select("div.album")) {
            val videoCount = album.selectFirst("span.album-videos")?.text()?.trim()?.toIntOrNull() ?: 0
            if (videoCount <= 0) continue
            val link = album.selectFirst("a.album-link[href], a.album-title[href]") ?: continue
            val href = link.absUrl("href").ifBlank { link.attr("href") }.trim()
            if (!href.contains("/a/") || !seen.add(href)) continue
            val img = album.selectFirst("img.album-thumbnail")
            val title = shortsText(
                album.selectFirst("a.album-title")?.text()
                    ?: img?.attr("alt")
                    ?: "Erome"
            ) ?: "Erome"
            val poster = img?.attr("data-src")?.ifBlank { null } ?: img?.attr("src")?.ifBlank { null }
            val author = shortsText(album.selectFirst(".album-user")?.text())
            val genreTag = genre.removePrefix("tag:").takeIf { !it.startsWith("explore-") }
            val tags = cleanShortsTags(listOfNotNull(genreTag))
            if (isUnsafe(title, *tags.toTypedArray()) || isSpam(title)) continue
            rememberShortsInfo(href, tags, null, author)
            cards += newMovieSearchResponse(title, href, TvType.NSFW) { posterUrl = poster }
        }
        val hasNext = doc.selectFirst("ul.pagination a[rel=next], a.page-link[rel=next]") != null ||
            (cards.isNotEmpty() && page < 20)
        return cards to hasNext
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (cards, hasNext) = listing(request.data, page)
        return newHomePageResponse(request.name, cards, hasNext)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val clean = query.trim()
        val (cards, hasNext) = if (clean.isNotEmpty()) {
            listing(clean, page)
        } else {
            val picked = picked()
            val genre = picked[(page - 1).mod(picked.size)]
            listing(genre, (page - 1) / picked.size + 1)
        }
        return newSearchResponseList(cards, hasNext)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = runCatching {
            app.get(url, headers = mapOf("Referer" to "$mainUrl/")).document
        }.getOrNull()
        val title = shortsText(doc?.selectFirst("h1")?.text()) ?: name
        val author = shortsText(doc?.selectFirst("a#user_name, .user-name")?.text())
        val poster = doc?.selectFirst("video[poster]")?.attr("poster")?.ifBlank { null }
        val pageTags = doc?.select("a[href*=/search?q=]")?.mapNotNull { shortsText(it.text()) }.orEmpty()
        return withShortsInfo(
            newMovieLoadResponse(title, url, TvType.NSFW, url) { posterUrl = poster },
            url,
            pageTags,
            null,
            author,
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val resp = runCatching {
            app.get(data, headers = mapOf("Referer" to "$mainUrl/"))
        }.getOrNull() ?: return false
        val doc = resp.document
        val urls = LinkedHashSet<String>()
        for (src in doc.select("video source[src]")) {
            val u = src.attr("src").trim()
            if (u.startsWith("http")) urls += u
        }
        if (urls.isEmpty()) {
            for (m in VIDEO_RE.findAll(resp.text)) {
                urls += m.value
            }
        }
        if (urls.isEmpty()) return false
        val best = urls.firstOrNull { it.contains("_720p", true) || it.contains("_1080p", true) } ?: urls.first()
        callback(
            newExtractorLink(
                source = name,
                name = "$name MP4",
                url = best,
                type = ExtractorLinkType.VIDEO,
            ) {
                referer = "$mainUrl/"
            }
        )
        return true
    }

    companion object {
        private val VIDEO_RE = Regex("""https?://v\d+\.erome\.com/[^"'\s<>]+\.mp4(?:\?[^"'\s<>]*)?""")

        private val GENRES = arrayOf(
            "explore-hot|Hot",
            "explore-new|New",
            "amateur|Amateur",
            "bdsm|BDSM",
            "bondage|Bondage",
            "anal|Anal",
            "big-tits|Big Tits",
            "big-ass|Big Ass",
            "pawg|PAWG",
            "blowjob|Blowjob",
            "creampie|Creampie",
            "deepthroat|Deepthroat",
            "milf|MILF",
            "lesbian|Lesbian",
            "threesome|Threesome",
            "pov|POV",
            "squirt|Squirt",
            "masturbation|Masturbation",
            "dildo|Dildo",
            "solo|Solo",
            "cosplay|Cosplay",
            "lingerie|Lingerie",
            "onlyfans|OnlyFans",
            "fansly|Fansly",
            "manyvids|ManyVids",
            "patreon|Patreon",
            "feet|Feet",
            "fetish|Fetish",
            "rough|Rough",
            "hardcore|Hardcore",
            "public|Public",
            "outdoor|Outdoor",
            "cumshot|Cumshot",
            "facial|Facial",
            "cowgirl|Cowgirl",
            "reverse-cowgirl|Reverse Cowgirl",
            "doggy|Doggy",
            "riding|Riding",
            "latina|Latina",
            "ebony|Ebony",
            "asian|Asian",
            "blonde|Blonde",
            "brunette|Brunette",
            "redhead|Redhead",
            "petite|Petite",
            "curvy|Curvy",
            "thick|Thick",
            "bbw|BBW",
            "chubby|Chubby",
            "tattoos|Tattoos",
            "piercings|Piercings",
            "hairy|Hairy",
            "shaved|Shaved",
            "homemade|Homemade",
            "twerk|Twerk",
            "joi|JOI",
            "asmr|ASMR",
            "roleplay|Roleplay",
            "cuckold|Cuckold",
            "interracial|Interracial",
            "bbc|BBC",
            "gangbang|Gangbang",
            "dp|Double Penetration",
            "fisting|Fisting",
            "spanking|Spanking",
            "choking|Choking",
            "femdom|Femdom",
            "domination|Domination",
            "submissive|Submissive",
            "humiliation|Humiliation",
            "latex|Latex",
            "leather|Leather",
            "stockings|Stockings",
            "pantyhose|Pantyhose",
            "heels|Heels",
            "bikini|Bikini",
            "striptease|Striptease",
            "webcam|Webcam",
            "tiktok|TikTok",
            "couple|Couple",
            "swinger|Swinger",
            "orgy|Orgy",
            "bukkake|Bukkake",
            "swallow|Swallow",
            "gagging|Gagging",
            "sloppy|Sloppy",
            "massage|Massage",
            "oil|Oil",
            "pregnant|Pregnant",
            "goth|Goth",
            "alt|Alt",
            "egirl|E-Girl",
            "fitness|Fitness",
            "yoga|Yoga",
            "flexible|Flexible",
            "small-tits|Small Tits",
            "natural-tits|Natural Tits",
            "huge-tits|Huge Tits",
            "bubble-butt|Bubble Butt",
            "gaping|Gaping",
            "mature|Mature",
            "cougar|Cougar",
            "wife|Wife",
            "girlfriend|Girlfriend",
            "college|College",
            "office|Office",
            "gym|Gym",
            "shower|Shower",
            "car|Car",
            "hotel|Hotel",
            "69|69",
            "handjob|Handjob",
            "titjob|Titjob",
            "footjob|Footjob",
            "rimjob|Rimjob",
            "fingering|Fingering",
            "orgasm|Orgasm",
            "edging|Edging",
            "jav|JAV",
            "hentai|Hentai",
            "anime|Anime",
            "indian|Indian",
            "russian|Russian",
            "brazilian|Brazilian",
            "colombian|Colombian",
            "mexican|Mexican",
            "korean|Korean",
            "japanese|Japanese",
            "arab|Arab",
            "pegging|Pegging",
            "pegged|Pegged",
            "strapon|Strapon",
            "trans|Trans",
            "shemale|Shemale",
            "ladyboy|Ladyboy",
            "tgirl|T-Girl",
            "tranny|Tranny",
            "femboy|Femboy",
            "sissy|Sissy",
            "gay|Gay",
            "twink|Twink",
            "crossdresser|Crossdresser",
        )
    }
}
