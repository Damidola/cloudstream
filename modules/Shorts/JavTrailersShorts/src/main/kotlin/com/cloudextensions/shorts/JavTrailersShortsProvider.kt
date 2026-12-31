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
import java.util.concurrent.ConcurrentHashMap

class JavTrailersShortsProvider : ShortsProvider() {
    override var name = "JavTrailers Shorts"
    override var mainUrl = "https://javtrailers.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private val cachedHls = ConcurrentHashMap<String, String>()

    @Volatile
    private var cachedToken: String? = null

    private suspend fun authToken(): String {
        cachedToken?.let { return it }
        val fetched = runCatching {
            val html = app.get("$mainUrl/shorts", headers = mapOf("Referer" to "$mainUrl/")).text
            AUTH_TOKEN_RE.find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.length >= 16 }
        }.getOrNull()
        val token = fetched ?: FALLBACK_TOKEN
        cachedToken = token
        return token
    }

    private suspend fun listingApi(sort: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val token = authToken()
        val url = "$mainUrl/api/shorts?page=$page&sort=$sort"
        val raw = runCatching {
            app.get(
                url,
                headers = mapOf(
                    "Authorization" to token,
                    "userCountry" to "none",
                    "Referer" to "$mainUrl/shorts",
                ),
            ).text
        }.getOrNull() ?: return emptyList<SearchResponse>() to false

        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList<SearchResponse>() to false
        val arr = root.optJSONArray("shorts") ?: return emptyList<SearchResponse>() to false
        val cards = ArrayList<SearchResponse>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optBoolean("live", false) || item.optBoolean("ad", false)) continue
            val bid = item.optString("bid").trim()
            val csuid = item.optString("csuid").trim()
            val hlsUrl = when {
                sort == "trailer" && csuid.startsWith("http") && !csuid.contains("saawsedge.com", true) -> csuid
                bid.isNotEmpty() && !bid.startsWith("http") -> "$BUNNY_CDN/$bid/playlist.m3u8"
                else -> continue
            }
            val contentId = item.optString("videoContentId").trim()
            val cryptoId = item.optString("cryptoId").trim().ifBlank { bid.ifBlank { contentId } }
            val creator = item.optJSONObject("creator")?.optString("username")?.trim()?.takeIf { it.isNotEmpty() }
            val title = contentId.uppercase().ifBlank { creator ?: "JavTrailers Short" }
            val poster = item.optString("thumbnail").trim().takeIf { it.startsWith("http") }
                ?: contentId.takeIf { it.isNotEmpty() }?.let {
                    "https://images.javtrailers.com/digital/video/$it/${it}ps.w360.webp"
                }
            val tags = cleanShortsTags(shortsJsonTags(item) + listOfNotNull(if (sort == "trailer") "trailer" else "jav"))
            if (isUnsafe(title, *tags.toTypedArray()) || isSpam(title)) continue
            val cardUrl = "$mainUrl/shorts/$cryptoId"
            cachedHls[cardUrl] = hlsUrl
            rememberShortsInfo(cardUrl, tags, null, creator)
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW) { posterUrl = poster }
        }
        return cards to (cards.isNotEmpty() && page < 50)
    }

    private suspend fun listingCategory(slug: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val url = if (page <= 1) "$mainUrl/categories/$slug" else "$mainUrl/categories/$slug?page=$page"
        val doc = runCatching {
            app.get(url, headers = mapOf("Referer" to "$mainUrl/")).document
        }.getOrNull() ?: return emptyList<SearchResponse>() to false

        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        for (a in doc.select("a.video-link[href^=/video/]")) {
            val href = a.attr("href").trim()
            val contentId = href.removePrefix("/video/").substringBefore('?').substringBefore('/').trim()
            if (contentId.length < 4 || !seen.add(contentId)) continue
            val title = shortsText(
                a.selectFirst("p.vid-title")?.text()
                    ?: a.attr("title")
                    ?: contentId.uppercase()
            ) ?: contentId.uppercase()
            val img = a.selectFirst("img.video-image")
            val poster = img?.attr("data-src")?.ifBlank { null }
                ?: img?.attr("src")?.takeIf { it.startsWith("http") }
                ?: "https://images.javtrailers.com/digital/video/$contentId/${contentId}ps.w360.webp"
            val tags = cleanShortsTags(listOf("jav", slug.replace('-', ' ')))
            if (isUnsafe(title, *tags.toTypedArray()) || isSpam(title)) continue
            val cardUrl = "$mainUrl/video/$contentId"
            val hlsUrl = "$TRAILER_CDN/${contentId.first()}/${contentId.take(3)}/$contentId/playlist.m3u8"
            cachedHls[cardUrl] = hlsUrl
            rememberShortsInfo(cardUrl, tags, null, null)
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW) { posterUrl = poster }
        }
        return cards to (cards.isNotEmpty() && page < 30)
    }

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> = when {
        genre == "shorts" || genre.isBlank() -> listingApi("popular", page)
        genre == "trailers" -> listingApi("trailer", page)
        else -> listingCategory(genre.removePrefix("tag:"), page)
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
        var hlsUrl = cachedHls[data]
        if (hlsUrl == null && data.contains("/video/")) {
            val html = runCatching {
                app.get(data, headers = mapOf("Referer" to "$mainUrl/")).text
            }.getOrNull().orEmpty()
            hlsUrl = M3U8_RE.find(html)?.value
            if (hlsUrl == null) {
                val id = data.substringAfter("/video/").substringBefore('?').substringBefore('/').trim()
                if (id.length >= 4) {
                    hlsUrl = "$TRAILER_CDN/${id.first()}/${id.take(3)}/$id/playlist.m3u8"
                }
            }
        }
        if (hlsUrl.isNullOrBlank()) return false
        callback(
            newExtractorLink(
                source = name,
                name = "$name HLS",
                url = hlsUrl,
                type = ExtractorLinkType.M3U8,
            ) {
                referer = "$mainUrl/"
            }
        )
        return true
    }

    companion object {
        private const val BUNNY_CDN = "https://vz-c20a9510-a5e.b-cdn.net"
        private const val TRAILER_CDN = "https://media.javtrailers.com/hlsvideo/freepv"
        private const val FALLBACK_TOKEN = "AELAbPQCh_fifd93wMvf_kxMD_fqkUAVf@BVgb2!md@TNW8bUEopFExyGCoKRcZX"
        private val AUTH_TOKEN_RE = Regex("AUTH_TOKEN\\s*:\\s*\"([^\"]+)\"")
        private val M3U8_RE = Regex("""https?://media.javtrailers.com/hlsvideo/[^"'s<>]+.m3u8""")

        private val GENRES = arrayOf(
            "shorts|Shorts",
            "trailers|Trailers",
            "big-tits|Big Tits",
            "cosplay|Cosplay",
            "lesbian|Lesbian",
            "blowjob|Blowjob",
            "debut|Debut",
            "anal-play|Anal Play",
            "threesome-foursome|Threesome / Foursome",
            "amateur|Amateur",
            "mature-woman|Mature Woman",
            "masturbation|Masturbation",
            "shaved-pussy|Shaved Pussy",
            "female-teacher|Female Teacher",
            "massage|Massage",
            "gang-bang|GangBang",
            "titty-fuck|Titty Fuck",
            "vr-exclusive|VR Exclusive",
            "bondage|Bondage",
            "bunny-girl|Bunny Girl",
            "chinese-dress|Chinese Dress",
            "cross-dresser|Cross Dresser",
            "gym-clothes|Gym Clothes",
            "kimono|KIMONO",
            "knee-high-socks|Knee-High Socks",
            "leotards|Leotards",
            "lingerie|Lingerie",
            "loose-socks|Loose Socks",
            "miniskirt|Miniskirt",
            "miniskirt-police|Miniskirt Police",
            "naked-apron|Naked Apron",
            "pantyhose|Pantyhose",
            "sailor-uniform|Sailor Uniform",
            "school-swimsuits|School Swimsuits",
            "school-uniform|School Uniform",
            "swimsuits|Swimsuits",
            "tight-dress|Tight Dress",
            "uniform|Uniform",
            "action|Action",
            "action-fighting|Action & Fighting",
            "anime|Anime",
            "ass-lover|Ass Lover",
            "bdsm|BDSM",
            "big-tits-lover|Big Tits Lover",
            "bl|BL",
            "car-sex|Car Sex",
            "cheating-wife|Cheating Wife",
            "classics|Classics",
            "comedy|Comedy",
            "couple|Couple",
            "cowgirl|Cowgirl",
            "dance|Dance",
            "daydream|Daydream",
            "documentary|Documentary",
            "drama|Drama",
            "drunk-girl|Drunk Girl",
            "fan-appreciation-home-visit|Fan Appreciation/ Home Visit",
            "fantasy|Fantasy",
            "featured-actress|Featured Actress",
            "foot-fetish|Foot Fetish",
            "foreign-imports|Foreign Imports",
            "g-spot|G-Spot",
            "gay|Gay",
            "genital-close-up|Genital Close-Up",
            "groping|Groping",
            "horny|Horny",
            "horror|Horror",
            "hot-spring|Hot Spring",
            "massage-parlor|Massage Parlor",
            "muscular|Muscular",
            "non-nude-erotica|Non-nude Erotica",
            "nymphomaniac|Nymphomaniac",
            "orgy|Orgy",
            "original-collaboration|Original Collaboration",
            "other-fetishes|Other Fetishes",
            "outdoor|Outdoor",
            "panty-shot|Panty Shot",
            "picking-up-girls|Picking Up Girls",
            "pranks|Pranks",
            "relatives|Relatives",
            "reluctant|Reluctant",
            "reverse-pick-up|Reverse Pick Up",
            "scat|Scat",
            "sci-fi|Sci-Fi",
            "sexy|Sexy",
            "shemale|Shemale",
            "shotacon|Shotacon",
            "sister|Sister",
            "special-effects|Special Effects",
            "sports|Sports",
            "training|Training",
            "variety|Variety",
            "vomit|Vomit",
            "sex-change-female-transformation|Sex Change/Female Transformation",
            "straight-to-video|Straight-To-Video",
            "69|69",
            "anal-sex|Anal Sex",
            "big-vibrator|Big Vibrator",
            "breast-milk|Breast Milk",
            "bukkake|BUKKAKE",
            "confinement|Confinement",
            "creampie|Creampie",
            "cum-swallowing|Cum Swallowing",
            "cunnilingus|Cunnilingus",
            "deep-throat|Deep Throat",
            "dirty-talk|Dirty Talk",
            "domination|Domination",
            "egg-vibrator|Egg Vibrator",
            "enema|Enema",
            "face-sitting|Face Sitting",
            "facial|Facial",
            "fingering|Fingering",
            "fisting|Fisting",
            "footjob|Footjob",
            "golden-shower|Golden Shower",
            "gyno-exam|Gyno Exam",
            "handjob|Handjob",
            "hard-sex|Hard Sex",
            "harlem|Harlem",
            "huge-dick-large-dick|Huge Dick - Large Dick",
            "humiliation|Humiliation",
            "hypnotism|Hypnotism",
            "kiss-kiss|Kiss Kiss",
            "lesbian-kissing|Lesbian Kissing",
            "lotion|Lotion",
            "love|Love",
            "masochist-man|Masochist Man",
            "object-insertion|Object Insertion",
            "pooping|Pooping",
            "pov|POV",
            "premature-ejaculation|Premature Ejaculation",
            "quickie|Quickie",
            "ropes-ties|Ropes & Ties",
            "sadism|Sadism",
            "sex-toys|Sex Toys",
            "shame|Shame",
            "shokushu|Shokushu",
            "squirting|Squirting",
            "substance-use|Substance Use",
            "sweating|Sweating",
            "tickling|Tickling",
            "time-warp|Time Warp",
            "urination|Urination",
            "vibrator|Vibrator",
            "set-items|Set Items",
            "dildo|Dildo",
            "adultery|Adultery",
            "beautiful-girl|Beautiful Girl",
            "black-man|Black Man",
            "bus-tour-guide|Bus Tour Guide",
            "campaign-girl|Campaign Girl",
            "cherry-boy|Cherry Boy",
            "childhood-friend|Childhood Friend",
            "club-hostess-sex-worker|Club Hostess & Sex Worker",
            "college-girl|College Girl",
            "doll|Doll",
            "female-anchor|Female Anchor",
            "female-doctor|Female Doctor",
            "female-ninja|Female Ninja",
            "female-soldier|Female Soldier",
            "gal|Gal",
            "hostess|Hostess",
            "housewife|Housewife",
            "instructor|Instructor",
            "lookalike|Lookalike",
            "magical-girl|Magical Girl",
            "maid|Maid",
            "married-woman|Married Woman",
            "martial-arts|Martial Arts",
            "milf|MILF",
            "model|Model",
            "nurse|Nurse",
            "office-lady|Office Lady",
            "older-sister|Older Sister",
            "pregnant|Pregnant",
            "priestess|Priestess",
            "princess|Princess",
            "princess-mademoiselle|Princess & Mademoiselle",
            "private-tutor|Private Tutor",
            "race-queen|Race Queen",
            "school|School",
            "secretary|Secretary",
            "slut|Slut",
            "stepmom|Stepmom",
            "stewardess|Stewardess",
            "super-heroine|Super Heroine",
            "various-worker|Various Worker",
            "virgin|Virgin",
            "waitress|Waitress",
            "widow|Widow",
            "young-wife|Young Wife",
            "anime-character|Anime Character",
            "beautiful-legs|Beautiful Legs",
            "black-hair|Black hair",
            "blonde|Blonde",
            "body-pierce|Body Pierce",
            "brown-hair|Brown Hair",
            "curly-hair|Curly Hair",
            "dark-skin|Dark Skin",
            "foreigners|Foreigners",
            "light-skin|Light Skin",
            "long-hair|Long Hair",
            "medium-hair|Medium Hair",
            "neat-and-clean|Neat and Clean",
            "short-hair|Short Hair",
            "small-waist|Small Waist",
            "tattoo|Tattoo",
            "cute-goth|Cute-Goth",
            "romantic-comedy|Romantic Comedy",
            "asian-actress|Asian Actress",
            "beautiful-tits|Beautiful Tits",
            "big-asses|Big Asses",
            "bitch|Bitch",
            "cat-cosplay|Cat Cosplay",
            "caucasian-actress|Caucasian Actress",
            "chubby|Chubby",
            "female-detective|Female Detective",
            "glasses|Glasses",
            "hermaphrodite|Hermaphrodite",
            "huge-tits|Huge Tits",
            "idol-celebrity|Idol & Celebrity",
            "petite|Petite",
            "slender|Slender",
            "small-tits|Small Tits",
            "suntan|Suntan",
            "tall-girl|Tall Girl",
            "tsundere|TSUNDERE",
            "youthful|Youthful",
        )
    }
}
