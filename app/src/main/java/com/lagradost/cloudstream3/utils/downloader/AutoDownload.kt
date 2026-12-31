package com.lagradost.cloudstream3.utils.downloader

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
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
import com.lagradost.cloudstream3.utils.txt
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
import java.util.concurrent.atomic.AtomicInteger

/** Small videos that are put in a list are also downloaded, nobody is told about it */
object AutoDownload {
    private const val MB = 1024L * 1024L
    private const val SIZE_TIMEOUT_MS = 20_000L
    private const val PAGES_AT_ONCE = 3

    /** Nothing worse than this only to be small enough, unless the site has nothing better */
    private const val GOOD_QUALITY = 480
    private const val MAX_AUTO_DOWNLOADS = 100
    private const val MIN_DURATION_SECONDS = 60

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(2)
    private val running = Collections.synchronizedSet(HashSet<String>())

    private fun isOnWifi(ctx: android.content.Context): Boolean {
        val cm = ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun start(apiName: String, url: String) {
        if (!PlusSettings.autoDownload) return
        if (PlusSettings.autoDownloadWifiOnly && context?.let { !isOnWifi(it) } == true) return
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

    /** The same as the button for downloads on every one of them, so of any size and with the
     * queue. Only the pages have to be loaded before that. */
    fun startAll(cards: List<SearchResponse>) {
        val context = context ?: return
        if (cards.isEmpty()) return
        showToast(R.string.download_started)
        scope.launch {
            val failed = AtomicInteger()
            // One slow site does not stop the others
            val pages = Semaphore(PAGES_AT_ONCE)
            coroutineScope {
                for (card in cards) launch {
                    pages.withPermit {
                        val page = getApiFromNameNull(card.apiName)?.let { pageOf(it, card.url) }
                        if (page == null) failed.incrementAndGet()
                        else if (!VideoDownloadManager.isKnown(context, page.getId()))
                            DownloadQueueManager.addToQueue(itemOf(page).toWrapper())
                    }
                }
            }
            if (failed.get() > 0)
                showToast(txt(R.string.library_download_failed, failed.get(), cards.size))
        }
    }

    private suspend fun pageOf(api: MainAPI, url: String) =
        (APIRepository(api).load(url) as? Resource.Success)?.value as? MovieLoadResponse

    private fun itemOf(page: MovieLoadResponse): DownloadObjects.DownloadQueueItem {
        val id = page.getId()
        return DownloadObjects.DownloadQueueItem(
            buildResultEpisode(
                headerName = page.name, name = page.name, episode = 0, data = page.dataUrl,
                apiName = page.apiName, id = id, index = 0, tvType = page.type, parentId = id
            ),
            true, page.name, page.type, page.posterUrl, page.apiName, id, page.url
        )
    }

    private suspend fun download(api: MainAPI, url: String) {
        val context = context ?: return
        // Only auto-download videos longer than 1 minute (never Shorts/TikToks)
        if (com.lagradost.cloudstream3.plugins.PluginExtras.isShortsSource(api)) return
        val page = pageOf(api, url) ?: return
        val knownSec = com.lagradost.cloudstream3.ui.search.LengthStore[url]?.seconds
            ?: com.lagradost.cloudstream3.ui.search.LengthStore[page.url]?.seconds
        val durationSec = knownSec ?: page.duration?.let { it * 60 }
        if (durationSec == null || durationSec <= MIN_DURATION_SECONDS) return
        val id = page.getId()
        if (VideoDownloadManager.isKnown(context, id)) return
        val links = fitting(PageLinks.of(api, page.dataUrl), PlusSettings.autoDownloadMb * MB)
        if (links.isEmpty()) return

        // Prune stale IDs and FIFO-rotate oldest auto-downloaded items if at cap (strictly never touching manual downloads)
        val log = PlusSettings.autoDownloadedLog
        val stale = log.keys.filter { !VideoDownloadManager.isKnown(context, it) }
        if (stale.isNotEmpty()) {
            stale.forEach { log.remove(it) }
            PlusSettings.autoDownloadedLog = log
        }
        if (log.size >= MAX_AUTO_DOWNLOADS) {
            val toEvict = log.entries.sortedBy { it.value }
                .take(log.size - MAX_AUTO_DOWNLOADS + 1)
                .map { it.key }
                .toSet()
            if (toEvict.isNotEmpty()) {
                VideoDownloadManager.deleteFilesAndUpdateSettings(context, toEvict, scope) { deleted ->
                    PlusSettings.removeAutoDownloadIds(deleted)
                }
                PlusSettings.removeAutoDownloadIds(toEvict)
            }
        }

        val item = itemOf(page)
        for (link in links) {
            if (VideoDownloadManager.downloadQuietly(context, item, link)) {
                PlusSettings.recordAutoDownload(id)
                return
            }
        }
    }

    /** Deletes ONLY auto-downloaded videos tracked in PlusSettings, strictly leaving manual downloads untouched */
    fun clearAllAutoDownloads(
        context: android.content.Context,
        callerScope: CoroutineScope,
        onComplete: (Int) -> Unit = {}
    ) {
        val activeIds = PlusSettings.autoDownloadedLog.keys
            .filter { VideoDownloadManager.isKnown(context, it) }
            .toSet()
        if (activeIds.isEmpty()) {
            PlusSettings.autoDownloadedLog = LinkedHashMap()
            onComplete(0)
            return
        }
        VideoDownloadManager.deleteFilesAndUpdateSettings(context, activeIds, callerScope) { deleted ->
            PlusSettings.removeAutoDownloadIds(deleted)
            onComplete(deleted.size)
        }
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
