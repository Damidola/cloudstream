package com.lagradost.cloudstream3.ui.download

import android.content.Context
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.result.buildResultEpisode
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.DownloadQueueManager
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import kotlin.concurrent.withLock

/**
 * Universal Network Stream resolver:
 * 1. Direct media URL (.m3u8, .mp4, .mpd, .webm, .mkv)
 * 2. Fuzzy-matched installed CloudStream provider (strips www./m./mobile./2-letter lang subdomains)
 * 3. Built-in CloudStream loadExtractor(...)
 * 4. Tube & JS-player HTML/script extractors:
 *    - XVideos / XNXX (html5player.setVideoHLS / setVideoUrlHigh / setVideoUrlLow)
 *    - KVS / kt_player (flashvars video_url / video_alt_url* + function/0/ license_code deobfuscation)
 *    - Pornhub / RedTube / YouPorn (mediaDefinitions JSON, quality_*)
 *    - xHamster (window.initials hls/mp4)
 *    - SpankBang (stream_data m3u8/1080p/720p/480p)
 *    - JWPlayer / Video.js / Plyr / JSON-LD / OpenGraph / <video> / <source> / <iframe>
 * 5. Headless WebViewResolver network-sniffing fallback (.m3u8/.mp4/.mpd/master.txt/get_file/)
 */
object UniversalStreamExtractor {
    data class ResolvedStream(
        val title: String,
        val pageUrl: String,
        val posterUrl: String?,
        val links: List<ExtractorLink>,
        val subtitles: List<SubtitleFile>
    )

