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

/** Vertical videos of Waptap, from the public API of the site: /v1/media?type=hashtag&tag=... */
class WaptapProvider : ShortsProvider() {
    override var name = "Waptap"
    override var mainUrl = "https://waptap.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(*genreList().filter { it.first in picked() }.map { it.first to it.second }
            .toTypedArray())

    private class Item(
        val slug: String, val title: String, val poster: String?, val video: String, val tags: List<String>,
        val description: String? = null, val author: String? = null, val media: String? = null,
    )

    private fun parse(json: JSONObject): List<Item> {
        val items = json.optJSONObject("data")?.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (item.optBoolean("is_advertisement") || item.optBoolean("is_locked")) continue
            val slug = item.optString("slug")
            if (slug.isBlank()) continue
            val file = item.optJSONObject("file_data") ?: continue
            val video = file.optString("url").takeIf { it.startsWith("http") } ?: continue
            val description = jsonText(item, "description").orEmpty()
            val tags = ArrayList<String>()
            item.optJSONArray("hashtags")?.let { array ->
                for (t in 0 until array.length()) array.optJSONObject(t)?.optString("hashtag")?.let { tags += it }
            }
            if (isUnsafe(description, *tags.toTypedArray()) || isSpam(description, item.optString("target_url"))) continue
            val cleaned = description.replace(Regex("#\\S+"), "").trim()
            val title = cleaned.takeUnless { it.lowercase() in setOf("null", "undefined", "none") }.orEmpty()
                .ifEmpty { tags.joinToString(" ") { "#" + it } }
                .ifEmpty { "Waptap" }
            val creator = item.optJSONObject("creator")
            val author = if (item.optBoolean("hide_profile")) null
                else jsonText(creator, "username") ?: jsonText(creator, "display_name")
            // The same file has the same hash, also when it was posted again under another slug
            val hash = (jsonText(item, "hash") ?: jsonText(file, "hash"))?.lowercase()
            out += Item(
                slug, title, file.optString("cover_url").ifBlank { null }, video,
                cleanShortsTags(tags + shortsJsonTags(item) + shortsHashtags(description)), description, author,
                hash?.let { "waptap:$it" },
            )
        }
        return out
    }

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val url = "https://api.waptap.com/v1/media?type=hashtag&tag=$genre&per_page=20&show_adult_content=2&page=$page"
        val json = runCatching {
            JSONObject(app.get(url, headers = mapOf("Origin" to mainUrl, "Referer" to "$mainUrl/")).text)
        }.getOrNull() ?: return emptyList<SearchResponse>() to false
        val items = parse(json)
        val raw = json.optJSONObject("data")?.optJSONArray("items")?.length() ?: 0
        return items.map { item ->
            run {
                val cardUrl = mainUrl + "/tag/" + genre + "/" + item.slug
                rememberShortsInfo(cardUrl, item.tags, item.description, item.author, item.media)
                newMovieSearchResponse(item.title, cardUrl, TvType.NSFW) {
                    posterUrl = item.poster
                }
            }
        } to (raw >= 20)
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

    /** The page of a video has its file in the VideoObject data and the text in the meta tags */
    private suspend fun videoOf(url: String): Item? {
        val html = app.get(url).text
        val video = Regex("\"contentUrl\":\"(https://[^\"]+\\.mp4[^\"]*)\"").find(html)?.groupValues?.get(1)
            ?: return null
        val description = Regex("""<meta name="description" content="([^"]*)"""").find(html)?.groupValues?.get(1).orEmpty()
        val tags = Regex("""href="/tag/([^"/]+)"""").findAll(html).map { it.groupValues[1] }.toList()
        if (isUnsafe(description, *tags.toTypedArray()) || isSpam(description)) return null
        val poster = Regex("\"thumbnailUrl\":\"([^\"]+)\"").find(html)?.groupValues?.get(1)
        val title = description.replace(Regex("#\\S+"), "").trim().ifEmpty { "Waptap" }
        val document = org.jsoup.Jsoup.parse(html)
        // Tags of this video itself; the site also has a separate list of related tags
        val shown = document.select("a.bg-waptap-pink[href^=/tag/]").map { it.text().trim() }
        val own = cleanShortsTags(
            shortsHashtags(org.jsoup.parser.Parser.unescapeEntities(description, false)) +
                shown + htmlShortsInfo(document).tags
        )
        return Item(url.substringAfterLast('/'), title, poster, video, own.ifEmpty { tags }, description)
    }

    override suspend fun load(url: String): LoadResponse? {
        val item = videoOf(url) ?: return null
        return withShortsInfo(
            newMovieLoadResponse(item.title, url, TvType.NSFW, item.video) { posterUrl = item.poster },
            url, item.tags, item.description,
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val video = if (data.startsWith("https://cdn.waptap.com/")) data else videoOf(data)?.video ?: return false
        callback(
            newExtractorLink(name, name, video, ExtractorLinkType.VIDEO) {
                referer = "$mainUrl/"
            }
        )
        return true
    }

    companion object {
        private val GENRES = arrayOf(
            "amateur|Amateur",
            "homemade|Homemade",
            "pov|POV",
            "bigtits|Big Tits",
            "bigass|Big Ass",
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
            "hentai|Hentai",
            "bdsm|BDSM",
            "bondage|Bondage",
            "spanking|Spanking",
            "femdom|Femdom",
            "fetish|Fetish",
            "latex|Latex",
            "feet|Feet",
            "trans|Trans",
            "shemale|Shemale",
            "gay|Gay",
            "pegging|Pegging",
            "femboy|Femboy",
            "sissy|Sissy",
            "cuckold|Cuckold",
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
            "striptease|Striptease",
            "twerk|Twerk",
            "onlyfans|OnlyFans",
            "webcam|Webcam",
            "tiktok|TikTok",
        )
    }
}
