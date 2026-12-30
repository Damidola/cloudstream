package com.cloudextensions.shorts

import com.cloudextensions.russian.EPornerPlayer
import com.cloudextensions.russian.EmbeddedPlayers
import com.cloudextensions.russian.Playback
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
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import org.jsoup.nodes.Document

/** Short videos (up to 10 minutes) of TubeBDSM. The site has no vertical shorts section, its
 * "shorts", "vertical" and "tiktok" pages are ordinary long videos, so the category pages are
 * asked for videos of 0-10 minutes. Only sources with a known player are kept: BDSMx (vid-bx.com)
 * and Eporner. Paid previews (FapHouse and others show "preview / full") are skipped. */
class TubeBDSMShortsProvider : ShortsProvider() {
    override var name = "TubeBDSM Shorts"
    override var mainUrl = "https://www.tubebdsm.com"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override fun shortsGenres(): Array<String> = GENRES

    override val mainPage
        get() = mainPageOf(*genreList().filter { it.first in picked() }.map { it.first to it.second }
            .toTypedArray())

    private val headers = mapOf(
        "User-Agent" to AGENT,
        "Accept-Language" to "en-US,en;q=0.9",
    )

    private fun listingUrl(genre: String, page: Int) =
        "$mainUrl/category/$genre?filter%5Bduration%5D=0-600&filter%5Border_by%5D=popular" +
            if (page > 1) "&page=$page" else ""

    /** The destination of a TubeBDSM /out/?l=... link, the same record the TubeBDSM plugin reads */
    private fun destination(href: String): String? {
        val uri = runCatching { URI(href) }.getOrNull() ?: return null
        if (uri.host?.removePrefix("www.") != "tubebdsm.com" || uri.path != "/out/") {
            return href.takeIf { it.startsWith("http") }
        }
        val token = uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("l=") }
            ?.substring(2)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?: return null
        val buffer = runCatching { Base64.getUrlDecoder().decode(token + "=".repeat((4 - token.length % 4) % 4)) }
            .getOrNull() ?: return null
        val end = minOf(80, buffer.size - 7)
        for (index in 1 until end) {
            val size = buffer[index].toInt() and 0xff
            if ((buffer[index - 1].toInt() and 0xff) != 0xd9 || size < 12 || size > buffer.size - index - 1) continue
            val value = String(buffer, index + 1, size, Charsets.UTF_8)
            if (value.any { it.isWhitespace() || it.isISOControl() }) continue
            return value.takeIf { it.startsWith("http") }
        }
        return null
    }

    private fun host(url: String): String =
        runCatching { URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault("")

    private fun seconds(text: String): Int? {
        val parts = text.split(':').map { it.trim().toIntOrNull() ?: return null }
        if (parts.isEmpty()) return null
        return parts.fold(0) { sum, part -> sum * 60 + part }
    }

    private fun parse(document: Document): List<SearchResponse> {
        val cards = ArrayList<SearchResponse>()
        for (card in document.select(".card.sub:has(img)")) {
            val link = card.selectFirst("a.item-link[href]") ?: continue
            val title = (link.attr("title").ifBlank { card.selectFirst("img")?.attr("alt").orEmpty() }).trim()
            if (title.isEmpty() || isUnsafe(title) || isSpam(title)) continue
            val badge = card.selectFirst(".item-meta-container .badge.float-end")?.text().orEmpty()
            val times = TIME.findAll(badge).map { it.value }.toList()
            // "preview / full" is a paid video, only its preview can be watched
            if (times.size != 1) continue
            val length = seconds(times[0]) ?: continue
            if (length < MIN_SECONDS || length > MAX_SECONDS) continue
            val target = destination(link.absUrl("href").ifBlank { mainUrl + link.attr("href") }) ?: continue
            if (host(target) !in PLAYABLE) continue
            val poster = card.selectFirst("img")?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                ?.takeIf { it.startsWith("http") }
            cards += newMovieSearchResponse(title, target, TvType.NSFW) {
                posterUrl = poster
            }
        }
        return cards
    }

    private suspend fun listing(genre: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val document = runCatching { app.get(listingUrl(genre, page), headers = headers).document }.getOrNull()
            ?: return emptyList<SearchResponse>() to false
        val raw = document.select(".card.sub:has(img)").size
        return parse(document) to (raw >= 60)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (cards, hasNext) = listing(request.data, page)
        return newHomePageResponse(request.name, cards, hasNext)
    }

    /** Every picked genre in turn, one page of each after the other */
    override suspend fun search(query: String, page: Int): SearchResponseList {
        val picked = picked()
        val genre = picked[(page - 1).mod(picked.size)]
        val (cards, hasNext) = listing(genre, (page - 1) / picked.size + 1)
        return newSearchResponseList(cards, hasNext || picked.size > 1)
    }

    override suspend fun load(url: String): LoadResponse? {
        val target = destination(url) ?: url
        if (isUnsafe(target)) return null
        val document = runCatching { app.get(target, headers = headers).document }.getOrNull()
        val title = document?.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.ifEmpty { null } ?: document?.title()?.substringBefore(" - ")?.trim()?.ifEmpty { null }
            ?: "TubeBDSM"
        if (isUnsafe(title)) return null
        val poster = document?.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.startsWith("http") }
        return newMovieLoadResponse(title, url, TvType.NSFW, target) { posterUrl = poster }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val target = destination(data) ?: data
        val response = runCatching { app.get(target, headers = headers) }.getOrNull() ?: return false
        val document = response.document
        val page = document.location().ifBlank { target }
        val sources: List<Playback.Source> = when (host(page)) {
            "eporner.com" -> EPornerPlayer.sources(document)
            "bdsmx.tube", "bdsmx-porn.com" -> EmbeddedPlayers.abSources(document)
            else -> emptyList()
        }
        var count = 0
        for (source in sources.distinctBy { it.url }) {
            val type = if (source.url.substringBefore('?').endsWith(".m3u8", true)) ExtractorLinkType.M3U8
                else ExtractorLinkType.VIDEO
            callback(
                newExtractorLink(name, name, source.url, type) {
                    referer = page
                }
            )
            count++
        }
        return count > 0
    }

    companion object {
        private const val MIN_SECONDS = 8
        private const val MAX_SECONDS = 600
        private const val AGENT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        private val TIME = Regex("\\d+(?::\\d+)+")
        private val PLAYABLE = setOf("eporner.com", "vid-bx.com", "bdsmx.tube", "bdsmx-porn.com")

        private val GENRES = arrayOf(
            "bdsm|BDSM",
            "bondage|Bondage",
            "femdom|Femdom",
            "domination|Domination",
            "humiliation|Humiliation",
            "slave|Slave",
            "tied-up|Tied Up",
            "lesbian-bdsm|Lesbian BDSM",
            "latex|Latex",
        )
    }
}
