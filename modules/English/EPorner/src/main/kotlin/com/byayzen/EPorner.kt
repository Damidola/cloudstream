package com.byayzen

import com.cloudextensions.russian.ContentPolicy
import com.cloudextensions.russian.EPornerPlayer
import com.cloudextensions.russian.Metadata
import com.cloudextensions.russian.Network
import com.cloudextensions.russian.PageRequest
import com.cloudextensions.russian.Playback
import com.cloudextensions.russian.SearchMetadataSource
import com.cloudextensions.russian.SearchPolicy
import com.cloudextensions.russian.VideoDetail
import com.cloudextensions.russian.applyVideoDuration
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.net.URLEncoder
import java.util.Collections
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private const val API_PAGE_SIZE = 60
private const val KNOWN_VIDEOS = 4000
private val VIDEO_ID = Regex("""/(?:video-|embed/|hd-porn/)([A-Za-z0-9]+)""")

class EPorner : MainAPI(), SearchPolicy, SearchMetadataSource {
    override val requiresListingReview = true

    /** Title and keywords of videos the API already described, so checking a card needs no page */
    private data class Known(val title: String, val tags: List<String>, val duration: String)

    private val known: MutableMap<String, Known> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Known>(256, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Known>?) =
                    size > KNOWN_VIDEOS
            }
        )

    private fun idOf(url: String): String? = VIDEO_ID.find(url)?.groupValues?.get(1)

    private fun clock(seconds: Int) =
        if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%d:%02d".format(seconds / 60, seconds % 60)

    private fun detailOf(video: JSONObject): VideoDetail {
        val title = video.optString("title")
        val tags =
            video.optString("keywords").split(',').map { it.trim() }.filter {
                it.isNotEmpty() && !it.equals(title, ignoreCase = true)
            }
        val seconds = video.optInt("length_sec")
        return VideoDetail(
            title = title,
            poster = video.optJSONObject("default_thumb")?.optString("src")?.takeIf { it.isNotBlank() },
            description = "",
            tags = tags,
            duration = if (seconds > 0) clock(seconds) else "",
            year = video.optString("added").take(4).toIntOrNull(),
        )
    }

    private suspend fun api(url: String): JSONObject? =
        runCatching { JSONObject(app.get(url, referer = mainUrl).text) }.getOrNull()

    private fun apiSearch(params: String, page: Int) =
        "$mainUrl/api/v2/video/search/?$params&per_page=$API_PAGE_SIZE&page=${page.coerceAtLeast(1)}" +
            "&thumbsize=big&format=json"

    private fun JSONObject.cards(): List<SearchResponse> {
        val videos = optJSONArray("videos") ?: return emptyList()
        return (0 until videos.length()).mapNotNull { index ->
            val video = videos.optJSONObject(index) ?: return@mapNotNull null
            val id = video.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val url = video.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val detail = detailOf(video)
            known[id] = Known(detail.title, detail.tags, detail.duration)
            if (detail.duration.isNotBlank()) Metadata.rememberDuration(url, detail.duration)
            newMovieSearchResponse(detail.title, url, TvType.NSFW) {
                this.posterUrl = detail.poster
            }
        }
    }

    private fun JSONObject.hasMore(page: Int) = page < optInt("total_pages")

    private fun metadata(document: Document): VideoDetail =
        VideoDetail(
            title = document.selectFirst("h1")?.text().orEmpty(),
            poster = null,
            description =
                document.selectFirst("#video-description, .video-description")?.text().orEmpty(),
            tags =
                document
                    .select(
                        "div#video-info-tags ul li.vit-category a, div#video-info-tags ul li.vit-tag a"
                    )
                    .map { it.text() },
            duration = "",
            year = null,
        )

    /** The listing already has the title and the tags, otherwise the small API answer is enough */
    override suspend fun searchMetadata(url: String): VideoDetail {
        val id = idOf(url)
        if (id != null) {
            known[id]?.let { saved ->
                return VideoDetail(saved.title, null, "", saved.tags, saved.duration, null)
            }
            val video = api("$mainUrl/api/v2/video/id/?id=$id&thumbsize=small&format=json")
            if (video != null && video.optString("id") == id && video.optString("title").isNotBlank()) {
                val detail = detailOf(video)
                known[id] = Known(detail.title, detail.tags, detail.duration)
                return detail
            }
        }
        return metadata(Network.page(PageRequest(url), mainUrl))
    }

    override var mainUrl = "https://www.eporner.com"
    override var name = "EPorner"
    override val hasMainPage = true
    override var lang = "en"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.NSFW)

    override val mainPage =
        mainPageOf(
            "$mainUrl/" to "Most recent",
            "$mainUrl/most-viewed/" to "Most viewed",
            "$mainUrl/top-rated/" to "Top rated",
            "$mainUrl/longest/" to "Longest",
            "$mainUrl/tag/cowgirl/" to "Cowgirl",
            "$mainUrl/tag/riding/" to "Riding",
            "$mainUrl/tag/turkish/" to "Turkish",
            "$mainUrl/cat/housewives/" to "Housewives",
        )

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    private fun homeParams(data: String): String {
        val path = data.removePrefix(mainUrl).trim('/')
        return when {
            path.isEmpty() -> "order=latest"
            path == "most-viewed" -> "order=most-popular"
            path == "top-rated" -> "order=top-rated"
            path == "longest" -> "order=longest"
            path.startsWith("tag/") || path.startsWith("cat/") ->
                "query=" + encode(path.substringAfter('/').replace('-', ' '))
            else -> "order=latest"
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val answer = api(apiSearch(homeParams(request.data), page))
        if (answer != null) {
            val home = answer.cards()
            val more = home.isNotEmpty() && answer.hasMore(page)
            return newHomePageResponse(HomePageList(request.name, home, more), more)
        }
        // Most viewed and longest put the page number in front: /2/most-viewed/
        val base = request.data.removePrefix(mainUrl).trim('/')
        val url =
            when {
                page <= 1 -> request.data
                base == "most-viewed" || base == "longest" -> "$mainUrl/$page/$base/"
                else -> "${request.data.removeSuffix("/")}/$page/"
            }
        val home =
            app.get(url).document.select("div#vidresults div.mb").mapNotNull { it.toSearchResult() }
        return newHomePageResponse(HomePageList(request.name, home, true), true)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val term = Metadata.clean(query).trim()
        if (term.isBlank() || page < 1) return newSearchResponseList(emptyList(), false)
        val answer = api(apiSearch("query=" + encode(term), page))
        if (answer != null) {
            val results = answer.cards()
            return newSearchResponseList(results, results.isNotEmpty() && answer.hasMore(page))
        }
        val address =
            mainUrl.toHttpUrl().newBuilder().addPathSegment("search").addPathSegment(term.replace(' ', '-'))
        if (page > 1) address.addPathSegment(page.toString())
        val request =
            PageRequest(address.addPathSegment("").build().toString(), allowNotFound = true)
        val document = Network.page(request, mainUrl)
        if (Metadata.emptySearch(document, request))
            return newSearchResponseList(emptyList(), false)
        val results = document.select("#vidresults .mb").mapNotNull { it.toSearchResult() }
        return newSearchResponseList(
            results,
            results.isNotEmpty() &&
                document
                    .select(
                        "a[rel=next], .pagination a[href], .paginationlist a[href], #pagination a[href], " +
                            ".numlist2 a[href]"
                    )
                    .any { it.attr("rel") == "next" || it.text().trim().toIntOrNull() == page + 1 },
        )
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val titleElement = this.selectFirst("p.mbtit a") ?: return null
        val img = this.selectFirst("div.mbimg img")

        val poster =
            fixUrlNull(
                img?.attr("data-src")?.takeIf { it.isNotEmpty() && !it.startsWith("data:") }
                    ?: img?.attr("src")
            )

        val address = fixUrl(titleElement.attr("href"))
        Metadata.rememberDuration(address, this)
        return newMovieSearchResponse(
            titleElement.text(),
            address,
            TvType.NSFW,
        ) {
            this.posterUrl = poster
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse>? = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val document = Network.page(PageRequest(url), mainUrl)
        val detail = metadata(document)
        val title = detail.title.takeIf(String::isNotBlank) ?: return null
        if (!ContentPolicy.accepts(title, detail.tags, detail.description, "EPorner")) {
            throw ErrorLoadingException("Видео скрыто фильтром категорий")
        }
        val poster =
            fixUrlNull(
                document.selectFirst("meta[property=og:image]")?.attr("content")
                    ?: document.selectFirst("video#EPvideo")?.attr("poster")
            )
        val year = document.selectFirst("span.C a")?.text()?.trim()?.toIntOrNull()
        val duration = document.selectFirst("span.vid-length")?.text()?.trim()
        val exactDuration = if (duration?.all(Char::isDigit) == true) "$duration min" else duration
        val recommendations =
            document.select("div#relateddiv div.mb").mapNotNull { it.toRecommendationResult() }
        val actors = document.select("span.valor a").map { Actor(it.text()) }

        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.posterUrl = poster
            this.plot = detail.description
            this.year = year
            this.tags = detail.tags
            applyVideoDuration(exactDuration)
            this.recommendations = recommendations
            addActors(actors)
        }
    }

    private fun Element.toRecommendationResult(): SearchResponse? {
        val titleElement = this.selectFirst("p.mbtit a") ?: return null
        val posterUrl =
            Metadata.poster(this, mainUrl)
                ?: fixUrlNull(
                    this.selectFirst("div.mbimg img")?.attr("data-src")
                        ?: this.selectFirst("div.mbimg img")?.attr("src")
                )
        val address = fixUrl(titleElement.attr("href"))
        Metadata.rememberDuration(address, this)
        return newMovieSearchResponse(
            titleElement.text(),
            address,
            TvType.NSFW,
        ) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val url = fixUrl(data)
        val page = Network.page(PageRequest(url), mainUrl)
        val sources = EPornerPlayer.sources(page)
        return Playback.linksFromPage(name, mainUrl, url, page, sources, subtitleCallback, callback)
    }
}
