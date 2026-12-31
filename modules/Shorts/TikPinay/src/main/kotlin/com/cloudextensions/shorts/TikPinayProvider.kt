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

class TikPinayProvider : ShortsProvider() {
    override var name = "TikPinay"
    override var mainUrl = "https://tikpinay.com"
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
        val path = when {
            genre.startsWith("tag:") -> "/tag/" + genre.removePrefix("tag:")
            genre.startsWith("cat:") -> "/category/" + genre.removePrefix("cat:")
            else -> "/category/$genre"
        }
        val url = "$mainUrl$path" + if (page > 1) "?page=$page" else ""
        val html = runCatching { app.get(url, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull()
            ?: return emptyList<SearchResponse>() to false
        val unescaped = html.replace("\\\"", "\"").replace("\\/", "/")
        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        val genreTag = genre.substringAfter(':')
        for (m in ITEM_RE.findAll(unescaped)) {
            val hls = m.groupValues[1]
            if (!seen.add(hls)) continue
            val id = hls.substringBefore("/master.m3u8").substringAfterLast('/')
            val cardUrl = "$mainUrl/v/$id"
            val tags = cleanShortsTags(listOf(genreTag))
            val title = "TikPinay $genreTag".replace("-", " ")
            if (isUnsafe(title, *tags.toTypedArray())) continue
            cachedHls[cardUrl] = hls
            rememberShortsInfo(cardUrl, tags, null, null)
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW)
        }
        return cards to (cards.size >= 8)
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
        private val ITEM_RE = Regex("""manifest":"(https?://[^"]+/master\.m3u8[^"]*)""")
        private val GENRES = arrayOf(
            "cat:amateur|Amateur",
            "cat:pinay-sex|pinay sex",
            "cat:pinay|Pinay",
            "cat:couple|Couple",
            "cat:pinay-sex-scandal|Pinay Sex Scandal",
            "cat:homemade|Homemade",
            "cat:pinay-porn|Pinay Porn",
            "cat:big-boobs|Big Boobs",
            "cat:petite|Petite",
            "cat:masturbation|Masturbation",
            "cat:thicc|Thicc",
            "cat:solo|Solo",
            "cat:pinay-sex-video|Pinay Sex Video",
            "cat:pinay-porn-videos|Pinay Porn videos",
            "cat:pinay-blowjob-porn|Pinay Blowjob Porn",
            "cat:filipina-sex-video|Filipina Sex Video",
            "cat:asian|Asian",
            "cat:pinay-doggystyle|Pinay Doggystyle",
            "cat:blowjob|Blowjob",
            "cat:milf|Milf",
            "cat:compilation|Compilation",
            "cat:filipina-sex-scandal|Filipina Sex Scandal",
            "cat:alter-pinay|Alter Pinay",
            "cat:tease|Tease",
            "cat:public|Public",
            "cat:tiktok|Tikto",
            "cat:quickie|Quickie",
            "cat:vidjakol|Vidjakol",
            "cat:creampie|Creampie",
            "cat:chubby|Chubby",
            "cat:pinay-teen-sex-scandal|Pinay Teen Sex Scandal",
            "cat:shower|Shower",
            "cat:threesome|Threesome",
            "cat:model|Model",
            "cat:viral|Viral",
            "cat:squirt|Squirt",
            "cat:lesbian|Lesbian",
            "cat:anal|Anal",
            "cat:trending|Trending",
            "cat:live|Live",
            "tag:sulasok|SULASO",
            "tag:pinay-porn|Pinay Porn",
            "tag:pinayum|PINAYU",
            "tag:kantutan|KANTUTAN",
            "tag:pinaypie|PINAYPIE",
            "tag:kayatan|KAYATAN",
            "tag:pahindot|Pahindot",
            "tag:pwetan|PWETAN",
            "tag:pinayvlog|PinayVlog",
            "tag:pinay-sex-scandal|Pinay Sex Scandal",
            "tag:katorsex|Katorsex",
            "tag:kantotin|KANTOTIN",
            "tag:sarapbabe|SARAPBABE",
            "tag:xtorjack|xTorjac",
            "tag:fakboi|Fakboi",
            "tag:pinaysex|PINAYSEX",
            "tag:pinayot|Pinayot",
            "tag:jaboltv|JABOLTV",
            "tag:kaldagan|KALDAGAN",
            "tag:lootedpinay|LootedPinay",
            "tag:pinay-scandal|Pinay scandal",
            "tag:pinayflix|PINAYFLIX",
            "tag:rapbeh|Rapbeh",
            "tag:pinayreel|PinayReel",
            "tag:pornhubcom|Pornhubco",
            "tag:pwerta|pwerta",
            "tag:pinayflixvip|pinayflixVIP",
            "tag:kantotflix|KANTOTFLIX",
            "tag:xbree|xbree",
            "tag:xvideos|Xvideos",
            "tag:youjizzcom|Youjizzco",
            "tag:pinayflixtv|PinayFlixTv",
            "tag:euttube|Euttube",
            "tag:kantotero|Kantotero",
            "tag:pinay-sex-video|Pinay Sex Video",
            "tag:pinaynay|Pinaynay",
            "tag:eporner|ePorner",
            "tag:xnxxcom|Xnxxco",
            "tag:sarapbeh|Sarapbeh",
            "tag:pinayone|PinayOne",
            "tag:youjizz|Youjizz",
            "tag:pornhub|Pornhub",
            "tag:pinay-blowjob-porn|Pinay Blowjob Porn",
            "tag:ninjakol|Ninjakol",
            "tag:bembang-tv|Bembang.Tv",
            "tag:filipina-sex-video|Filipina Sex Video",
            "tag:pinay-doggystyle|Pinay Doggystyle",
        )
    }
}
