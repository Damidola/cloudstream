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
import kotlinx.coroutines.async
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
        val lengths = HashMap<String, Int>()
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
            val streamHost = host(target)
            if (streamHost !in PLAYABLE && streamHost !in STREAM_SITES) continue
            val tags = card.select(".item-tag, .item-tags a, a[href*=/tag/], a[href^=/category/]")
                .map { it.text().trim() }.filter { it.isNotEmpty() }
            if (isUnsafe(*tags.toTypedArray())) continue
            rememberShortsInfo(target, tags, author = card.selectFirst(".item-source")?.text())
            val poster = card.selectFirst("img")?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                ?.takeIf { it.startsWith("http") }
            cards += newMovieSearchResponse(title, target, TvType.NSFW) {
                posterUrl = poster
            }
            lengths[target] = length
        }
        // The shortest first, so that a short length limit still finds videos without many pages
        return cards.sortedBy { lengths[it.url] ?: Int.MAX_VALUE }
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

    private fun bdsmxId(url: String): String? =
        Regex("^/videos?/([0-9]+)(?:/|$)").find(
            runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        )?.groupValues?.get(1)

    /** The BDSMx page is drawn by scripts, its tags are in the public JSON of the video */
    private suspend fun bdsmxInfo(document: Document): ShortsInfo? {
        val originHost = host(document.baseUri())
        if (originHost !in setOf("bdsmx.tube", "bdsmx-porn.com")) return null
        val origin = "https://" + originHost
        val id = bdsmxId(document.baseUri()) ?: return null
        val number = id.toLongOrNull() ?: return null
        val bucket = com.cloudextensions.russian.KvsUrls.videoBucket(number)
        val raw = try {
            kotlinx.coroutines.withTimeoutOrNull(3500L) {
                app.get(origin + "/api/json/video/86400/" + bucket + "/" + id + ".json", headers = headers, referer = document.baseUri()).text
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        return runCatching {
            val video = org.json.JSONObject(raw).optJSONObject("video") ?: return@runCatching null
            if (video.optString("is_private") == "1" ||
                video.optString("status_id").let { it.isNotBlank() && it != "1" }
            ) return@runCatching null
            ShortsInfo(
                cleanShortsTags(
                    jsonNames(video.opt("categories")) + jsonNames(video.opt("tags")) +
                        shortsJsonTags(video) + jsonNames(video.opt("models"))
                ).filterNot { it.equals("Uncategorized", true) },
                jsonText(video, "description"),
                jsonText(video.optJSONObject("channel"), "title")
                    ?: jsonText(video.optJSONObject("user"), "username"),
            )
        }.getOrNull()
    }

    override suspend fun load(url: String): LoadResponse? = kotlinx.coroutines.coroutineScope {
        val target = destination(url) ?: url
        if (isUnsafe(target)) return@coroutineScope null
        // The address already names the BDSMx video, so its metadata can be asked for at the same time
        val earlyId = if (host(target) in setOf("vid-bx.com", "bdsmx.tube", "bdsmx-porn.com")
        ) Regex("^/videos?/([0-9]+)(?:/|$)").find(
            runCatching { URI(target).path.orEmpty() }.getOrDefault("")
        )?.groupValues?.get(1) else null
        val early = earlyId?.let {
            val origin = if (host(target) == "bdsmx-porn.com") "https://bdsmx-porn.com" else "https://bdsmx.tube"
            async {
                bdsmxInfo(org.jsoup.nodes.Document(origin + "/video/" + it + "/"))
            }
        }
        val document = try {
            app.get(target, headers = headers).document
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val info = document?.let { htmlShortsInfo(it) }
        val canonical = document?.selectFirst("link[rel=canonical]")?.attr("href").orEmpty()
        val located = document?.location()?.ifBlank { target } ?: target
        val page = if (host(located) == "vid-bx.com" &&
            host(canonical) in setOf("bdsmx.tube", "bdsmx-porn.com")
        ) canonical else located
        val partner = if (document != null && host(page) in setOf("bdsmx.tube", "bdsmx-porn.com")
        ) {
            val prefetched = early?.await()
            prefetched ?: run {
                val metadataPage = if (document.baseUri() == page) document
                    else org.jsoup.nodes.Document(page)
                bdsmxInfo(metadataPage)
            }
        } else null
        early?.cancel()
        val title = document?.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.ifEmpty { null } ?: document?.title()?.substringBefore(" - ")?.trim()?.ifEmpty { null }
            ?: "TubeBDSM"
        if (isUnsafe(title)) return@coroutineScope null
        val poster = document?.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.startsWith("http") }
        val eporner = host(page) == "eporner.com"
        val pageTags = if (eporner && document != null)
            document.select(".video-info-tags li[class*=vit-category] a, .video-info-tags li[class*=vit-tag] a, .video-info-tags li[class*=vit-pornstar] a")
                .map { it.text().trim() }.filter { it.isNotEmpty() && !it.equals("Uncategorized", true) }
        else emptyList()
        val author = if (eporner) document?.selectFirst(".video-info-tags .vit-uploader a")?.text() else null
        val response = withShortsInfo(
            newMovieLoadResponse(title, url, TvType.NSFW, target) { posterUrl = poster },
            url,
            partner?.tags.orEmpty() + pageTags + info?.tags.orEmpty(),
            partner?.description ?: info?.description,
            partner?.author ?: author ?: info?.author,
        ) ?: return@coroutineScope null
        response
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
        // app.get leaves the document without its address, and the players read the host and the
        // video id from it; response.url is the address after redirects (vid-bx.com -> bdsmx-porn.com)
        val page = response.url.ifBlank { document.location().ifBlank { target } }
        if (document.baseUri().isBlank()) document.setBaseUri(page)
        val sources: List<Playback.Source> = when (host(page)) {
            "eporner.com" -> EPornerPlayer.sources(document)
            "bdsmx.tube", "bdsmx-porn.com" -> EmbeddedPlayers.abSources(document)
            in STREAM_SITES -> listOfNotNull(
                STREAM_SRC.find(response.text)?.groupValues?.get(1)?.let { Playback.Source(it) }
            )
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
        /** Sites of one network whose page has the video as a plain mp4, many of them under 2 minutes */
        private val STREAM_SITES = setOf(
            "xplicitbabes.com", "perkybabes.com", "babestare.com", "danude.com", "cremz.com",
        )
        private val STREAM_SRC = Regex("""src="(https://[^"]+/stream/[^"]+(?<!_preview)[.]mp4)"""")


        private val GENRES = arrayOf(
            "bdsm|BDSM",
            "bondage|Bondage",
            "femdom|Femdom",
            "domination|Domination",
            "spanking|Spanking",
            "humiliation|Humiliation",
            "slave|Slave",
            "tied-up|Tied Up",
            "lesbian-bdsm|Lesbian BDSM",
            "latex|Latex",
            "leather|Leather",
            "fetish|Fetish",
            "mistress|Mistress",
            "submissive|Submissive",
            "whipping|Whipping",
            "gagged|Gagged",
            "choking|Choking",
            "rough|Rough",
            "anal|Anal",
            "public|Public",
            "amateur|Amateur",
            "feet|Feet",
            "cbt|CBT",
            "punishment|Punishment",
        )
    }
}
