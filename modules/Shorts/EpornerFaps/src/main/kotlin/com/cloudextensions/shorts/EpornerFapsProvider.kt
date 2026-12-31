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

/** Vertical short videos of Eporner, https://www.eporner.com/faps/. The feed of the site has no
 * genres, so the picked genres are matched against the tags of the videos. */
class EpornerFapsProvider : ShortsProvider() {
    override var name = "Eporner FAPS"
    override var mainUrl = "https://www.eporner.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(*genreList().filter { it.first in picked() }.map { it.first to it.second }
            .toTypedArray())

    private class Item(
        val id: String,
        val lid: String,
        val title: String,
        val poster: String?,
        val tags: List<String>,
        val vertical: Boolean,
    )

    private fun parse(json: JSONObject): List<Item> {
        val items = json.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val tags = ArrayList<String>()
            rememberShortsInfo(
                mainUrl + "/faps/" + item.optString("short_lid") + "/",
                shortsJsonTags(item),
                jsonText(item, "description"),
                jsonText(item.optJSONObject("uploader"), "name") ?: jsonText(item.optJSONObject("creator"), "name"),
            )
            item.optJSONArray("tags")?.let { array ->
                for (t in 0 until array.length()) array.optJSONObject(t)?.optString("name")
                    ?.let { tags += it }
            }
            out += Item(
                item.optString("id"),
                item.optString("short_lid"),
                item.optString("title").trim(),
                item.optString("poster").ifBlank { null },
                tags,
                item.optInt("height") > item.optInt("width"),
            )
        }
        return out
    }

    private fun matches(item: Item, genre: String): Boolean {
        if (genre == ALL) return true
        val words = GENRE_TAGS[genre] ?: listOf(genre)
        return item.tags.any { tag -> words.any { tag.contains(it, ignoreCase = true) } } ||
            words.any { item.title.contains(it, ignoreCase = true) }
    }

    private fun card(item: Item) = newMovieSearchResponse(
        item.title.ifEmpty { "FAPS" }, "$mainUrl/faps/${item.lid}/", TvType.NSFW
    ) { posterUrl = item.poster }

    /** Walks the feed of the site from the beginning until enough videos of the genres are found.
     * The cursor of every page is kept, so the next page of the feed goes on where this one ended. */
    private val cursors = HashMap<String, MutableList<String?>>()

    private suspend fun page(genres: List<String>, page: Int): Pair<List<SearchResponse>, Boolean> {
        val key = genres.joinToString(",")
        val list = synchronized(cursors) { cursors.getOrPut(key) { mutableListOf(null) } }
        if (page <= 1) synchronized(cursors) {
            list.clear()
            list += null
        }
        var cursor: String? = synchronized(cursors) { list.getOrNull(page - 1) }
        // Pages can be asked out of order, so the cursors before this one are read first
        while (synchronized(cursors) { list.size < page }) {
            val last = synchronized(cursors) { list.last() }
            if (synchronized(cursors) { list.size > 1 } && last == null) break
            val url = "$mainUrl/faps/feed/?order=new&orient=straight" +
                (last?.let { "&cursor=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
            val json = feed(url) ?: break
            val next = json.optString("next_cursor").takeIf { it.isNotBlank() && it != "null" }
            synchronized(cursors) { list += next }
        }
        if (page > 1 && synchronized(cursors) { list.size < page || list[page - 1] == null && list.size == page })
            return emptyList<SearchResponse>() to false
        cursor = synchronized(cursors) { list.getOrNull(page - 1) }
        val found = LinkedHashMap<String, SearchResponse>()
        val others = LinkedHashMap<String, SearchResponse>()
        var ended = false
        for (attempt in 0 until MAX_REQUESTS) {
            val url = "$mainUrl/faps/feed/?order=new&orient=straight" +
                (cursor?.let { "&cursor=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
            val json = feed(url) ?: break
            for (item in parse(json)) {
                if (!item.vertical || item.lid.isEmpty() || isUnsafe(item.title, *item.tags.toTypedArray())) continue
                if (genres.none { matches(item, it) }) {
                    others[item.lid] = card(item)
                    continue
                }
                found[item.lid] = card(item)
            }
            val next = json.optString("next_cursor").takeIf { it.isNotBlank() && it != "null" }
            cursor = next
            if (next == null) {
                ended = true
                break
            }
            if (found.size >= WANTED) break
        }
        synchronized(cursors) {
            if (list.size == page) list += cursor
            else if (list.size > page) list[page] = cursor
        }
        // The chosen genre can be rare in this feed, so other vertical videos are shown instead of nothing
        val cards = if (found.isEmpty()) others.values.toList() else found.values.toList()
        return cards to (!ended && cursor != null)
    }

    /** The feed answers 403 age_verification until the 18+ confirmation cookie of the site is sent */
    private suspend fun feed(url: String): JSONObject? = runCatching {
        JSONObject(app.get(url, headers = headers).text)
    }.getOrNull()

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val genre = request.data
        val (cards, hasNext) = page(listOf(genre), page)
        return newHomePageResponse(request.name, cards, hasNext)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val (cards, hasNext) = page(picked(), page)
        return newSearchResponseList(cards, hasNext)
    }

    private suspend fun fapsPage(url: String) = app.get(url, headers = headers)

    override suspend fun load(url: String): LoadResponse? {
        val html = fapsPage(url).text
        val boot = bootOf(html) ?: return null
        val lid = url.trimEnd('/').substringAfterLast('/')
        val items = parse(boot)
        val item = items.firstOrNull { it.lid == lid } ?: return null
        if (isUnsafe(item.title, *item.tags.toTypedArray())) return null
        // The shorts feed only lists a few tags; the full video page has all of its categories and tags
        val array = boot.optJSONArray("items")
        var original: String? = null
        if (array != null) for (i in 0 until array.length()) {
            val entry = array.optJSONObject(i) ?: continue
            if (entry.optString("short_lid") == lid) {
                original = jsonText(entry, "original_url") ?: jsonText(entry, "lid")?.let { "/video-$it/" }
                break
            }
        }
        val fullPage = original?.takeIf { it.startsWith("/video-") || it.startsWith(mainUrl + "/video-") }
            ?.let { if (it.startsWith("/")) mainUrl + it else it }
        val full = if (fullPage == null) null else try {
            kotlinx.coroutines.withTimeoutOrNull(3500L) { fapsPage(fullPage).document }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val fullInfo = full?.let { htmlShortsInfo(it) }
        val fullTags = full?.select(
            ".video-info-tags li[class*=vit-category] a, .video-info-tags li[class*=vit-tag] a, " +
                ".video-info-tags li[class*=vit-pornstar] a"
        )?.map { it.text().trim() }?.filter { it.isNotEmpty() && !it.equals("Uncategorized", true) }.orEmpty()
        return withShortsInfo(
            newMovieLoadResponse(item.title.ifEmpty { "FAPS" }, url, TvType.NSFW, item.id) {
                posterUrl = item.poster
                tags = item.tags
            },
            url,
            fullTags + fullInfo?.tags.orEmpty(),
            fullInfo?.description,
        )
    }

    private fun bootOf(html: String): JSONObject? {
        val marker = "id=\"ep-shorts-boot\">"
        val start = html.indexOf(marker).takeIf { it >= 0 } ?: return null
        val from = start + marker.length
        val end = html.indexOf("</script>", from).takeIf { it > from } ?: return null
        return runCatching { JSONObject(html.substring(from, end)) }.getOrNull()
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val response = fapsPage("$mainUrl/faps/")
        val token = Regex("data-csrf=\"([^\"]+)\"").find(response.text)?.groupValues?.get(1)
            ?: return false
        val json = runCatching {
            JSONObject(
                app.post(
                    "$mainUrl/faps/playback/",
                    data = mapOf("short_id" to data, "item" to "1", "csrf_token" to token),
                    headers = mapOf(
                        "X-CSRF-TOKEN" to token,
                        "Accept" to "application/json",
                        "Referer" to "$mainUrl/faps/",
                    ),
                    cookies = response.cookies + AGE_COOKIE,
                ).text
            )
        }.getOrNull() ?: return false
        var count = 0
        for (key in listOf("url", "fallback_url")) {
            val url = json.optString(key).takeIf { it.startsWith("http") } ?: continue
            callback(
                newExtractorLink(name, name, url, ExtractorLinkType.VIDEO) {
                    referer = "$mainUrl/"
                }
            )
            count++
        }
        return count > 0
    }

    companion object {
        private const val ALL = "all"
        private const val WANTED = 6
        private const val MAX_REQUESTS = 12
        private val AGE_COOKIE = mapOf("ageverif_accepted" to "T")
        private val headers = mapOf(
            "User-Agent" to AGENT,
            "Accept" to "application/json, text/html",
            "Referer" to "https://www.eporner.com/faps/",
            "Cookie" to "ageverif_accepted=T",
        )
        private const val AGENT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Mobile Safari/537.36"

        private val GENRES = arrayOf(
            "all|All",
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
            "hentai|Hentai",
            "bdsm|BDSM",
            "bondage|Bondage",
            "spanking|Spanking",
            "femdom|Femdom",
            "fetish|Fetish",
            "latex|Latex",
            "feet|Feet",
            "japanese|Japanese",
            "pov-porn|POV",
            "indian|Indian",
            "bbw|BBW",
            "pinay|Pinay",
            "asmr|ASMR",
            "big-dick|Big Dick",
            "cuckold|Cuckold",
            "footjob|Footjob",
            "group-sex|Group Sex",
            "indonesia|Indonesia",
            "interracial|Interracial",
            "massage|Massage",
            "mature|Mature",
            "orgy|Orgy",
            "stepmom|Stepmom",
            "stepsister|Stepsister",
            "teens|Teen",
            "vintage|Vintage",
            "gay|Gay",
            "lesbians|Lesbian",
            "shemale|Transgender",
            "4k-porn|4K Ultra HD",
            "60fps|60 FPS",
            "ai|AI",
            "bisexual|Bisexual",
            "bukkake|Bukkake",
            "casting|Casting",
            "compilation|Compilation",
            "double-penetration|Double Penetration",
            "fat|Fat",
            "fisting|Fisting",
            "for-women|For Women",
            "gloryhole|Gloryhole",
            "handjob|Handjob",
            "hd-1080p|HD Porn 1080p",
            "hd-sex|HD Sex",
            "hotel|Hotel",
            "hotwife|Hotwife",
            "housewives|Housewives",
            "hq-porn|HQ",
            "masturbation|Masturbation",
            "nurse|Nurses",
            "office|Office",
            "old-man|Older Men",
            "outdoor|Outdoor",
            "pawg|PAWG",
            "petite|Petite",
            "pornstar|Pornstar",
            "pregnant|Pregnant",
            "small-tits|Small Tits",
            "striptease|Striptease",
            "students|Students",
            "swingers|Swinger",
            "toys|Toys",
            "uncategorized|Uncategorized",
            "uniform|Uniform",
            "vr-porn|VR",
            "webcam|Webcam",
            "sleep|Sleep",
            "doctor|Doctor",
        )

        private val GENRE_TAGS = mapOf(
            "bdsm" to listOf("bdsm", "bondage", "spank"),
            "bondage" to listOf("bondage", "tied"),
            "spanking" to listOf("spank"),
            "femdom" to listOf("femdom", "mistress", "domination"),
            "fetish" to listOf("fetish", "latex", "feet"),
            "latex" to listOf("latex", "leather"),
            "feet" to listOf("feet", "footjob"),
            "amateur" to listOf("amateur"),
            "homemade" to listOf("homemade"),
            "pov" to listOf("pov"),
            "big-tits" to listOf("big tits", "bigtits", "busty"),
            "big-ass" to listOf("big ass", "bigass", "pawg"),
            "blowjob" to listOf("blowjob", "bj", "oral"),
            "creampie" to listOf("creampie"),
            "cumshot" to listOf("cumshot", "cum", "facial"),
            "milf" to listOf("milf", "mature"),
            "lesbian" to listOf("lesbian"),
            "threesome" to listOf("threesome", "3some"),
            "blonde" to listOf("blonde"),
            "brunette" to listOf("brunette"),
            "redhead" to listOf("redhead"),
            "asian" to listOf("asian", "japanese"),
            "latina" to listOf("latina"),
            "ebony" to listOf("ebony"),
            "russian" to listOf("russian"),
            "solo" to listOf("solo", "masturbation"),
            "squirt" to listOf("squirt"),
            "hardcore" to listOf("hardcore"),
            "rough" to listOf("rough"),
            "public" to listOf("public"),
            "lingerie" to listOf("lingerie"),
            "cosplay" to listOf("cosplay"),
            "hentai" to listOf("hentai", "anime"),
            "anal" to listOf("anal"),
        )
    }
}
