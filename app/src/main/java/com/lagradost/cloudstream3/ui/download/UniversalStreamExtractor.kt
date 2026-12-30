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
import org.jsoup.Jsoup
import java.net.URI

/** Universal URL -> video stream resolver for Network Stream.
 *  Tries: (1) direct stream URL, (2) installed CloudStream providers,
 *  (3) all built-in CloudStream extractors, (4) generic HTML/JSON-LD/OG/video/iframe/m3u8/mp4 scan. */
object UniversalStreamExtractor {
    data class ResolvedStream(
        val title: String,
        val pageUrl: String,
        val posterUrl: String?,
        val links: List<ExtractorLink>,
    )

    private val DIRECT_EXT = setOf("m3u8", "m3u", "mpd", "mp4", "mkv", "webm", "mov", "ts")
    private val MEDIA_REGEX = Regex(
        """https?:\/\/[^"'\s<>\\]+?\.(?:m3u8|mp4|mpd|webm)(?:\?[^"'\s<>\\]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val ESCAPED_MEDIA_REGEX = Regex(
        """https?:\\/\\/[^"'\s<>]+?\.(?:m3u8|mp4|mpd|webm)(?:\?[^"'\s<>]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val SKIP_HINT = Regex(
        """(?:preview|thumb|sprite|poster|trailer|banner|promo|ad[_-]|doubleclick|googlesyndication)""",
        RegexOption.IGNORE_CASE
    )

    fun isDirectStream(url: String, forceHls: Boolean = false): Boolean {
        if (forceHls) return true
        val path = runCatching { URI(url).path }.getOrNull().orEmpty().lowercase()
        val ext = path.substringAfterLast('.', "")
        return ext in DIRECT_EXT
    }

    private fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull()

    private fun guessTitle(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull()
        val last = uri?.path?.trimEnd('/')?.substringAfterLast('/')?.substringBeforeLast('.')
            ?.replace('-', ' ')?.replace('_', ' ')?.trim()
        return if (!last.isNullOrBlank() && last.length >= 3) last
        else uri?.host?.removePrefix("www.") ?: "Video"
    }

    suspend fun resolve(
        rawUrl: String,
        referer: String? = null,
        forceHls: Boolean = false,
    ): ResolvedStream? = withTimeoutOrNull(35_000L) {
        val url = rawUrl.trim()
        val ref = referer?.trim()?.ifBlank { null } ?: url
        val foundLinks = ArrayList<ExtractorLink>()
        var title: String? = null
        var poster: String? = null

        // 1. Direct media URL
        if (isDirectStream(url, forceHls)) {
            val type = when {
                forceHls || url.contains(".m3u8", ignoreCase = true) -> ExtractorLinkType.M3U8
                url.contains(".mpd", ignoreCase = true) -> ExtractorLinkType.DASH
                else -> ExtractorLinkType.VIDEO
            }
            foundLinks += newExtractorLink("Transfer", "Direct", url, type) {
                this.referer = ref
                this.quality = Qualities.Unknown.value
            }
            return@withTimeoutOrNull ResolvedStream(guessTitle(url), url, null, foundLinks)
        }

        // 2. Installed CloudStream providers matching the host
        val targetHost = hostOf(url)
        if (targetHost != null) {
            val matchingApis = apis.withLock { apis.toList() }.filter { api ->
                val apiHost = hostOf(api.mainUrl) ?: return@filter false
                targetHost == apiHost || targetHost.endsWith(".$apiHost") || apiHost.endsWith(".$targetHost")
            }
            for (api in matchingApis) {
                try {
                    val repo = APIRepository(api)
                    val loaded = (repo.load(url) as? Resource.Success)?.value
                    if (loaded != null) {
                        title = loaded.name.ifBlank { title }
                        poster = loaded.posterUrl ?: poster
                        val dataUrl = when (loaded) {
                            is MovieLoadResponse -> loaded.dataUrl
                            is TvSeriesLoadResponse -> loaded.episodes.firstOrNull()?.data
                            else -> null
                        }
                        if (!dataUrl.isNullOrBlank()) {
                            repo.loadLinks(dataUrl, false, {}, { foundLinks += it })
                        }
                        if (foundLinks.isNotEmpty()) {
                            return@withTimeoutOrNull ResolvedStream(
                                title ?: guessTitle(url), url, poster, dedupe(foundLinks)
                            )
                        }
                    }
                } catch (t: Throwable) {
                    logError(t)
                }
            }
        }

        // 3. Built-in CloudStream extractors (150+ hosts)
        try {
            loadExtractor(url, ref, { _: SubtitleFile -> }) { foundLinks += it }
        } catch (t: Throwable) {
            logError(t)
        }
        if (foundLinks.isNotEmpty()) {
            return@withTimeoutOrNull ResolvedStream(
                title ?: guessTitle(url), url, poster, dedupe(foundLinks)
            )
        }

        // 4. Generic universal HTML / JSON-LD / OpenGraph / <video> / <source> / regex / <iframe> extractor
        try {
            val headers = mapOf("User-Agent" to USER_AGENT, "Referer" to ref)
            val html = app.get(url, headers = headers).text
            val doc = Jsoup.parse(html, url)
            title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.ifBlank { null }
                ?: doc.title().ifBlank { null }
            poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
                ?: doc.selectFirst("video[poster]")?.absUrl("poster")?.ifBlank { null }

            extractFromHtml(html, doc, url, foundLinks)

            // 1-level iframe fallback
            if (foundLinks.isEmpty()) {
                val iframes = doc.select("iframe[src]").mapNotNull {
                    it.absUrl("src").takeIf { s -> s.startsWith("http") }
                }.distinct().take(4)
                for (iframeUrl in iframes) {
                    runCatching {
                        loadExtractor(iframeUrl, url, { _: SubtitleFile -> }) { foundLinks += it }
                    }
                    if (foundLinks.isNotEmpty()) break
                    runCatching {
                        val subHtml = app.get(iframeUrl, headers = mapOf("User-Agent" to USER_AGENT, "Referer" to url)).text
                        val subDoc = Jsoup.parse(subHtml, iframeUrl)
                        extractFromHtml(subHtml, subDoc, iframeUrl, foundLinks)
                    }
                    if (foundLinks.isNotEmpty()) break
                }
            }
        } catch (t: Throwable) {
            logError(t)
        }

        val finalLinks = dedupe(foundLinks)
        if (finalLinks.isEmpty()) null
        else ResolvedStream(title ?: guessTitle(url), url, poster, finalLinks)
    }

    private suspend fun extractFromHtml(
        html: String,
        doc: org.jsoup.nodes.Document,
        pageUrl: String,
        out: MutableList<ExtractorLink>
    ) {
        val candidates = LinkedHashSet<String>()

        // OpenGraph & Twitter video meta tags
        for (sel in listOf(
            "meta[property=og:video]",
            "meta[property=og:video:url]",
            "meta[property=og:video:secure_url]",
            "meta[name=twitter:player:stream]"
        )) {
            doc.select(sel).forEach { el ->
                val v = el.attr("content").trim()
                if (v.startsWith("http")) candidates += v
            }
        }

        // <video> and <source> tags
        doc.select("video[src], video source[src], source[src]").forEach { el ->
            val v = el.absUrl("src").trim()
            if (v.startsWith("http")) candidates += v
        }

        // JSON-LD VideoObject contentUrl
        doc.select("script[type=application/ld+json]").forEach { el ->
            val text = el.data()
            val m = Regex(""""contentUrl"\s*:\s*"(https?://[^"]+)"""").findAll(text)
            for (hit in m) candidates += hit.groupValues[1].replace("\\/", "/")
        }

        // Direct & escaped regex scan across HTML / inline scripts
        for (hit in MEDIA_REGEX.findAll(html)) {
            candidates += hit.value.replace("&amp;", "&")
        }
        for (hit in ESCAPED_MEDIA_REGEX.findAll(html)) {
            candidates += hit.value.replace("\\/", "/").replace("&amp;", "&")
        }

        val filtered = candidates.filterNot { SKIP_HINT.containsMatchIn(it) }
            .ifEmpty { candidates.toList() }

        for (mediaUrl in filtered.take(8)) {
            val type = when {
                mediaUrl.contains(".m3u8", ignoreCase = true) -> ExtractorLinkType.M3U8
                mediaUrl.contains(".mpd", ignoreCase = true) -> ExtractorLinkType.DASH
                mediaUrl.contains(".mp4", ignoreCase = true) ||
                    mediaUrl.contains(".webm", ignoreCase = true) -> ExtractorLinkType.VIDEO
                else -> INFER_TYPE
            }
            out += newExtractorLink("Transfer", "Transfer", mediaUrl, type) {
                this.referer = pageUrl
                this.quality = guessQuality(mediaUrl)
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

    /** Adds the resolved video into the "Transfer" / "Трансфер" section in Downloads and starts downloading it */
    fun enqueueToTransfer(context: Context, resolved: ResolvedStream) {
        val transferLabel = context.getString(R.string.network_stream_transfer)
        val best = resolved.links.firstOrNull() ?: return
        val id = ("transfer|" + resolved.pageUrl).hashCode()
        if (VideoDownloadManager.isKnown(context, id)) return
        val episode = buildResultEpisode(
            headerName = resolved.title,
            name = resolved.title,
            episode = 0,
            data = best.url,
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
        DownloadQueueManager.addToQueue(item.toWrapper())
    }
}
