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
import org.jsoup.nodes.Document

/** Vertical videos of XNXX. The site has no shorts section, so its search for "<genre> vertical"
 * is used, and only videos that say that they are vertical are kept. */
class XnxxShortsProvider : ShortsProvider() {
    override var name = "XNXX Shorts"
    override var mainUrl = "https://www.xnxx.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(*genreList().filter { it.first in picked() }.map { it.first to it.second }
            .toTypedArray())

    private val headers = mapOf(
        "User-Agent" to AGENT,
        "Accept-Language" to "en-US,en;q=0.9",
    )

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val words = if (genre == "vertical") "vertical" else "$genre vertical"
        val url = "$mainUrl/search/" + words.replace(' ', '+') + if (page > 1) "/${page - 1}" else ""
        val document: Document = app.get(url, headers = headers).document
        val cards = document.select(".mozaique .thumb-block").mapNotNull { block ->
            if (block.classNames().any { it.lowercase() in setOf("ad", "ads", "advert", "sponsored", "native-ad") })
                return@mapNotNull null
            val link = block.selectFirst(".thumb a[href], p a[href]") ?: return@mapNotNull null
            val href = link.attr("href")
            if (!href.contains("/video")) return@mapNotNull null
            val rawTitle = block.selectFirst("p a")?.let { it.attr("title").ifBlank { it.text() } }
                ?: link.attr("title")
            if (isUnsafe(rawTitle)) return@mapNotNull null
            val title = ShortsHtmlText.clean(rawTitle).trim()
            if (!ShortsHtmlText.meaningful(title) || isUnsafe(title)) return@mapNotNull null
            // Only those that say it, the search also finds others.
            // CSS such as vertical-align inside a stored HTML title does not make a video vertical.
            if ("_font_style_vertical-align" in href.lowercase()) return@mapNotNull null
            val cleanUrl = href.replace(
                Regex("(?i)(?:font[_-]+style[_-]+)?vertical-align(?:[_-]+inherit)?"), " "
            )
            if (!VERTICAL.containsMatchIn(title + " " + cleanUrl)) return@mapNotNull null
            val cardUrl = if (href.startsWith("http")) href else mainUrl + href
            rememberShortsInfo(
                cardUrl,
                block.select(".thumb-under a[href*=/tags/]").map { it.text() },
                author = block.selectFirst(".uploader .name, .uploader a")?.text(),
            )
            newMovieSearchResponse(title, cardUrl, TvType.NSFW) {
                posterUrl = block.selectFirst("img")?.let {
                    it.attr("data-src").ifBlank { it.attr("src") }
                }?.ifBlank { null }
            }
        }
        val hasNext = document.select("a[href*=/search/]").any {
            it.attr("href").endsWith("/${page}")
        }
        return cards to hasNext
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

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url, headers = headers).document
        val rawTitle = document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: document.title()
        if (isUnsafe(rawTitle, document.select(".metadata-row.video-tags").text())) return null
        val title = ShortsHtmlText.clean(rawTitle).trim()
        if (!ShortsHtmlText.meaningful(title) || isUnsafe(title)) return null
        if (document.select("script").any { "html5player.setFakePlayer(true)" in it.data() }) return null
        val poster = document.selectFirst("meta[property=og:image]")?.attr("content")
        val info = htmlShortsInfo(document)
        val listed = document.select(".metadata-row.video-tags a, .metadata-row.video-tags span.is-keyword")
            .filterNot { it.id() == "suggestion" || it.hasClass("suggestion") }
            .map { it.text().trim() }.filter { it.isNotEmpty() }
        val pageTags = cleanShortsTags(
            listed + info.tags + shortsHashtags(document.selectFirst(".metadata-row.video-description")?.text())
        )
        val description = document.selectFirst(".metadata-row.video-description")?.text()?.trim()
            ?.removePrefix("Description:")?.removePrefix("Description :")?.trim()?.ifBlank { null }
            ?: info.description
        val author = document.selectFirst(
            ".video-metadata__author .name, .video-author-name, #video-user-name, .video-metadata__author a"
        )?.text()?.trim()?.ifBlank { null } ?: info.author
        return withShortsInfo(
            newMovieLoadResponse(title, url, TvType.NSFW, url) { posterUrl = poster },
            url, pageTags, description, author,
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val html = app.get(data, headers = headers).text
        var count = 0
        Regex("""setVideoHLS\('([^']+)'\)""").find(html)?.groupValues?.get(1)?.let {
            callback(newExtractorLink(name, "$name HLS", it, ExtractorLinkType.M3U8) {
                referer = "$mainUrl/"
            })
            count++
        }
        for (quality in listOf("High", "Low")) {
            Regex("""setVideoUrl$quality\('([^']+)'\)""").find(html)?.groupValues?.get(1)?.let {
                callback(newExtractorLink(name, name, it, ExtractorLinkType.VIDEO) {
                    referer = "$mainUrl/"
                })
                count++
            }
        }
        return count > 0
    }

    companion object {
        private const val AGENT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Mobile Safari/537.36"
        private val VERTICAL = Regex("(?iu)vertical|tiktok|\\bshorts?\\b")

        private val GENRES = arrayOf(
            "vertical|All vertical",
            "amateur|Amateur",
            "homemade|Homemade",
            "pov|POV",
            "big tits|Big Tits",
            "big ass|Big Ass",
            "anal|Anal",
            "blowjob|Blowjob",
            "creampie|Creampie",
            "cumshot|Cumshot",
            "milf|MILF",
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
            "squirt|Squirt",
            "hardcore|Hardcore",
            "rough|Rough",
            "public|Public",
            "lingerie|Lingerie",
            "cosplay|Cosplay",
            "bdsm|BDSM",
            "bondage|Bondage",
            "spanking|Spanking",
            "femdom|Femdom",
            "fetish|Fetish",
            "latex|Latex",
            "feet|Feet",
            "0-pussy|0 pussy",
            "1-on-1|1 on",
            "1080p|1080p",
            "18-year-old|18 year old",
            "18yearsold|18yearsold",
            "18yo|18yo",
            "2-on-1|2 on",
            "3-on-1|3 on",
            "3d-animation|3d animation",
            "3d-hentai|3d hentai",
            "3some|3some",
            "4some|4some",
            "abs|abs",
            "adult|adult",
            "adult-doll-fetish|adult doll fetish",
            "adult-toys|adult toys",
            "africa|africa",
            "african|african",
            "ai-generated|ai generated",
            "airplane-position|airplane position",
            "airtight|airtight",
            "all-natural|all natural",
            "alternative|alternative",
            "amador|amador",
            "amadora|amadora",
            "amante|amante",
            "amateur-blowjob|amateur blowjob",
            "amateur-couple|amateur couple",
            "amateur-milf|amateur milf",
            "amateur-porn|amateur porn",
            "amateur-porn-video|amateur porn video",
            "amateur-porn-videos|amateur porn videos",
            "amateur-pussy|amateur pussy",
            "amateur-sex|amateur sex",
            "amateur-sex-tapes|amateur sex tapes",
            "amateur-sex-video|amateur sex video",
            "amateur-sex-videos|amateur sex videos",
            "amateur-teen|amateur teen",
            "amateur-xxx|amateur xxx",
            "amateurs|amateurs",
            "amatuer|amatuer",
            "amature|amature",
            "amazing|amazing",
            "american|american",
            "amiga|amiga",
            "amigo|amigo",
            "anal-3d|anal 3d",
            "anal-creampie|anal creampie",
            "anal-creampie-swallow|anal creampie swallow",
            "anal-creampies|anal creampies",
            "anal-fingering|anal fingering",
            "anal-fuck|anal fuc",
            "anal-gape|anal gape",
            "anal-hook|anal hoo",
            "anal-masturbation|anal masturbation",
            "anal-orgasm|anal orgas",
            "anal-play|anal play",
            "anal-porn|anal porn",
            "anal-queen|anal queen",
            "anal-sex|anal sex",
            "anal-slut|anal slut",
            "anal-whore|anal whore",
            "anal-with-sex-machine|anal with sex machine",
            "analfucking|analfucking",
            "and|and",
            "angel|angel",
            "animated|animated",
            "animated-hentai|animated hentai",
            "animation|animation",
            "anime|anime",
            "anus|anus",
            "anytime|anytime",
            "arab|arab",
            "arabic|arabic",
            "argentina|argentina",
            "armpit-fetish|armpit fetish",
            "asia|asia",
            "asian-movie|asian movie",
            "asian-porn|asian porn",
            "asian-porno|asian porno",
            "asian-woman|asian woman",
            "asian-xxx|asian xxx",
            "asmr|asmr",
            "ass|ass",
            "ass-bouncing|ass bouncing",
            "ass-clap|ass clap",
            "ass-clapping|ass clapping",
            "ass-drop|ass drop",
            "ass-eating|ass eating",
            "ass-fingering|ass fingering",
            "ass-fisting|ass fisting",
            "ass-fuck|ass fuc",
            "ass-fucking|ass fucking",
            "ass-lick|ass lic",
            "ass-licking|ass licking",
            "ass-play|ass play",
            "ass-sex|ass sex",
            "ass-shaking|ass shaking",
            "ass-spreading|ass spreading",
            "ass-to-mouth|ass to mouth",
            "ass-to-pussy-atp|ass to pussy atp",
            "ass-worship|ass worship",
            "asshole|asshole",
            "asshole-worshiping|asshole worshiping",
            "athetic-body|athetic body",
            "athletic|athletic",
            "atm|at",
            "atogm|atog",
            "audition|audition",
            "aunty|aunty",
            "average-anal-gape|average anal gape",
            "average-ass|average ass",
            "average-dick|average dic",
            "average-height|average height",
            "average-proportions|average proportions",
            "average-size-tits|average size tits",
            "awkward-sex|awkward sex",
            "babe|babe",
            "babes|babes",
            "babysitter|babysitter",
            "backshots|backshots",
            "bald-man|bald man",
            "bald-pussy|bald pussy",
            "ball-licking|ball licking",
            "ball-sucking|ball sucking",
            "ballbusting|ballbusting",
            "balloon-tits|balloon tits",
            "balls|balls",
            "balls-deep-anal|balls deep anal",
            "balls-deep-vaginal|balls deep vaginal",
            "bang-bros|bang bros",
            "barcelona|barcelona",
            "bareback|barebac",
            "barefoot|barefoot",
            "barefoot-riding|barefoot riding",
            "bath|bath",
            "bathroom|bathroo",
            "bathtub|bathtub",
            "bbc|bbc",
            "bbc-in-ass|bbc in ass",
            "bbc-worship|bbc worship",
            "bbw|bbw",
            "beach|beach",
            "bear|bear",
            "bear-and-cub|bear and cub",
            "beard|beard",
            "beast-milk|beast mil",
            "beautiful|beautiful",
            "beautiful-face|beautiful face",
            "beauty|beauty",
            "bed|bed",
            "bedroom|bedroo",
            "beef|beef",
            "beefy-pussy-lips|beefy pussy lips",
            "behind-the-scenes-bts|behind the scenes bts",
            "belly|belly",
            "best|best",
            "best-blow-job-ever|best blow job ever",
            "best-blow-job-video|best blow job video",
            "best-blow-job-videos|best blow job videos",
            "best-blow-jobs-ever|best blow jobs ever",
            "best-blowjob|best blowjob",
            "best-blowjobs|best blowjobs",
            "best-jav|best jav",
            "bhabhi|bhabhi",
            "big|big",
            "big-ass|big ass",
            "big-ass-gape|big ass gape",
            "big-ass-milf|big ass milf",
            "big-ass-teen|big ass teen",
            "big-black-cock|big black coc",
            "big-black-dick|big black dic",
            "big-black-tits|big black tits",
            "big-boobs|big boobs",
            "big-boobs-3d|big boobs 3d",
            "big-booty|big booty",
            "big-bush|big bush",
            "big-butt|big butt",
            "big-clit|big clit",
            "big-cock|big coc",
            "big-cock-blowjob|big cock blowjob",
            "big-cock-porn|big cock porn",
            "big-dick|big dic",
            "big-dick-ts|big dick ts",
            "big-dicks|big dicks",
            "big-dildo|big dildo",
        )
    }
}
