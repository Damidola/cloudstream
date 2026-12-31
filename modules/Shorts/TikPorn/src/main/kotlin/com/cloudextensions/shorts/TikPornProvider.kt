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

/** Vertical videos of Tik.Porn, from the API of the site: gettagbyslug, pages by offset */
class TikPornProvider : ShortsProvider() {
    override var name = "Tik.Porn"
    override var mainUrl = "https://tik.porn"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(*genreList().filter { it.first in picked() }.map { it.first to it.second }
            .toTypedArray())

    private class Item(
        val id: String,
        val title: String,
        val poster: String?,
        val mp4: String?,
        val hls: String?,
        val tags: List<String> = emptyList(),
        val description: String? = null,
        val author: String? = null,
    )

    private fun textOf(video: JSONObject, key: String): String? {
        val text = video.optJSONObject("video_text")?.optJSONObject(key)?.optJSONObject("default")
            ?.optString("text").orEmpty()
        return text.removeSuffix(" | Tik.Porn").trim().ifBlank { null }
    }

    private fun parse(video: JSONObject): Item? {
        val id = video.optString("video_id").ifBlank { return null }
        val title = textOf(video, "meta_title") ?: video.optString("action_name").ifBlank { "Tik.Porn" }
        val description = textOf(video, "meta_description")
        val tags = ArrayList<String>()
        video.optJSONArray("tags")?.let { array ->
            for (t in 0 until array.length()) {
                val tag = array.optJSONObject(t) ?: continue
                tags += tag.optString("slug") + " " + tag.optString("name")
            }
        }
        video.optJSONArray("keywords")?.let { array ->
            for (t in 0 until array.length()) tags += array.optString(t)
        }
        if (isUnsafe(title, description, *tags.toTypedArray()) || isSpam(title, description)) return null
        val mp4 = video.optString("mp4_url").takeIf { it.startsWith("http") }
        val hls = video.optString("hls_url").takeIf { it.startsWith("http") }
        if (mp4 == null && hls == null) return null
        val poster = video.optString("poster_url").ifBlank { video.optString("thumbnail_url") }.ifBlank { null }
        val named = ArrayList<String>()
        video.optJSONArray("tags")?.let { array ->
            for (t in 0 until array.length()) {
                val tag = array.optJSONObject(t) ?: continue
                (jsonText(tag, "name") ?: jsonText(tag, "slug"))?.let { named += it }
            }
        }
        named += shortsJsonTags(video)
        // The site shows its actions together with the tags
        jsonText(video, "action_name")?.let { named += it }
        val author = jsonText(video, "user_name")
            ?: jsonNames(video.opt("creator")).firstOrNull()
            ?: jsonText(video, "producer_name")
        return Item(id, title, poster, mp4, hls, cleanShortsTags(named), description, author)
    }

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val offset = (page - 1) * 30
        val url = "https://apiv2.tik.porn/gettagbyslug?slug=$genre&offset=$offset"
        val data = runCatching {
            JSONObject(app.get(url, headers = mapOf("Origin" to mainUrl, "Referer" to "$mainUrl/")).text)
                .optJSONObject("data")
        }.getOrNull() ?: return emptyList<SearchResponse>() to false
        val videos = data.optJSONArray("videos") ?: return emptyList<SearchResponse>() to false
        val cards = ArrayList<SearchResponse>()
        for (i in 0 until videos.length()) {
            val item = videos.optJSONObject(i)?.let { parse(it) } ?: continue
            val cardUrl = mainUrl + "/video/" + item.id
            rememberShortsInfo(cardUrl, item.tags, item.description, item.author)
            cards += newMovieSearchResponse(item.title, cardUrl, TvType.NSFW) {
                posterUrl = item.poster
            }
        }
        val total = data.optInt("video_count")
        return cards to (videos.length() >= 30 && offset + videos.length() < total)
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

