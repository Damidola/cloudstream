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
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap

class FapReelProvider : ShortsProvider() {
    override var name = "FapReel"
    override var mainUrl = "https://fapreel.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private val cachedVideos = ConcurrentHashMap<String, String>()

    private fun absUrl(src: String): String =
        when {
            src.startsWith("http") -> src
            src.startsWith("//") -> "https:$src"
            src.startsWith("/") -> mainUrl + src
            else -> "$mainUrl/$src"
        }

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val url = "$mainUrl/reels/$genre" + if (page > 1) "?page=$page" else ""
        val html = runCatching { app.get(url, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull()
            ?: return emptyList<SearchResponse>() to false
        val doc = Jsoup.parse(html)
        val articles = doc.select("article.reel[data-src]")
        val cards = ArrayList<SearchResponse>()
        for (art in articles) {
            val rawSrc = art.attr("data-src").trim()
            if (rawSrc.isBlank()) continue
            val videoUrl = absUrl(rawSrc)
            val id = art.id().ifBlank { rawSrc.hashCode().toString() }
            val cardUrl = "$mainUrl/reels/$genre#$id"
            val poster = art.selectFirst("img.reel-poster")?.attr("src")?.takeIf { it.isNotBlank() }?.let { absUrl(it) }
            val tags = cleanShortsTags(
                listOf(genre) + art.select("a[href^=/reels/]").map { it.text().trim() }.filter { it.isNotEmpty() }
            )
            val title = art.selectFirst("h1, h2, h3, .reel-title, .reel-caption")?.text()?.trim()?.ifBlank { null }
                ?: tags.take(3).joinToString(" ") { "#$it" }.ifBlank { "FapReel" }
            if (isUnsafe(title, *tags.toTypedArray()) || isSpam(title)) continue
            cachedVideos[cardUrl] = videoUrl
            rememberShortsInfo(cardUrl, tags, null, null)
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW) { posterUrl = poster }
        }
        return cards to (articles.size >= 8)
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
        val video = cachedVideos[data] ?: return false
        val isHls = video.contains(".m3u8", true)
        callback(
            newExtractorLink(
                name, name, video,
                if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) { referer = "$mainUrl/" }
        )
        return true
    }

