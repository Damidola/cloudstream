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
import org.jsoup.Jsoup

/** Shared base for WordPress-powered TikTok porn sites that expose /wp-json/wp/v2/posts. */
abstract class WordPressShortsProvider : ShortsProvider() {
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private fun cleanTitle(raw: String): String {
        val text = Jsoup.parse(raw).text().replace(Regex("\\s+"), " ").trim()
        return text.ifBlank { name }
    }

    private fun extractTerms(post: JSONObject): List<String> {
        val out = ArrayList<String>()
        val terms = post.optJSONObject("_embedded")?.optJSONArray("wp:term") ?: return out
        for (i in 0 until terms.length()) {
            val group = terms.optJSONArray(i) ?: continue
            for (j in 0 until group.length()) {
                val term = group.optJSONObject(j) ?: continue
                val n = term.optString("name").trim()
                if (n.isNotEmpty()) out += n
            }
        }
        return cleanShortsTags(out)
    }

    private fun extractPoster(post: JSONObject): String? {
        val media = post.optJSONObject("_embedded")?.optJSONArray("wp:featuredmedia")?.optJSONObject(0)
        val src = media?.optString("source_url")?.takeIf { it.startsWith("http") }
        if (src != null) return src
        val rendered = post.optJSONObject("content")?.optString("rendered").orEmpty()
        return POSTER_RE.find(rendered)?.groupValues?.get(1)
    }

    protected open suspend fun extractVideosFromPage(url: String, html: String): List<Pair<String, Boolean>> {
        val normalized = html.replace("\\/", "/")
        val found = LinkedHashMap<String, Boolean>()
        for (m in VIDEO_RE.findAll(normalized)) {
            val u = m.value.replace("&amp;", "&")
            if (u.contains("/preview", true) && found.isNotEmpty()) continue
            val isHls = u.contains(".m3u8", true)
            found.putIfAbsent(u, isHls)
        }
        return found.entries.map { it.key to it.value }
    }

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val filter = when {
            genre.startsWith("cat:") -> "&categories=" + genre.removePrefix("cat:")
            genre.startsWith("tag:") -> "&tags=" + genre.removePrefix("tag:")
            else -> ""
        }
        val url = "$mainUrl/wp-json/wp/v2/posts?per_page=20&page=$page&_embed=1$filter"
        val array = runCatching {
            JSONArray(app.get(url, headers = mapOf("Referer" to "$mainUrl/")).text)
        }.getOrNull() ?: return emptyList<SearchResponse>() to false
        val cards = ArrayList<SearchResponse>()
        for (i in 0 until array.length()) {
            val post = array.optJSONObject(i) ?: continue
            val link = post.optString("link").takeIf { it.startsWith("http") } ?: continue
            val title = cleanTitle(post.optJSONObject("title")?.optString("rendered").orEmpty())
            val tags = extractTerms(post)
            if (isUnsafe(title, *tags.toTypedArray()) || isSpam(title)) continue
            val poster = extractPoster(post)
            rememberShortsInfo(link, tags, null, null)
            cards += newMovieSearchResponse(title, link, TvType.NSFW) {
                posterUrl = poster
            }
        }
        return cards to (array.length() >= 20)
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
        val html = runCatching { app.get(url, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull()
            ?: return null
        val doc = Jsoup.parse(html)
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.ifBlank { null } ?: doc.title().trim().ifBlank { name }
        val info = htmlShortsInfo(doc)
        val pageTags = doc.select("a[rel=tag], a[href*=/tag/], a[href*=/category/]")
            .map { it.text().trim() }.filter { it.isNotEmpty() && it.length <= 32 }
        val allTags = cleanShortsTags(info.tags + pageTags)
        if (isUnsafe(title, *allTags.toTypedArray()) || isSpam(title)) return null
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.startsWith("http") }
        return withShortsInfo(
            newMovieLoadResponse(title, url, TvType.NSFW, url) { posterUrl = poster },
            url, allTags, info.description, info.author,
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val html = runCatching { app.get(data, headers = mapOf("Referer" to "$mainUrl/")).text }.getOrNull()
            ?: return false
        val videos = extractVideosFromPage(data, html)
        if (videos.isEmpty()) return false
        // Prefer HLS first, then MP4
        val ordered = videos.sortedByDescending { it.second }
        for ((videoUrl, isHls) in ordered) {
            callback(
                newExtractorLink(
                    name, name, videoUrl,
                    if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) { referer = "$mainUrl/" }
            )
        }
        return true
    }

    companion object {
        private val VIDEO_RE = Regex(
            """https?://[^"'s<>\]+.(?:m3u8|mp4)(?:?[^"'s<>\]*)?""",
            RegexOption.IGNORE_CASE
        )
        private val POSTER_RE = Regex("""poster=["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
    }
}
