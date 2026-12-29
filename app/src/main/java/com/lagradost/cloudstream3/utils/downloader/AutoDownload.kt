package com.lagradost.cloudstream3.utils.downloader

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.clips.PageLinks
import com.lagradost.cloudstream3.ui.result.buildResultEpisode
import com.lagradost.cloudstream3.ui.result.getId
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.M3u8Helper2
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.QualityLimit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections

/** Small videos that are put in a list are also downloaded, nobody is told about it */
object AutoDownload {
    private const val MB = 1024L * 1024L
    private const val SIZE_TIMEOUT_MS = 20_000L

    /** Nothing worse than this only to be small enough, unless the site has nothing better */
    private const val GOOD_QUALITY = 480

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(2)
    private val running = Collections.synchronizedSet(HashSet<String>())

    fun start(apiName: String, url: String) {
        if (!PlusSettings.autoDownload) return
        val api = getApiFromNameNull(apiName) ?: return
        val key = "$apiName|$url"
        if (!running.add(key)) return
        scope.launch {
            try {
                slots.withPermit { download(api, url) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logError(t)
            } finally {
                running.remove(key)
            }
        }
    }

    private suspend fun download(api: MainAPI, url: String) {
        val context = context ?: return
        val page = (APIRepository(api).load(url) as? Resource.Success)?.value
                as? MovieLoadResponse ?: return
        val id = page.getId()
        if (VideoDownloadManager.isKnown(context, id)) return
        val links = fitting(PageLinks.of(api, page.dataUrl), PlusSettings.autoDownloadMb * MB)
        if (links.isEmpty()) return
        val item = DownloadObjects.DownloadQueueItem(
            buildResultEpisode(
                headerName = page.name, name = page.name, episode = 0, data = page.dataUrl,
                apiName = page.apiName, id = id, index = 0, tvType = page.type, parentId = id
            ),
            true, page.name, page.type, page.posterUrl, page.apiName, id, page.url
        )
        for (link in links) if (VideoDownloadManager.downloadQuietly(context, item, link)) return
    }

    /** Those that are small enough, the best one first */
    private suspend fun fitting(all: List<ExtractorLink>, limit: Long): List<ExtractorLink> {
        val links = QualityLimit.apply(all.filter {
            it.type == ExtractorLinkType.VIDEO || it.type == ExtractorLinkType.M3U8
        }) { it.quality }.distinctBy { it.url }.sortedByDescending { it.quality }
        val good = minOf(links.maxOfOrNull { it.quality } ?: return emptyList(), GOOD_QUALITY)
        return coroutineScope {
            links.filter { it.quality >= good }
                .map { link -> async { link to sizeOf(link) } }.awaitAll()
        }.filter { (_, size) -> size != null && size in 1..limit }.map { it.first }
    }

    private suspend fun sizeOf(link: ExtractorLink): Long? = withTimeoutOrNull(SIZE_TIMEOUT_MS) {
        try {
            val headers = mapOf("user-agent" to USER_AGENT) +
                    (if (link.referer.isBlank()) emptyMap() else mapOf("referer" to link.referer)) +
                    link.headers
            if (link.type == ExtractorLinkType.M3U8) sizeOfParts(link, headers)
            else {
                val response = app.get(
                    link.url.replace(" ", "%20"), headers = headers + ("Range" to "bytes=0-0")
                ).okhttpResponse
                response.use {
                    when {
                        !it.isSuccessful -> null
                        it.code == 206 ->
                            it.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()

                        else -> it.header("Content-Length")?.toLongOrNull()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    /** Nothing says how big all parts are together, so one from the middle stands for all */
    private suspend fun sizeOfParts(link: ExtractorLink, headers: Map<String, String>): Long? {
        val parts = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream(link.url, link.quality, headers),
            selectBest = true, requireAudio = true
        )
        if (parts.size == 0) return null
        return parts.resolveLinkSafe(parts.size / 2)?.let { it.size.toLong() * parts.size }
    }
}
