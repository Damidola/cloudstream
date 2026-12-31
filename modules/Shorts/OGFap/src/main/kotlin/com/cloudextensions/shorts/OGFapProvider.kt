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

class OGFapProvider : ShortsProvider() {
    override var name = "OGFap"
    override var mainUrl = "https://ogfap.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(
            *genreList().filter { it.first in picked() }.map { it.first to it.second }.toTypedArray()
        )

    private val cachedVideos = ConcurrentHashMap<String, String>()

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        // The site has no working pagination any more (/videos/<tag>/2 redirects to /error)
        if (page > 1) return emptyList<SearchResponse>() to false
        val slug = genre.trim().lowercase().replace(' ', '-').ifBlank { "amateur" }
        val resp = runCatching {
            app.get("$mainUrl/videos/$slug", headers = mapOf("Referer" to "$mainUrl/"))
        }.getOrNull() ?: return emptyList<SearchResponse>() to false
        if (resp.url.contains("/error")) return emptyList<SearchResponse>() to false
        val html = resp.text
        val seen = LinkedHashSet<String>()
        val cards = ArrayList<SearchResponse>()
        for (m in CARD_RE.findAll(html)) {
            val path = m.groupValues[1]
            val uid = m.groupValues[2]
            if (!seen.add(uid)) continue
            val attrs = m.groupValues[3]
            val alt = ATTR_ALT_RE.find(attrs)?.groupValues?.get(1)
            val poster = ATTR_SRC_RE.find(attrs)?.groupValues?.get(1)?.takeIf { it.startsWith("http") }
                ?: "$CDN_MEDIA$uid/thumbnail.webp"
            // Hashtags under the card: <h2 class="post-title ...">#amateur #ass ...
            val tail = html.substring(m.range.last + 1, minOf(html.length, m.range.last + 2500))
            val tagText = POST_TITLE_RE.find(tail)?.groupValues?.get(1).orEmpty()
            val hashTags = shortsHashtags(tagText.replace(Regex("<[^>]*>"), " "))
            val cardUrl = "$mainUrl$path"
            val title = shortsText(org.jsoup.parser.Parser.unescapeEntities(alt.orEmpty(), false))
                ?.takeIf { it.isNotBlank() }
                ?: hashTags.joinToString(" ") { "#$it" }.ifBlank { uid }
            val tags = cleanShortsTags(listOf(genre) + hashTags)
            if (isUnsafe(title, *tags.toTypedArray())) continue
            cachedVideos[cardUrl] = "$CDN_MEDIA$uid/master.m3u8"
            rememberShortsInfo(cardUrl, tags, null, path.removePrefix("/@").substringBefore('/'))
            cards += newMovieSearchResponse(title, cardUrl, TvType.NSFW) { posterUrl = poster }
        }
        return cards to false
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (cards, hasNext) = listing(request.data, page)
        return newHomePageResponse(request.name, cards, hasNext)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val clean = query.trim()
        if (clean.isNotEmpty()) {
            // Every tag is a page: /videos/<tag>
            val (cards, _) = listing(clean, page)
            if (cards.isNotEmpty()) return newSearchResponseList(cards, false)
        }
        val picked = picked()
        val genre = picked[(page - 1).mod(picked.size)]
        val (cards, _) = listing(genre, 1)
        return newSearchResponseList(cards, picked.size > 1)
    }

    override suspend fun load(url: String): LoadResponse? {
        val resp = runCatching {
            app.get(url, headers = mapOf("Referer" to "$mainUrl/"))
        }.getOrNull()
        val html = resp?.text.orEmpty()
        val title = shortsText(
            (OG_TITLE_RE.find(html) ?: TITLE_RE.find(html))?.groupValues?.get(1)?.let {
                org.jsoup.parser.Parser.unescapeEntities(it, false)
            }
        )
        val poster = OG_IMAGE_RE.find(html)?.groupValues?.get(1)
        val uid = uidOf(url)
        if (uid != null) {
            val hls = HLS_RE.find(html.replace("\\/", "/"))?.value
            cachedVideos[url] = hls ?: "$CDN_MEDIA$uid/master.m3u8"
        }
        return withShortsInfo(
            newMovieLoadResponse(title ?: name, url, TvType.NSFW, url) { posterUrl = poster },
            url,
            shortsHashtags(html.substringAfter("poster-meta-content", "").take(3000).replace(Regex("<[^>]*>"), " ")),
        )
    }

    private fun uidOf(url: String): String? {
        VIDEO_PATH_RE.find(url)?.groupValues?.get(1)?.let { return it }
        // Cards of older versions of this plugin: /videos/<genre>#<uid>
        return url.substringAfter('#', "").substringBefore('?').ifBlank { null }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        var video = cachedVideos[data]
        if (video == null) {
            val uid = uidOf(data) ?: return false
            video = "$CDN_MEDIA$uid/master.m3u8"
        }
        val hls = video.contains(".m3u8")
        callback(
            newExtractorLink(
                name, name, video,
                if (hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO,
            ) { referer = "$mainUrl/" }
        )
        return true
    }

    companion object {
        /** Full videos are HLS: <cdn>/media/0312/<uid>/master.m3u8 (preview.mp4 is only a short preview) */
        private const val CDN_MEDIA = "https://porncomx.com/cdn/production/media/0312/"
        private val CARD_RE = Regex("""href="(/@[^"/]+/video/([^"/?#]+))"[^>]*>\s*<img([^>]*)>""")
        private val ATTR_ALT_RE = Regex("""\balt="([^"]*)"""")
        private val ATTR_SRC_RE = Regex("""\bsrc="([^"]*)"""")
        private val POST_TITLE_RE = Regex("""class="post-title[^"]*"[^>]*>(.*?)</h2>""", RegexOption.DOT_MATCHES_ALL)
        private val VIDEO_PATH_RE = Regex("""/@[^/?#]+/video/([^/?#]+)""")
        private val HLS_RE = Regex("""https?://[^"'\s<>\\]+/media/\d+/[^/"'\s<>\\]+/master\.m3u8""")
        private val TITLE_RE = Regex("""<title>([^<]*)</title>""")
        private val OG_TITLE_RE = Regex("""<meta property="og:title" content="([^"]*)"""")
        private val OG_IMAGE_RE = Regex("""<meta property="og:image" content="([^"]*)"""")
        private val GENRES = arrayOf(
            "amateur|Amateur",
            "porn|porn",
            "ass|ass",
            "big-tits|big tits",
            "teen|teen",
            "tits|tits",
            "blowjob|blowjob",
            "big-ass|big ass",
            "pussy|pussy",
            "bbc|bbc",
            "boobs|boobs",
            "blonde|blonde",
            "cute|cute",
            "big-dick|big dic",
            "doggystyle|doggystyle",
            "homemade|homemade",
            "babe|babe",
            "sexy|sexy",
        )
    }
}