    private suspend fun videoOf(url: String, withInfo: Boolean = false): Item? {
        val html = app.get(url).text
        val mp4 = Regex("\"contentUrl\":\"(https://[^\"]+\\.mp4[^\"]*)\"").find(html)?.groupValues?.get(1)
        val hls = Regex("(https://video-cdn\\.tik\\.porn/[^\"\\s]+master\\.m3u8)").find(html)?.groupValues?.get(1)
        if (mp4 == null && hls == null) return null
        val title = Regex("""<meta property="og:title" content="([^"]*)"""").find(html)?.groupValues?.get(1)
            ?.removeSuffix(" | Tik.Porn")?.trim().orEmpty().ifEmpty { "Tik.Porn" }
        val tags = Regex("""href="/tag/([^"/]+)/?"""").findAll(html)
            .map { it.groupValues[1].substringBefore('.') }.filter { it.isNotEmpty() }.toList()
        if (isUnsafe(title, *tags.toTypedArray()) || isSpam(title)) return null
        val poster = Regex("""<meta property="og:image" content="([^"]*)"""").find(html)?.groupValues?.get(1)
        if (!withInfo) return Item(url.substringAfterLast('/'), title, poster, mp4, hls, tags)
        val document = org.jsoup.Jsoup.parse(html)
        val info = htmlShortsInfo(document)
        val actionNames = document.select("a[href^=/action/]").map { it.text().trim() }.filter { it.isNotEmpty() }
        val pageTags = document.select("a[href^=/tag/]").map { it.text().trim() }.filter { it.isNotEmpty() }
        val own = cleanShortsTags(info.tags + pageTags.ifEmpty { tags } + actionNames)
        val description = info?.description
        return Item(url.substringAfterLast('/'), title, poster, mp4, hls, own, description, info?.author)
    }

    override suspend fun load(url: String): LoadResponse? {
        val item = videoOf(url, true) ?: return null
        return withShortsInfo(
            newMovieLoadResponse(item.title, url, TvType.NSFW, url) { posterUrl = item.poster },
            url, item.tags, item.description, item.author,
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val item = videoOf(data) ?: return false
        var found = false
        item.hls?.let {
            callback(newExtractorLink(name, name, it, ExtractorLinkType.M3U8) { referer = "$mainUrl/" })
            found = true
        }
        item.mp4?.let {
            callback(newExtractorLink(name, name, it, ExtractorLinkType.VIDEO) { referer = "$mainUrl/" })
            found = true
        }
        return found
    }

    companion object {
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
            "rough|Rough",
            "public|Public",
            "lingerie|Lingerie",
            "cosplay|Cosplay",
            "hentai|Hentai",
            "bdsm|BDSM",
            "bondage|Bondage",
            "domination|Domination",
            "femdom|Femdom",
            "spanking|Spanking",
            "fetish|Fetish",
            "feet|Feet",
            "latex|Latex",
            "ai-porn|Ai Porn",
            "athletic|Athletic",
            "big-clit|Big Clit",
            "camel-toe|Camel Toe",
            "close-up|Close Up",
            "colored-hair|Colored Hair",
            "couples|Couples",
            "cuckold|Cuckold",
            "dirty-talk|Dirty Talk",
            "fake-tits|Fake Tits",
            "french|French",
            "german|German Porn",
            "grandma|Grandma",
            "hentai-3d|Hentai 3D",
            "high-heels|High Heels",
            "hijab|Hijab",
            "indian|Indian",
            "latex-leather|Latex & Leather",
            "solo-man|Man solo",
            "nurse|Nurse",
            "office|Office",
            "old-man-young-girl|Old Man Young Girl Porn",
            "raw-fuck|Raw Fuck",
            "roleplay|Roleplay",
            "skinny|Skinny",
            "small-ass|Small Ass",
            "trimmed-pussy|Trimmed Pussy",
            "vintage|Vintage Porn",
            "virgin-pussy|Virgin Pussy",
            "white|White",
            "young-black|Young Black",
            "trans|Trans",
            "shemale|Shemale",
            "gay|Gay",
            "pegging|Pegging",
            "femboy|Femboy",
            "sissy|Sissy",
            "bbc|BBC",
            "teen|Teen",
            "doggystyle|Doggystyle",
            "cowgirl|Cowgirl",
            "deepthroat|Deepthroat",
            "facial|Facial",
            "fingering|Fingering",
            "pussy|Pussy",
            "ass|Ass",
            "tits|Tits",
            "petite|Petite",
            "bbw|BBW",
            "curvy|Curvy",
            "interracial|Interracial",
            "gangbang|Gangbang",
            "orgy|Orgy",
            "striptease|Striptease",
            "twerk|Twerk",
            "onlyfans|OnlyFans",
            "webcam|Webcam",
            "tiktok|TikTok",
        )
    }
}