    private val DIRECT_MEDIA = Regex(
        """\.(m3u8|mp4|mpd|webm|mkv|mov)(\?|#|$)""",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_MEDIA_URL = Regex(
        """https?://[^"'\\<>\s]+?\.(?:m3u8|mp4|mpd|webm)(?:\?[^"'\\<>\s]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val WEBVIEW_INTERCEPT = Regex(
        """(\.m3u8(\?|$)|\.mp4(\?|$)|\.mpd(\?|$)|master\.txt|get_file/)""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILER_URL_HINT = Regex(
        """(trailer|preview|teaser|sample|thumb|banner|intro|promo)""",
        RegexOption.IGNORE_CASE
    )
    private val ISO_DURATION_REGEX = Regex(
        """P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""",
        RegexOption.IGNORE_CASE
    )
    private val EMBED_URL_IN_TEXT = Regex(
        """https?://[^"'\s<>\\]+?(?:embedframe|embed|/e/|player|video_embed)[^"'\s<>\\]*""",
        RegexOption.IGNORE_CASE
    )

    internal fun parseIsoDurationSeconds(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val m = ISO_DURATION_REGEX.matchEntire(raw.trim()) ?: return null
        val days = m.groupValues[1].toIntOrNull() ?: 0
        val hours = m.groupValues[2].toIntOrNull() ?: 0
        val mins = m.groupValues[3].toIntOrNull() ?: 0
        val secs = m.groupValues[4].toIntOrNull() ?: 0
        val total = days * 86400 + hours * 3600 + mins * 60 + secs
        return total.takeIf { it > 0 }
    }

    internal fun isLikelyPreviewOrTrailer(url: String, durationSeconds: Int? = null): Boolean {
        if (durationSeconds != null && durationSeconds in 1..15) return true
        return TRAILER_URL_HINT.containsMatchIn(url)
    }

    /**
     * Universally ranks extracted streams for any website so HLS/DASH and full-length videos
     * always win over tiny preview/trailer clips (preferring larger Content-Length when MP4s compete).
     */
    internal fun rankCandidateLinks(
        links: List<ExtractorLink>,
        contentLengths: Map<String, Long> = emptyMap(),
    ): List<ExtractorLink> {
        if (links.size <= 1) return links
        return links.sortedWith(
            compareByDescending<ExtractorLink> { !isLikelyPreviewOrTrailer(it.url) }
                .thenByDescending { it.url.contains(".m3u8", true) || it.url.contains(".mpd", true) }
                .thenByDescending { contentLengths[it.url] ?: -1L }
                .thenByDescending { it.quality }
        )
    }

    internal fun extractEmbedUrlsFromHtml(doc: org.jsoup.nodes.Document): List<String> {
        val out = LinkedHashSet<String>()
        // 1. Schema.org <meta itemprop="embedUrl" content="...">
        for (meta in doc.select("meta[itemprop=embedUrl][content]")) {
            val u = meta.absUrl("content").ifBlank { meta.attr("content") }.trim()
            if (u.startsWith("http")) out.add(u)
        }
        // 2. Standard <iframe src> / <iframe data-src>
        for (iframe in doc.select("iframe")) {
            val src = iframe.absUrl("src").ifBlank { iframe.attr("src") }.trim()
            if (src.startsWith("http")) out.add(src)
            val dataSrc = iframe.absUrl("data-src").ifBlank { iframe.attr("data-src") }.trim()
            if (dataSrc.startsWith("http")) out.add(dataSrc)
            // 3. <iframe srcdoc="..."> (e.g. Clean Tube Player / WordPress video wrappers embedding xvideos/etc.)
            val srcdoc = iframe.attr("srcdoc")
            if (srcdoc.isNotBlank()) {
                val innerDoc = runCatching { Jsoup.parse(srcdoc) }.getOrNull()
                if (innerDoc != null) {
                    for (innerIframe in innerDoc.select("iframe[src], iframe[data-src]")) {
                        val u = innerIframe.attr("src").ifBlank { innerIframe.attr("data-src") }.trim()
                        if (u.startsWith("http")) out.add(u)
                    }
                }
                EMBED_URL_IN_TEXT.findAll(unescapeJs(srcdoc)).forEach { m ->
                    out.add(m.value)
                }
            }
        }
        // 4. JSON-LD embedUrl
        for (script in doc.select("script[type=application/ld+json]")) {
            val rawJson = unescapeJs(script.data())
            Regex(""""embedUrl"\s*:\s*"(https?://[^"]+)"""").findAll(rawJson).forEach { m ->
                out.add(m.groupValues[1])
            }
        }
        return out.toList()
    }

    private fun normalizeHost(url: String): String? {
        val raw = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return null
        val parts = raw.split('.').toMutableList()
        while (parts.size > 2 && (parts[0] == "www" || parts[0] == "m" || parts[0] == "mobile" || parts[0].length == 2)) {
            parts.removeAt(0)
        }
        return parts.joinToString(".")
    }

    private fun unescapeJs(s: String): String = s
        .replace("\\/", "/")
        .replace("\\u002F", "/")
        .replace("\\u002f", "/")
        .replace("\\u0026", "&")
        .replace("&amp;", "&")

    private fun defaultHeaders(referer: String): Map<String, String> = mapOf(
        "Referer" to referer,
        "User-Agent" to USER_AGENT
    )

    private suspend fun makeLink(
        source: String,
        name: String,
        url: String,
        referer: String,
        quality: Int = guessQuality(url),
        extraHeaders: Map<String, String> = emptyMap()
    ): ExtractorLink = newExtractorLink(
        source = source,
        name = name,
        url = url,
        type = if (url.contains(".m3u8", true)) ExtractorLinkType.M3U8
        else if (url.contains(".mpd", true)) ExtractorLinkType.DASH
        else INFER_TYPE
    ) {
        this.referer = referer
        this.quality = quality
        this.headers = defaultHeaders(referer) + extraHeaders
    }

    suspend fun resolve(rawUrl: String, referer: String? = null, isHls: Boolean = false): ResolvedStream? =
        resolve(rawUrl, referer)

    suspend fun resolve(rawUrl: String, referer: String? = null): ResolvedStream? {
        val url = rawUrl.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val ref = referer?.takeIf { it.isNotBlank() } ?: url

        // 1. Direct stream URL
        if (DIRECT_MEDIA.containsMatchIn(url)) {
            val title = runCatching {
                URI(url).path?.substringAfterLast('/')?.substringBeforeLast('.')
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull() ?: "Stream"
            val link = makeLink("Direct", "Direct", url, ref)
            return ResolvedStream(title, url, null, listOf(link), emptyList())
        }

        val collectedLinks = ArrayList<ExtractorLink>()
        val collectedSubs = ArrayList<SubtitleFile>()
        var title: String? = null
        var poster: String? = null

        // 2. Fuzzy-matched installed CloudStream provider
        val targetHost = normalizeHost(url)
        val matchedApi = if (targetHost != null) {
            apis.withLock { apis.toList() }.firstOrNull { api ->
                val apiHost = normalizeHost(api.mainUrl)
                apiHost != null && (apiHost == targetHost || targetHost.endsWith(".$apiHost") || apiHost.endsWith(".$targetHost"))
            }
        } else null

        if (matchedApi != null) {
            try {
                val repo = APIRepository(matchedApi)
                val loaded = withTimeoutOrNull(14_000L) { repo.load(url) }
                if (loaded is Resource.Success) {
                    val page: LoadResponse = loaded.value
                    title = page.name
                    poster = page.posterUrl
                    val dataUrl = when (page) {
                        is MovieLoadResponse -> page.dataUrl
                        is TvSeriesLoadResponse -> page.episodes.firstOrNull()?.data
                        else -> null
                    }
                    if (!dataUrl.isNullOrBlank()) {
                        withTimeoutOrNull(14_000L) {
                            matchedApi.loadLinks(
                                data = dataUrl,
                                isCasting = false,
                                subtitleCallback = { collectedSubs.add(it) },
                                callback = { collectedLinks.add(it) }
                            )
                        }
                    }
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }

        // 3. Built-in CloudStream extractors
        if (collectedLinks.isEmpty()) {
            try {
                withTimeoutOrNull(12_000L) {
                    loadExtractor(
                        url = url,
                        referer = ref,
                        subtitleCallback = { collectedSubs.add(it) },
                        callback = { collectedLinks.add(it) }
                    )
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }

        // 4. Tube-site & JS-player HTML/script extraction
        if (collectedLinks.isEmpty()) {
            try {
                val response = withTimeoutOrNull(14_000L) {
                    app.get(url, headers = mapOf("User-Agent" to USER_AGENT, "Referer" to ref))
                }
                val html = response?.text
                if (!html.isNullOrBlank()) {
                    val doc = Jsoup.parse(html, url)
                    if (title.isNullOrBlank()) {
                        title = doc.selectFirst("meta[property=og:title]")?.attr("content")
                            ?.takeIf { it.isNotBlank() }
                            ?: doc.title().takeIf { it.isNotBlank() }
                    }
                    if (poster.isNullOrBlank()) {
                        poster = doc.selectFirst("meta[property=og:image]")?.attr("abs:content")
                            ?.takeIf { it.isNotBlank() }
                            ?: doc.selectFirst("meta[name=twitter:image]")?.attr("abs:content")
                                ?.takeIf { it.isNotBlank() }
                            ?: doc.selectFirst("video[poster]")?.attr("abs:poster")
                                ?.takeIf { it.isNotBlank() }
                            ?: Regex(""""thumbnailUrl"\s*:\s*"(https?://[^"]+)"""").find(unescapeJs(html))
                                ?.groupValues?.getOrNull(1)
                    }

                    val unescaped = unescapeJs(html)

                    // 4a. XVideos / XNXX (html5player)
                    extractHtml5Player(unescaped, ref, collectedLinks)

                    // 4b. KVS / kt_player (flashvars + function/0/ license_code deobfuscation)
                    extractKvsPlayer(unescaped, ref, collectedLinks)

                    // 4c. Pornhub / RedTube / YouPorn (mediaDefinitions JSON)
                    extractMediaDefinitions(unescaped, ref, collectedLinks)

                    // 4d. xHamster (window.initials)
                    extractXHamster(unescaped, ref, collectedLinks)

                    // 4e. SpankBang (stream_data)
                    extractSpankBang(unescaped, ref, collectedLinks)

                    val fallbackTrailerLinks = ArrayList<ExtractorLink>()
                    val embedUrls = extractEmbedUrlsFromHtml(doc)

                    // 4f. JSON-LD contentUrl (deprioritize short <=15s trailers or when real embed iframes exist!)
                    for (script in doc.select("script[type=application/ld+json]")) {
                        val rawJson = unescapeJs(script.data())
                        val jsonLdDur = Regex(""""duration"\s*:\s*"([^"]+)"""").find(rawJson)
                            ?.groupValues?.getOrNull(1)?.let { parseIsoDurationSeconds(it) }
                        Regex(""""contentUrl"\s*:\s*"(https?://[^"]+)"""").findAll(rawJson).forEach { m ->
                            val candidate = m.groupValues[1]
                            if (DIRECT_MEDIA.containsMatchIn(candidate)) {
                                val link = makeLink("JSON-LD", "Direct", candidate, ref)
                                if (isLikelyPreviewOrTrailer(candidate, jsonLdDur) || embedUrls.isNotEmpty()) {
                                    fallbackTrailerLinks.add(link)
                                } else {
                                    collectedLinks.add(link)
                                }
                            }
                        }
                    }

                    // 4g. OpenGraph video meta tags & <video>/<source> tags
                    val ogVideo = doc.selectFirst("meta[property=og:video:secure_url], meta[property=og:video:url], meta[property=og:video]")
                        ?.attr("abs:content")?.takeIf { it.startsWith("http") }
                    if (ogVideo != null && DIRECT_MEDIA.containsMatchIn(ogVideo)) {
                        val link = makeLink("OpenGraph", "OG", ogVideo, ref)
                        if (isLikelyPreviewOrTrailer(ogVideo)) fallbackTrailerLinks.add(link)
                        else collectedLinks.add(link)
                    }
                    for (el in doc.select("video[src], video source[src]")) {
                        val src = el.absUrl("src").ifBlank { el.attr("src") }
                        if (src.startsWith("http")) {
                            val link = makeLink("HTML5", "Video", src, ref)
                            if (isLikelyPreviewOrTrailer(src)) fallbackTrailerLinks.add(link)
                            else collectedLinks.add(link)
                        }
                    }

                    // 4h. Embedded iframes / schema embedUrl / iframe srcdoc -> loadExtractor + HTML/JS extraction
                    if (collectedLinks.isEmpty() && embedUrls.isNotEmpty()) {
                        for (embedUrl in embedUrls.take(4)) {
                            withTimeoutOrNull(8_000L) {
                                loadExtractor(
                                    url = embedUrl,
                                    referer = url,
                                    subtitleCallback = { collectedSubs.add(it) },
                                    callback = { collectedLinks.add(it) }
                                )
                            }
                            if (collectedLinks.isEmpty()) {
                                val embedHtml = withTimeoutOrNull(8_000L) {
                                    runCatching {
                                        app.get(embedUrl, headers = mapOf("User-Agent" to USER_AGENT, "Referer" to url)).text
                                    }.getOrNull()
                                }
                                if (!embedHtml.isNullOrBlank()) {
                                    val unescEmbed = unescapeJs(embedHtml)
                                    extractHtml5Player(unescEmbed, embedUrl, collectedLinks)
                                    extractKvsPlayer(unescEmbed, embedUrl, collectedLinks)
                                    extractMediaDefinitions(unescEmbed, embedUrl, collectedLinks)
                                    extractXHamster(unescEmbed, embedUrl, collectedLinks)
                                    extractSpankBang(unescEmbed, embedUrl, collectedLinks)
                                    if (collectedLinks.isEmpty()) {
                                        Regex("""(?:file|src|video_url|videoUrl|hls|mp4)["']?\s*[:=]\s*["'](https?://[^"']+\.(?:m3u8|mp4|mpd)[^"']*)["']""", RegexOption.IGNORE_CASE)
                                            .findAll(unescEmbed).forEach { m ->
                                                val found = m.groupValues[1]
                                                if (!isLikelyPreviewOrTrailer(found)) {
                                                    collectedLinks.add(makeLink("Embed", "Stream", found, embedUrl))
                                                }
                                            }
                                    }
                                }
                            }
                            if (collectedLinks.isNotEmpty()) break
                        }
                    }

                    // 4i. JWPlayer / Video.js / Plyr / generic script media URLs
                    if (collectedLinks.isEmpty()) {
                        Regex("""(?:file|src|video_url|videoUrl|hls|mp4)["']?\s*[:=]\s*["'](https?://[^"']+\.(?:m3u8|mp4|mpd)[^"']*)["']""", RegexOption.IGNORE_CASE)
                            .findAll(unescaped).forEach { m ->
                                val found = m.groupValues[1]
                                val link = makeLink("Player", "Stream", found, ref)
                                if (isLikelyPreviewOrTrailer(found)) fallbackTrailerLinks.add(link)
                                else collectedLinks.add(link)
                            }
                    }
                    if (collectedLinks.isEmpty()) {
                        GENERIC_MEDIA_URL.findAll(unescaped).map { it.value }.distinct().take(8).forEach { found ->
                            val link = makeLink("Web", "Stream", found, ref)
                            if (isLikelyPreviewOrTrailer(found)) fallbackTrailerLinks.add(link)
                            else collectedLinks.add(link)
                        }
                    }

                    // Only fall back to trailer/preview links if no full video stream was found anywhere
                    if (collectedLinks.isEmpty() && fallbackTrailerLinks.isNotEmpty()) {
                        collectedLinks.addAll(fallbackTrailerLinks)
                    }
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }

        // 5. Headless WebViewResolver network-sniffing fallback
        if (collectedLinks.isEmpty()) {
            try {
                val resolver = WebViewResolver(
                    interceptUrl = WEBVIEW_INTERCEPT,
                    additionalUrls = listOf(WEBVIEW_INTERCEPT),
                    userAgent = USER_AGENT,
                    useOkhttp = false,
                    timeout = 14_000L
                )
                val (matchedReq, extraReqs) = withTimeoutOrNull(16_000L) {
                    resolver.resolveUsingWebView(url = url, referer = ref)
                } ?: (null to emptyList())

                val allReqs = (listOfNotNull(matchedReq) + extraReqs).distinctBy { it.url.toString() }
                for (req in allReqs) {
                    val reqUrl = req.url.toString()
                    if (reqUrl.contains("preview", true) || reqUrl.contains("thumb", true)) continue
                    val reqHeaders = HashMap<String, String>()
                    req.header("Referer")?.let { reqHeaders["Referer"] = it }
                    req.header("Cookie")?.let { reqHeaders["Cookie"] = it }
                    req.header("User-Agent")?.let { reqHeaders["User-Agent"] = it }
                    collectedLinks.add(
                        makeLink("WebView", "Sniffed", reqUrl, reqHeaders["Referer"] ?: ref, extraHeaders = reqHeaders)
                    )
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }

        // 6. Direct stream Content-Type probe fallback (for URLs without .mp4/.m3u8 extension)
        if (collectedLinks.isEmpty() && url.startsWith("http", ignoreCase = true)) {
            runCatching {
                val head = withTimeoutOrNull(6_000L) {
                    app.head(url, headers = defaultHeaders(ref))
                }
                val ct = head?.headers?.get("Content-Type")?.lowercase().orEmpty()
                if (ct.startsWith("video/") || ct.contains("mpegurl") || ct.contains("dash") || ct.contains("octet-stream")) {
                    val isM3u8 = ct.contains("mpegurl") || url.contains("m3u8", true)
                    collectedLinks.add(
                        newExtractorLink(
                            source = "Transfer",
                            name = if (isM3u8) "HLS" else "Video",
                            url = url,
                            type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                        ) {
                            this.referer = ref
                            this.headers = defaultHeaders(ref)
                        }
                    )
                }
            }
        }

        val uniqueLinks = dedupe(collectedLinks)
        val hasHls = uniqueLinks.any { it.url.contains(".m3u8", true) || it.url.contains(".mpd", true) }
        val contentLengths = HashMap<String, Long>()
        if (!hasHls && uniqueLinks.size > 1) {
            for (cand in uniqueLinks.take(4)) {
                runCatching {
                    val head = withTimeoutOrNull(1_800L) {
                        app.head(cand.url, headers = cand.headers.ifEmpty { defaultHeaders(cand.referer.ifBlank { ref }) })
                    }
                    val len = head?.headers?.get("Content-Length")?.toLongOrNull()
                        ?: head?.headers?.get("content-length")?.toLongOrNull()
                    if (len != null && len > 0L) contentLengths[cand.url] = len
                }
            }
        }
        val finalLinks = rankCandidateLinks(uniqueLinks, contentLengths)
        if (finalLinks.isEmpty()) return null
        val safeTitle = title?.trim()?.takeIf { it.isNotBlank() }
            ?: runCatching { URI(url).host }.getOrNull()
            ?: "Stream"
        return ResolvedStream(safeTitle, url, poster, finalLinks, collectedSubs)
    }

    private val RE_HTML5_HLS = Regex("""setVideoHLS\s*\(\s*['"](https?://[^'"]+)['"]\s*\)""")
    private val RE_HTML5_HIGH = Regex("""setVideoUrlHigh\s*\(\s*['"](https?://[^'"]+)['"]\s*\)""")
    private val RE_HTML5_LOW = Regex("""setVideoUrlLow\s*\(\s*['"](https?://[^'"]+)['"]\s*\)""")
    private val RE_MEDIA_DEFS = Regex("""mediaDefinitions\s*[:=]\s*(\[.*?\])\s*[;,\n]""", RegexOption.DOT_MATCHES_ALL)
    private val RE_QUALITY_VAR = Regex("""quality_(\d{3,4})p\s*=\s*['"](https?://[^'"]+)['"]""")
    private val RE_XHAMSTER_INIT = Regex("""window\.initials\s*=\s*(\{.*?\});""", RegexOption.DOT_MATCHES_ALL)
    private val RE_SPANKBANG = Regex("""stream_data\s*=\s*(\{[^;]+\})""", RegexOption.DOT_MATCHES_ALL)

    private suspend fun extractHtml5Player(html: String, ref: String, out: MutableList<ExtractorLink>) {
        RE_HTML5_HLS.find(html)?.let {
            out.add(makeLink("HTML5Player", "HLS", it.groupValues[1], ref, Qualities.P1080.value))
        }
        RE_HTML5_HIGH.find(html)?.let {
            out.add(makeLink("HTML5Player", "High", it.groupValues[1], ref, Qualities.P720.value))
        }
        RE_HTML5_LOW.find(html)?.let {
            out.add(makeLink("HTML5Player", "Low", it.groupValues[1], ref, Qualities.P360.value))
        }
    }

    private suspend fun extractKvsPlayer(html: String, ref: String, out: MutableList<ExtractorLink>) {
        val licenseCode = Regex("""license_code\s*:\s*['"]([^'"]+)['"]""").find(html)?.groupValues?.get(1)
        val keys = listOf("video_alt_url3", "video_alt_url2", "video_alt_url", "video_url")
        for (key in keys) {
            val raw = Regex("""\b$key\s*:\s*['"]([^'"]+)['"]""").find(html)?.groupValues?.get(1) ?: continue
            val decoded = if (raw.startsWith("function/0/") && !licenseCode.isNullOrBlank()) {
                deobfuscateKvsUrl(raw, licenseCode)
            } else raw
            if (decoded.startsWith("http")) {
                out.add(makeLink("KVS", key, decoded, ref))
            }
        }
    }

    /** Standard KVS (Kernel Video Sharing) function/0/ URL deobfuscation using license_code */
    private fun deobfuscateKvsUrl(raw: String, licenseCode: String): String {
        val stripped = raw.removePrefix("function/0/")
        if (!stripped.startsWith("http")) return raw
        val parts = stripped.split("/").toMutableList()
        if (parts.size < 6) return stripped
        val hash = parts[5]
        if (hash.length < 32) return stripped

        val digits = licenseCode.filter { it.isDigit() }
        val mod = buildString {
            for (ch in digits) {
                val n = ch - '0'
                append(if (n == 0) 1 else n)
            }
        }
        if (mod.length < 16) return stripped
        val half = mod.length / 2
        val a = mod.substring(0, half).toLongOrNull() ?: return stripped
        val b = mod.substring(half).toLongOrNull() ?: return stripped
        val diff = kotlin.math.abs(a - b).toString()
        val keyStr = diff + diff
        val chars = hash.substring(0, 32).toCharArray()
        for (i in 31 downTo 0) {
            var sum = i
            for (j in i until keyStr.length) {
                sum += (keyStr[j] - '0')
            }
            val swap = sum % 32
            val tmp = chars[i]
            chars[i] = chars[swap]
            chars[swap] = tmp
        }
        parts[5] = String(chars) + hash.substring(32)
        return parts.joinToString("/")
    }

    private suspend fun extractMediaDefinitions(html: String, ref: String, out: MutableList<ExtractorLink>) {
        val m = RE_MEDIA_DEFS.find(html)
        if (m != null) {
            runCatching {
                val arr = JSONArray(m.groupValues[1])
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val vUrl = obj.optString("videoUrl").takeIf { it.startsWith("http") } ?: continue
                    val q = obj.optString("quality").toIntOrNull() ?: guessQuality(vUrl)
                    out.add(makeLink("MediaDef", "${q}p", vUrl, ref, q))
                }
            }
        }
        RE_QUALITY_VAR.findAll(html).forEach { match ->
            val q = match.groupValues[1].toIntOrNull() ?: Qualities.Unknown.value
            out.add(makeLink("QualityVar", "${q}p", match.groupValues[2], ref, q))
        }
    }

    private suspend fun extractXHamster(html: String, ref: String, out: MutableList<ExtractorLink>) {
        val m = RE_XHAMSTER_INIT.find(html) ?: return
        runCatching {
            val root = JSONObject(m.groupValues[1])
            val sources = root.optJSONObject("xplayerSettings")?.optJSONObject("sources") ?: return
            sources.optJSONObject("hls")?.let { hls ->
                val keys = hls.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val u = hls.optJSONObject(k)?.optString("url") ?: hls.optString(k)
                    if (u.startsWith("http")) out.add(makeLink("xHamster", "HLS $k", u, ref, Qualities.P1080.value))
                }
            }
            sources.optJSONObject("standard")?.optJSONArray("mp4")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = obj.optString("url").takeIf { it.startsWith("http") } ?: continue
                    val q = obj.optString("quality").filter { it.isDigit() }.toIntOrNull() ?: guessQuality(u)
                    out.add(makeLink("xHamster", "${q}p", u, ref, q))
                }
            }
        }
    }

    private suspend fun extractSpankBang(html: String, ref: String, out: MutableList<ExtractorLink>) {
        val m = RE_SPANKBANG.find(html) ?: return
        val block = m.groupValues[1].replace("'", "\"")
        for (key in listOf("m3u8", "4k", "1080p", "720p", "480p", "320p")) {
            Regex(""""$key"\s*:\s*\[\s*"(https?://[^"]+)"""").find(block)?.let { match ->
                val q = when (key) {
                    "4k" -> Qualities.P2160.value
                    "1080p" -> Qualities.P1080.value
                    "720p" -> Qualities.P720.value
                    "480p" -> Qualities.P480.value
                    "320p" -> Qualities.P360.value
                    else -> Qualities.P1080.value
                }
                out.add(makeLink("SpankBang", key, match.groupValues[1], ref, q))
            }
        }
    }

    private fun guessQuality(url: String): Int = when {
        url.contains("2160") || url.contains("4k", true) -> Qualities.P2160.value
        url.contains("1440") -> Qualities.P1440.value
        url.contains("1080") -> Qualities.P1080.value
        url.contains("720") -> Qualities.P720.value
        url.contains("480") -> Qualities.P480.value
        url.contains("360") -> Qualities.P360.value
        else -> Qualities.Unknown.value
    }

    private fun dedupe(links: List<ExtractorLink>): List<ExtractorLink> = links
        .filter { it.url.startsWith("http") }
        .distinctBy { it.url }
        .sortedWith(
            compareByDescending<ExtractorLink> { it.type == ExtractorLinkType.M3U8 || it.type == ExtractorLinkType.VIDEO }
                .thenByDescending { it.quality }
        )

    /** Downloads the resolved video directly into Downloads under "Transfer" / "Трансфер" and creates its card */
    suspend fun downloadToTransfer(context: Context, resolved: ResolvedStream): Boolean {
        val transferLabel = context.getString(R.string.network_stream_transfer)
        val candidates = resolved.links.take(3)
        if (candidates.isEmpty()) return false
        val id = ("transfer|" + resolved.pageUrl).hashCode()
        if (VideoDownloadManager.isKnown(context, id)) return true
        val episode = buildResultEpisode(
            headerName = resolved.title,
            name = resolved.title,
            episode = 0,
            data = candidates.first().url,
            apiName = transferLabel,
            id = id,
            index = 0,
            tvType = TvType.Movie,
            parentId = id
        )
        val item = DownloadObjects.DownloadQueueItem(
            episode = episode,
            isMovie = true,
            resultName = resolved.title,
            resultType = TvType.Movie,
            resultPoster = resolved.posterUrl,
            apiName = transferLabel,
            resultId = id,
            resultUrl = resolved.pageUrl
        )
        for (link in candidates) {
            val ok = runCatching {
                VideoDownloadManager.downloadQuietly(context, item, link)
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}