    companion object {
        private val GENRES = arrayOf(
            "amateur|Amateur",
            "bdsm|BDSM",
            "sfw|SFW",
            "blowjob|Blowjob",
            "babe|Babe",
            "teen-18|Teen 18+",
            "solo-action|Solo Action",
            "shaved|Shaved",
            "big-cock|Big Cock",
            "masturbation|Masturbation",
            "lesbian|Lesbian",
            "ass|Ass",
            "big-boobs|Big Boobs",
            "pov|POV",
            "pussy-licking|Pussy Licking",
            "outdoor|Outdoor",
            "milf|MILF",
            "fingering|Fingering",
            "sex-toy|Sex Toy",
            "handjob|Handjob",
            "anal|Anal",
            "deepthroat|Deepthroat",
            "blonde|Blonde",
            "doggy-style|Doggy Style",
            "sensual|Sensual",
            "mature|Mature",
            "small-boobs|Small Boobs",
            "cumshot|Cumshot",
            "tattoo|Tattoo",
            "gay|Gay",
            "interracial|Interracial",
            "threesome-ffm|Threesome Ffm",
            "hardcore|Hardcore",
            "brunette|Brunette",
            "pornstar|Pornstar",
            "bbc|BBC",
            "femdom|Femdom",
            "old-vs-young|Old Vs Young",
            "tit-play|Tit Play",
            "kissing|Kissing",
            "lingerie|Lingerie",
            "old-vs-young-18|Old Vs Young 18+",
            "bbw|BBW",
            "asian|Asian",
            "stockings|Stockings",
            "skinny|Skinny",
            "big-ass|Big Ass",
            "redhead|Redhead",
            "fetish|Fetish",
            "latina|Latina",
            "threesome-mmf|Threesome Mmf",
            "trans|Trans",
            "female-friendly|Female Friendly",
            "dutch|Dutch",
            "group-sex|Group Sex",
            "hairy|Hairy",
            "british|British reels (327)",
            "grandma|Grandma reels (323)",
            "softcore|Softcore reels (310)",
            "curvy|Curvy reels (300)",
            "oil|Oil reels (290)",
            "rimjob|Rimjob reels (273)",
            "panties|Panties reels (269)",
            "natural-tits|Natural Tits reels (262)",
            "facial|Facial reels (260)",
            "submission|Submission reels (254)",
            "glasses|Glasses reels (230)",
            "twinks|Twinks reels (230)",
            "kinky|Kinky reels (228)",
            "car-sex|Car Sex reels (219)",
            "indian|Indian reels (218)",
            "3dx-porn|3dx Porn reels (214)",
            "piercings|Piercings reels (214)",
            "shower|Shower reels (212)",
            "glamour|Glamour reels (211)",
            "trimmed|Trimmed reels (210)",
            "grandpa|Grandpa reels (205)",
            "foot-fetish|Foot Fetish reels (195)",
            "threesome|Threesome reels (193)",
            "tit-fucking|Tit Fucking reels (173)",
            "german|German reels (172)",
            "female-sub|Female Sub reels (170)",
            "wet|Wet reels (166)",
            "fishnets|Fishnets reels (165)",
            "webcam|Webcam reels (162)",
            "face-sitting|Face Sitting reels (161)",
            "real-couple|Real Couple reels (160)",
            "cfnm|CFNM reels (156)",
            "gangbang|Gangbang reels (155)",
            "spanking|Spanking reels (155)",
            "maledom|Maledom reels (151)",
            "bisexual|Bisexual reels (149)",
            "pawg|Pawg reels (147)",
            "pantyhose|Pantyhose reels (144)",
            "gonzo|Gonzo reels (143)",
            "role-play|Role Play reels (141)",
            "round-butts|Round Butts reels (140)",
            "massage|Massage reels (139)",
            "whipped|Whipped reels (123)",
            "casting|Casting reels (118)",
            "futanari|Futanari reels (118)",
            "strapon|Strapon reels (115)",
            "pool|Pool reels (112)",
            "remastered|Remastered reels (111)",
            "step-family|Step Family reels (111)",
            "bikini|Bikini reels (102)",
            "double-penetration|Double Penetration reels (100)",
            "fantasy|Fantasy reels (100)",
            "bareback|Bareback reels (94)",
            "upskirt|Upskirt reels (92)",
            "black|Black reels (91)",
            "high-heels|High Heels reels (90)",
            "socks|Socks reels (89)",
            "public|Public reels (86)",
            "petite|Petite reels (79)",
            "college-girls|College Girls reels (78)",
            "foursome|Foursome reels (75)",
            "latex|Latex reels (75)",
            "muscles|Muscles reels (75)",
            "housewives|Housewives reels (70)",
            "vlaams|Vlaams reels (68)",
            "big-pussylips|Big Pussylips reels (65)",
            "cuckold|Cuckold reels (65)",
            "vibed|Vibed reels (65)",
            "male-sub|Male Sub reels (63)",
            "short-hair|Short Hair reels (63)",
            "domination|Domination reels (59)",
            "tan-lines|Tan Lines reels (59)",
            "porn-comics|Porn Comics reels (58)",
            "blindfold|Blindfold reels (57)",
            "face-fucking|Face Fucking reels (56)",
            "magic-wand|Magic Wand reels (55)",
            "twerk|Twerk reels (54)",
            "retro|Retro reels (53)",
            "mask|Mask reels (52)",
            "squirting|Squirting reels (51)",
            "behind-the-scenes|Behind The Scenes reels (48)",
            "ballbusting|Ballbusting reels (46)",
            "gloves|Gloves reels (44)",
            "pissing|Pissing reels (44)",
            "gagged|Gagged reels (42)",
            "stripper|Stripper reels (38)",
            "party|Party reels (37)",
            "classic|Classic reels (36)",
            "ethnic|Ethnic reels (36)",
            "pegging|Pegging reels (36)",
            "cosplay|Cosplay reels (34)",
            "fucking-machine|Fucking Machine reels (34)",
            "gaping|Gaping reels (34)",
            "edging|Edging reels (32)",
            "long-hair|Long Hair reels (32)",
            "voyeur|Voyeur reels (32)",
            "flexible|Flexible reels (31)",
            "orgasm|Orgasm reels (31)",
            "flashing|Flashing reels (30)",
            "boots|Boots reels (29)",
            "big-nipples|Big Nipples reels (24)",
            "fisting|Fisting reels (21)",
            "uniform|Uniform reels (21)",
            "yoga|Yoga reels (20)",
            "picked-up|Picked Up reels (19)",
            "perky-boobs|Perky Boobs reels (18)",
            "selfie|Selfie reels (18)",
            "ballet|Ballet reels (17)",
            "skirt|Skirt reels (17)",
            "bodysuit|Bodysuit reels (16)",
            "super-heros|Super Heros reels (16)",
            "creampie|Creampie reels (15)",
            "humiliation|Humiliation reels (15)",
            "jerk-off-instruction|Jerk Off Instruction reels (15)",
            "scissoring|Scissoring reels (14)",
            "ass-worship|Ass Worship reels (13)",
            "my-sexy-kittens|My Sexy Kittens reels (13)",
            "vr|Vr reels (13)",
            "puffy-nipples|Puffy Nipples reels (12)",
            "braces|Braces reels (10)",
            "femboy|Femboy reels (9)",
            "shaving|Shaving reels (9)",
            "chastity|Chastity reels (8)",
            "jeans|Jeans reels (8)",
            "leotard|Leotard reels (8)",
            "twins|Twins reels (7)",
            "vintage|Vintage reels (7)",
            "emasculation|Emasculation reels (5)",
            "mirror|Mirror reels (5)",
            "reality|Reality reels (5)",
            "slapping|Slapping reels (5)",
            "smoking|Smoking reels (5)",
            "bukkake|Bukkake reels (4)",
            "gymnast|Gymnast reels (4)",
            "orgy|Orgy reels (4)",
            "shorts|Shorts reels (4)",
            "spandex|Spandex reels (4)",
            "sissy|Sissy reels (3)",
            "sneakers|Sneakers reels (3)",
            "dungeon|Dungeon reels (2)",
            "fitness|Fitness reels (2)",
            "long-legs|Long Legs reels (2)",
            "manther|Manther reels (2)",
            "pussy-pump|Pussy Pump reels (2)",
            "snow|Snow reels (2)",
            "big-tits|Big Tits reels (1)",
            "cheerleaders|Cheerleaders reels (1)",
            "compilation|Compilation reels (1)",
            "freckles|Freckles reels (1)",
            "originals|Originals reels (1)",
            "pokies|Pokies reels (1)",
            "posing|Posing reels (1)",
            "wedgies|Wedgies reels (1)",
            "jim-slip|Jim Slip",
            "peter-stallion|Peter Stallion",
            "lady-lyne|Lady Lyne",
            "lara-latex|Lara Latex",
            "jason-love|Jason Love",
            "robert-peru|Robert Peru",
            "cherry-candle|Cherry Candle",
            "old-hans|Old Hans",
            "jean-pallett|Jean Pallett",
            "louie-smalls|Louie Smalls",
            "ryan-smiles|Ryan Smiles",
            "yvette-moore|Yvette Moore",
            "mugur|Mugur",
            "lance-hart|Lance Hart",
            "clubsweethearts|Clubsweethearts",
            "digitaldesire|Digitaldesire",
            "grandmams|GrandMams",
            "sinfulxxx|SinfulXXX",
            "hollandschepassie|Hollandschepassie",
            "submissed|Submissed",
            "youngbusty|Youngbusty",
            "distorded|Distorded",
            "sweetfemdom|Sweetfemdo",
            "beautyandthesenior|BeautyAndTheSenior",
            "elegantraw|ElegantRaw",
            "clubbangboys|ClubBangBoys",
            "sweetheartsclassics|SweetheartsClassics",
            "pornstarclassics|Pornstarclassics",
        )
    }
}
