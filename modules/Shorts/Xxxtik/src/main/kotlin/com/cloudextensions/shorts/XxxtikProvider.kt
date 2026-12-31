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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Vertical videos of XXXTik. The tag listing pages by the id of the last post of the previous page.
 * Only the public name of the author is read, nothing else about the author is kept. */
class XxxtikProvider : ShortsProvider() {
    override var name = "XXXTik"
    override var mainUrl = "https://xxxtik.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(*genreList().filter { it.first in picked() }.map { it.first to it.second }
            .toTypedArray())

    private class Item(
        val uuid: String,
        val title: String,
        val poster: String?,
        val stream: String,
        val hls: Boolean,
        val tags: List<String> = emptyList(),
        val description: String? = null,
        val author: String? = null,
        val media: String? = null,
    )

    /** cursors[genre][n] is the cursor that starts page n + 1, the id of the last post of page n + 1 is not known before */
    private val cursors = ConcurrentHashMap<String, MutableList<String>>()

    private fun tagsOf(post: JSONObject): List<String> = shortsJsonTags(post)

    private fun parse(post: JSONObject): Item? {
        val uuid = post.optString("uuid").ifBlank { return null }
        val uid = post.optString("uid")
        val description = jsonText(post, "description").orEmpty()
        val source = post.optString("source")
        val tags = tagsOf(post)
        if (isUnsafe(description, source, *tags.toTypedArray()) || isSpam(description, source)) return null
        val media = MEDIA
        val stream: String
        val hls: Boolean
        if (uid.isNotBlank()) {
            stream = "$media$uid/master.m3u8"
            hls = true
        } else if (post.optBoolean("redgifs")) {
            stream = post.optString("redGifsVideoUrl").substringBefore('#').takeIf { it.startsWith("http") }
                ?: return null
            hls = false
        } else {
            return null
        }
        val poster = if (uid.isNotBlank()) "$media$uid/thumbnail.webp"
        else post.optString("redGifsThumbnailUrl").ifBlank { null }
        val cleaned = description.replace(Regex("\\s+"), " ").trim()
        val missing = setOf("null", "undefined", "none")
        val usable = cleaned.takeUnless { it.lowercase() in missing }.orEmpty()
        val author = jsonText(post.optJSONObject("author"), "name")
            ?.takeUnless { it.lowercase() in missing }
        val title = usable.ifEmpty {
            tags.map { it.trim() }.filter { it.isNotEmpty() && it.lowercase() !in missing }.take(3).joinToString(", ")
        }.ifEmpty { author.orEmpty() }.ifEmpty { "XXXTik" }
        // A post that was uploaded again gets another uid, but keeps the RedGifs video it came from
        val redgifs = REDGIFS.find(source)?.groupValues?.get(1)?.lowercase()
        val mediaKey = when {
            redgifs != null -> "redgifs:$redgifs"
            uid.isNotBlank() -> "xxxtik:$uid"
            else -> null
        }
        return Item(
            uuid, title, poster, stream, hls, tags,
            jsonText(post, "description"), jsonText(post.optJSONObject("author"), "name"),
            mediaKey,
        )
    }

    private suspend fun fetch(genre: String, cursor: String?): JSONArray? {
        val hosts = listOf(API, API_SECONDARY)
        for (host in hosts) {
            val url = "$host/post/tag/$genre" + if (cursor == null) "" else "?cursor=$cursor"
            val text = runCatching {
                app.get(url, headers = mapOf("Origin" to mainUrl, "Referer" to "$mainUrl/")).text
            }.getOrNull() ?: continue
            val array = runCatching { JSONArray(text) }.getOrNull() ?: continue
            return array
        }
        return null
    }

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val known = cursors.getOrPut(genre) { mutableListOf() }
        var array: JSONArray? = null
        // Walk forward from the latest known page when a later page is asked for first
        var current = synchronized(known) { minOf(page, known.size + 1) }
        while (current <= page) {
            val cursor = if (current == 1) null else synchronized(known) { known.getOrNull(current - 2) } ?: break
            array = fetch(genre, cursor) ?: break
            if (array.length() == 0) break
            val last = array.optJSONObject(array.length() - 1)?.optString("id").orEmpty()
            synchronized(known) {
                if (last.isNotBlank() && known.size == current - 1) known += last
            }
            current++
        }
        val posts = array ?: return emptyList<SearchResponse>() to false
        if (current <= page) return emptyList<SearchResponse>() to false
        val cards = ArrayList<SearchResponse>()
        for (i in 0 until posts.length()) {
            val item = posts.optJSONObject(i)?.let { parse(it) } ?: continue
            val cardUrl = mainUrl + "/feed/" + item.uuid
            rememberShortsInfo(cardUrl, item.tags, item.description, item.author, item.media)
            cards += newMovieSearchResponse(item.title, cardUrl, TvType.NSFW) {
                posterUrl = item.poster
            }
        }
        return cards to (posts.length() >= 20)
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

    private suspend fun postOf(url: String): Item? {
        val uuid = url.trimEnd('/').substringAfterLast('/')
        if (!UUID.matches(uuid)) return null
        for (host in listOf(API, API_SECONDARY)) {
            val text = runCatching {
                app.get("$host/post/$uuid", headers = mapOf("Origin" to mainUrl, "Referer" to "$mainUrl/")).text
            }.getOrNull() ?: continue
            val post = runCatching { JSONObject(text) }.getOrNull() ?: continue
            if (post.optString("uuid").isBlank()) continue
            return parse(post)
        }
        return null
    }

    override suspend fun load(url: String): LoadResponse? {
        val item = postOf(url) ?: return null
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
        val item = postOf(data) ?: return false
        callback(
            newExtractorLink(
                name,
                name,
                item.stream,
                if (item.hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO,
            ) { referer = "$mainUrl/" }
        )
        return true
    }

    companion object {
        private const val API = "https://xxxtik-apix-s2l6l.ondigitalocean.app"
        private const val API_SECONDARY = "https://xxxtik-api-iw98m.ondigitalocean.app"
        private const val MEDIA = "https://p5rn.com/cdn/production/media/0312/"
        private val REDGIFS = Regex("(?i)redgifs[.]com/(?:watch/|ifr/)?([a-z0-9]+)")
        private val UUID = Regex("[0-9a-fA-F-]{36}")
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
