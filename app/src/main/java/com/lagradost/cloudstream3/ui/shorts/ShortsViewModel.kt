package com.lagradost.cloudstream3.ui.shorts

import android.content.Context
import androidx.annotation.OptIn
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.inspector.MetadataRetriever
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.search.SearchFilterEngine
import com.lagradost.cloudstream3.ui.search.SearchMeta
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A video that is ready to be played */
class ShortVideo(
    val card: SearchResponse,
    val api: MainAPI,
    val link: ExtractorLink,
    val isVertical: Boolean,
)

@OptIn(UnstableApi::class)
class ShortsViewModel : ViewModel() {
    companion object {
        /** Used without a query. Almost every site has something for these words. */
        private val DEFAULT_QUERIES = listOf("tiktok", "vertical", "shorts", "reels")
        private const val PAGES = 15
        private const val SITES_AT_ONCE = 5
        private const val CHECKS_AT_ONCE = 3

        /** Links do not work forever, so do not find too many */
        private const val AHEAD = 6
        private const val MAX_FAILURES = 5
        private const val CHECK_TIMEOUT_MS = 40_000L
        private const val SEARCH_TIMEOUT_MS = 20_000L

        fun sourceOf(api: MainAPI, link: ExtractorLink): MediaSource.Factory {
            val interceptor = api.getVideoInterceptor(link)
            val client = if (interceptor == null) app.baseClient
            else app.baseClient.newBuilder().addInterceptor(interceptor).build()
            val agent = link.headers.entries
                .find { it.key.equals("User-Agent", ignoreCase = true) }?.value ?: USER_AGENT
            return DefaultMediaSourceFactory(
                OkHttpDataSource.Factory(client).setUserAgent(agent)
                    .setDefaultRequestProperties(link.getAllHeaders())
            )
        }

        fun mediaOf(link: ExtractorLink): MediaItem = MediaItem.Builder().setUri(link.url)
            .setMimeType(
                when (link.type) {
                    ExtractorLinkType.M3U8 -> MimeTypes.APPLICATION_M3U8
                    ExtractorLinkType.DASH -> MimeTypes.APPLICATION_MPD
                    else -> null
                }
            ).build()
    }

    class Status(val checked: Int, val isDone: Boolean)

    private val _items = MutableLiveData<List<ShortVideo>>(emptyList())
    val items: LiveData<List<ShortVideo>> get() = _items

    private val _status = MutableLiveData(Status(0, false))
    val status: LiveData<Status> get() = _status

    /** What is on screen right now */
    @Volatile
    var position = 0

    /** Nothing is loaded while the tab is not open */
    @Volatile
    var isOpen = false

    private var job: Job? = null

    fun startIfNeeded() {
        if (job == null) restart()
    }

    fun restart() {
        job?.cancel()
        position = 0
        _items.value = emptyList()
        _status.value = Status(0, false)
        job = viewModelScope.launch(Dispatchers.IO) {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    private suspend fun run() = coroutineScope {
        val found = Collections.synchronizedList(ArrayList<ShortVideo>())
        val checked = AtomicInteger(0)
        val failures = ConcurrentHashMap<String, Int>()
        val candidates = Channel<Pair<APIRepository, SearchResponse>>(10)

        val search = launch {
            try {
                findCandidates(candidates)
            } finally {
                candidates.close()
            }
        }
        val checks = List(CHECKS_AT_ONCE) {
            launch {
                for ((repo, card) in candidates) {
                    while (!isOpen || found.size - position > AHEAD) delay(300)
                    if ((failures[repo.name] ?: 0) >= MAX_FAILURES) continue
                    var isBroken = true
                    val video = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
                        check(repo, card) { isBroken = false }
                    }
                    currentCoroutineContext().ensureActive()
                    if (isBroken) failures.merge(repo.name, 1) { old, one -> old + one }
                    else failures.remove(repo.name)
                    if (video != null) {
                        found += video
                        _items.postValue(synchronized(found) { found.toList() })
                    }
                    _status.postValue(Status(checked.incrementAndGet(), false))
                }
            }
        }
        search.join()
        checks.forEach { it.join() }
        _status.postValue(Status(checked.get(), true))
    }

    private suspend fun findSites(): List<APIRepository> {
        // Plugins are loaded one by one after the start
        repeat(30) {
            val all = context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false).orEmpty()
            val selected = PlusSettings.shortsSites.toSet()
            val sites = all.filter { it.name in selected }.ifEmpty { all }
            if (sites.isNotEmpty()) return sites.distinctBy { it.name }.map { APIRepository(it) }
            delay(1000)
        }
        return emptyList()
    }

