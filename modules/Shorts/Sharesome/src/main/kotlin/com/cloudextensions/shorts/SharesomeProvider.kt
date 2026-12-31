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

class SharesomeProvider : ShortsProvider() {
    override var name = "Sharesome"
    override var mainUrl = "https://sharesome.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private val cachedStreams = ConcurrentHashMap<String, String>()

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val topicParam = if (genre == "all" || genre.isBlank()) "" else "&topic_id=$genre"
        val url = "$mainUrl/api/posts/popular?limit=20&page=$page$topicParam"
        val arr = runCatching {
            JSONObject(app.get(url, headers = mapOf("Referer" to "$mainUrl/")).text).optJSONArray("data")
        }.getOrNull() ?: return emptyList<SearchResponse>() to false
        val cards = ArrayList<SearchResponse>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val raw = item.toString().replace("\\/", "/")
            val stream = HLS_RE.find(raw)?.value ?: MP4_RE.find(raw)?.value ?: continue
            val postId = item.optString("post_id").ifBlank { item.optString("uuid") }
            if (postId.isBlank()) continue
            val cardUrl = "$mainUrl/post/$postId"
            val user = item.optJSONObject("user")
            val author = jsonText(user, "username") ?: jsonText(user, "display_name")
            val desc = jsonText(item, "title") ?: jsonText(item, "content") ?: jsonText(item, "description")
            val tags = cleanShortsTags(shortsJsonTags(item) + shortsHashtags(desc))
            val title = desc?.replace(Regex("#\\S+"), "")?.trim()?.ifBlank { null }
                ?: tags.take(3).joinToString(" ") { "#$it" }.ifBlank { author ?: "Sharesome" }
            if (isUnsafe(title, desc, *tags.toTypedArray()) || isSpam(title, desc)) continue
            val poster = POSTER_RE.find(raw)?.value
            cachedStreams[cardUrl] = stream
            rememberShortsInfo(cardUrl, tags, desc, author)
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW) { posterUrl = poster }
        }
        return cards to (arr.length() >= 20)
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
        val stream = cachedStreams[data] ?: run {
            val html = runCatching { app.get(data, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull().orEmpty()
            val norm = html.replace("\\/", "/")
            HLS_RE.find(norm)?.value ?: MP4_RE.find(norm)?.value
        } ?: return false
        val isHls = stream.contains(".m3u8", true)
        callback(
            newExtractorLink(
                name, name, stream,
                if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) { referer = "$mainUrl/" }
        )
        return true
    }

    companion object {
        private val HLS_RE = Regex("""https?://[^"'\s<>\\]+/master\.m3u8(?:\?[^"'\s<>\\]*)?""", RegexOption.IGNORE_CASE)
        private val MP4_RE = Regex("""https?://[^"'\s<>\\]+\.mp4(?:\?[^"'\s<>\\]*)?""", RegexOption.IGNORE_CASE)
        private val POSTER_RE = Regex("""https?://cache\.sharesome\.com/[^"'\s<>\\]+\.(?:jpg|jpeg|webp|png)""", RegexOption.IGNORE_CASE)
        private val GENRES = arrayOf(
            "all|Popular",
            "26|Pussy",
            "5|Ass",
            "39|Teen",
            "25|MILF",
            "14|Amateurs",
            "42|blowjob",
            "101|Fingering",
            "33|Bondage",
            "40|Hentai",
            "521|Porn Comics",
            "28|Funny Kink",
            "98|Threesome",
            "96|GIF Bonanza",
            "792|Homemade",
            "104|Nude Selfies",
            "20|Cum Sluts",
            "624|Hotwife",
            "52|Dressed And Undressed",
            "64|Creampie",
            "9|Busty Petite",
            "389|Videos",
            "61|POV",
            "899|Cheating Wifes/Girlfriends",
            "94|Rough Sex",
            "71|Naked in public",
            "259|Amateur",
            "11|Asian",
            "45|Anal",
            "267|Cuckold",
            "23|Multitasking",
            "29|Small Boobs",
            "51|18",
            "216|Public",
            "15|Busty Chicks",
            "41|Beautiful Redheads",
            "76|Nudists and Naturists",
            "22|Not just one",
            "49|Voyeur",
            "77|Happy Embarrassed Girls",
            "20729|TikTok XXX",
            "864|Cuckold Captions",
            "50|Before & After",
            "30|Black Beauties",
            "90|Mature",
            "48824|Influencers gone wild",
            "977|Hotwives",
            "38|Latinas",
            "1770|Anonymous Amateurs",
            "167|Squirt",
            "210|Masturbation",
            "1|Girls You Dream Of",
            "105|Beauty of the Female Form",
            "26745|NSFW TikTok",
            "8570|Teen Pussy",
            "12|Beach Girls",
            "100|Beautiful Breasts",
            "2788|Public Sex and Exhibitionism",
            "43|Massage",
            "553|Young",
            "5850|TeensPlease",
            "58|Wet",
            "145|College",
            "626|Hairless pussy",
            "67|Perfect housewife",
            "154|Girl Next Door",
            "18|See Through",
            "368|Slut Wifes",
            "6553|Tumblr videos",
            "149|Upskirt",
            "99|Use me",
            "3568|Kinky Couples",
            "120|Daddy's girl",
            "2806|Real Homemade Cuckolding",
            "348|teenxxx",
            "11296|Best Porn Pics",
            "8299|Young Teen Asses",
            "158|Gangbang",
            "7682|Awesome Videos",
            "4731|Cuckold and Hotwife Corner",
            "136|Suicide Girls",
            "92|DP",
            "48|Side-boob & downblouse",
            "121|Tiny",
            "819|Hotwife memes",
            "1178|Swingers",
            "9588|Home Made Amateurs",
            "3924|Fuck my Wife",
            "36|Sexy Lingerie",
            "95|Titty Drop",
            "788|FFM",
            "6197|Hotwife Sharing",
            "272|Your Naughty Girlfriend",
            "979|Big Breast Lover",
            "871|Cheating",
            "2903|Video & Gif",
            "4817|Flashers and Public Nudes",
            "143|Curvy",
            "5458|Female Masturbation",
            "2131|Spread Pussy & Assholes",
            "9658|Looking younger",
            "1463|PervyMoms",
            "5988|Amateur selfies",
            "1320|Hotwife Challenges",
            "8751|Stricktly amateur content",
            "664|MMF",
            "6979|Couples Fantasy",
            "257|3some",
            "3768|Hotwife Fantasies",
            "4490|Orgasms",
            "689|Wet Pussy",
            "1424|GloryHoles, Bookstores, Theaters",
            "247|BDSM",
            "727|Buttplugs",
            "256|18 Years Old",
            "3|Destroyable",
            "741|Shaved Pussies",
            "8608|Adorable",
            "79|Pregnant",
            "5114|Petite Girls",
            "5091|Young Girlfriends",
            "11406|MILFS",
            "208|Cumshot",
            "4368|LegalTeens",
            "74|Tattoo",
            "24|Glasses",
            "166|Perfect Bodies",
            "627|Anal Only",
            "44|Black",
            "3710|Wives and girlfriends",
            "5118|Dildo riding",
            "665|Pegging with Passion",
            "6116|Enjoy watching your partner having s",
            "595|MOMS",
            "7551|Nothing but videos",
            "1579|Accidental Nudity",
            "179|Japanese",
            "53|Big ass",
            "453|Festival Sluts",
            "63|69",
            "2185|amateur wives and gfs only",
            "159|ChokeFuckCumRepeat",
            "382|CuckQuean",
            "965|Skinny and Flat",
            "13198|ｌlike beautiful and cute girls",
            "1313|Hotwife Texts",
            "878|Celebs",
            "2422|Ex-tumblr",
            "9451|Nude Friends",
            "2132|Spread Pussy",
            "378|Best",
            "11461|Wifewatching",
            "7651|Cheating on social",
            "5863|just fucking",
            "178|StepMom",
            "89|Rimjob",
            "279|Cute Girls",
            "4372|MySlutWife",
            "123|Deepthroat",
            "27|Blondes Are Beautiful",
            "8368|Multi/Orgy/Gangbang",
            "329|Facefuck",
            "4333|My Teens",
            "8747|Things I want my wife to do.",
            "2502|Amateur Cumsluts",
            "69|Boobs, Only Boobs",
            "9024|Milfs in Action",
            "801|Slutty clothed girls",
            "9139|Mother in law",
            "388|Goth Girls",
            "588|Step sister",
            "748|SexyFemales",
            "238|Creampie Panties",
            "2978|Caught Naked",
            "942|Interracial Porn",
            "4362|BBCSluts",
            "6346|Skinny and Naked",
            "1826|Facial Cumshot",
            "185|Cameltoe",
            "87|India",
            "88|Fitness Beauties",
            "397|Tan Lines Are Beautiful",
            "1345|chubby amateurs",
            "2962|BBC Cuckold",
            "75|Looking Up",
            "840|Stag/Vixen",
            "10|Bimbo",
            "1835|Anal Fucking",
            "4360|RealGirls",
            "997|Rate my pussy or dick",
            "17798|Cum queens",
            "7564|real wifes",
            "21900|We LOVE HOTWIVES!",
            "2451|young girls",
            "180|Ebony",
            "56|Anus",
            "3923|Lovely Small Tits",
            "37|Not the face!",
            "5065|A-cups",
            "5025|Swingers couple goals",
            "9590|Squirters",
            "1270|Threes Company",
            "474|close-ups",
            "438|Spitroast",
            "5493|Awesome boobs",
            "13|Black and White",
            "5971|Hotwife Paradise",
            "66|Vintage",
            "18167|Visually Addictive",
            "638|Hairless pussy amateur",
            "377|shaking",
            "888|Tiny Tits with Shaved Pussy",
            "4959|Creampie Cleanup",
            "782|WIFE",
            "16318|TikTok",
            "15641|Girls Taking Huge Cocks",
            "666|Bottomless",
            "2105|Cumshot Gifs",
            "8662|MILF NEXT DOOR",
            "260|Blowjobs",
            "9735|Blowjob Expert",
            "908|matureaged",
            "3069|Cuckold for Life",
            "3718|Big Natural Boobs",
            "6|Tits as tools",
            "9502|Creamy Pussy",
            "8173|Cute pussy",
            "31|Blasian",
            "1941|Group Sex",
            "190|Femdom pegging",
            "1316|Cuckold Texts",
            "873|My collection",
            "1365|Jilling",
            "3217|Risque'",
            "8822|Cocksucker",
            "4976|Groups Of Naked Girls",
            "9818|Sexy BBWs",
            "9498|Teen anal",
            "7288|Tight lickable assholes",
            "6930|Pussy Selfie",
        )
    }
}