    private suspend fun findCandidates(out: SendChannel<Pair<APIRepository, SearchResponse>>) {
        val sites = findSites().shuffled()
        val queries = PlusSettings.shortsQuery.trim().ifBlank { null }?.let { listOf(it) }
            ?: DEFAULT_QUERIES.shuffled()
        val minutes = PlusSettings.shortsMinutes
        val seen = HashSet<String>()
        /** Site and query that have no more pages */
        val finished = Collections.synchronizedSet(HashSet<Pair<String, String>>())

        for (page in 1..PAGES) for (query in queries) for (group in sites.chunked(SITES_AT_ONCE)) {
            while (!isOpen) delay(300)
            val lists = group.filter { it.name to query !in finished }.amap { repo ->
                val result = withTimeoutOrNull(SEARCH_TIMEOUT_MS) { repo.search(query, page) }
                currentCoroutineContext().ensureActive()
                val list = (result as? Resource.Success)?.value
                if (list?.hasNext != true) finished += repo.name to query
                repo to list?.items.orEmpty()
            }
            val repos = lists.associate { (repo, _) -> repo.name to repo }
            // Not one site after the other
            for (card in SearchFilterEngine.interleave(lists.map { it.second })) {
                val repo = repos[card.apiName] ?: continue
                if (card.type == TvType.Live || card.type == TvType.Torrent || !seen.add(card.url)) continue
                val meta = SearchMetaStore[card]
                if (!ShortsFilter.mayFit(meta?.durationSeconds, meta?.exact == true, minutes)) continue
                out.send(repo to card)
            }
        }
    }

    private fun dataOf(page: LoadResponse): String? = when (page) {
        is MovieLoadResponse -> page.dataUrl
        is TvSeriesLoadResponse -> page.episodes.firstOrNull()?.data
        is AnimeLoadResponse -> page.episodes.values.firstOrNull { it.isNotEmpty() }?.first()?.data
        else -> null
    }

    /** @param onAnswer The site works, even if the video is not what we look for */
    private suspend fun check(
        repo: APIRepository, card: SearchResponse, onAnswer: () -> Unit
    ): ShortVideo? {
        val minutes = PlusSettings.shortsMinutes
        val page = (repo.load(card.url) as? Resource.Success)?.value ?: return null
        val length = page.duration?.takeIf { it > 0 }?.times(60)
        if (!ShortsFilter.mayFit(length, false, minutes)) {
            onAnswer()
            return null
        }
        val links = Collections.synchronizedList(ArrayList<ExtractorLink>())
        repo.loadLinks(dataOf(page) ?: return null, false, {}) { links += it }

        val sorted = ShortsFilter.sortLinks(synchronized(links) { links.toList() })
            .filter { it !is DrmExtractorLink }
        for (link in sorted.take(2)) {
            val info = probe(context ?: return null, repo.api, link) ?: continue
            onAnswer()
            if (info.seconds != null) {
                SearchMetaStore.put(card, SearchMeta(durationSeconds = info.seconds, exact = true))
            }
            if (!ShortsFilter.mayFit(info.seconds, true, minutes)) return null
            if (PlusSettings.shortsVertical && !info.isVertical) return null
            return ShortVideo(card, repo.api, link, info.isVertical)
        }
        return null
    }

    private class Info(val seconds: Int?, val isVertical: Boolean)

    /** Only reads the beginning of the video, no site tells if it is vertical */
    private suspend fun probe(context: Context, api: MainAPI, link: ExtractorLink): Info? = try {
        MetadataRetriever.Builder(context, mediaOf(link))
            .setMediaSourceFactory(sourceOf(api, link)).build().use { retriever ->
                val (groups, duration) = runInterruptible {
                    retriever.retrieveTrackGroups().get(15, TimeUnit.SECONDS) to
                            retriever.retrieveDurationUs().get(15, TimeUnit.SECONDS)
                }
                val format = (0 until groups.length).asSequence().map { groups.get(it) }
                    .flatMap { group -> (0 until group.length).asSequence().map { group.getFormat(it) } }
                    .firstOrNull { it.width > 0 && it.height > 0 }
                Info(
                    duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { (it / 1_000_000).toInt() },
                    format != null &&
                            ShortsFilter.isVertical(format.width, format.height, format.rotationDegrees)
                )
            }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        logError(t)
        null
    }
}
