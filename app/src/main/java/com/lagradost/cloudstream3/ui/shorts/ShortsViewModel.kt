package com.lagradost.cloudstream3.ui.shorts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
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
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.inspector.MetadataRetriever
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.home.CustomHome
import com.lagradost.cloudstream3.ui.home.CustomHomeRow
import com.lagradost.cloudstream3.ui.home.PageCounter
import com.lagradost.cloudstream3.ui.home.RandomPages
import com.lagradost.cloudstream3.ui.home.SiteCategories
import com.lagradost.cloudstream3.ui.search.SavedSearch
import com.lagradost.cloudstream3.ui.search.SearchFilterEngine
import com.lagradost.cloudstream3.ui.search.SearchMeta
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.ImageLoader.loadBitmap
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.utils.pluginDispatcher
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A video that is ready to be played */
class ShortVideo(
    val card: SearchResponse,
    val api: MainAPI,
    val link: ExtractorLink,
    val isVertical: Boolean,
    /** The same for the same video, null if it is too long for an ad */
    val print: String? = null,
    /** Other links of the same video, for when this one does not play */
    val others: List<ExtractorLink> = emptyList(),
    /** The logo of the site at the beginning, it is never shown */
    val introMs: Long = 0,
) {
    /** Where it was when the tab was left */
    var positionMs = 0L

    /** Known once it was played, so the line at the bottom is right at once */
    var durationMs = 0L

    /** What was on screen there, shown until it plays again */
    var frame: Bitmap? = null

    /** The same one for another place in the feed */
    fun copy() = ShortVideo(card, api, link, isVertical, print, others, introMs)
}

/** Shown until the first video is there, it looks the same
 * @param image What was on screen */
class ShortCover(
    val card: SearchResponse, val image: Bitmap?, val isVertical: Boolean,
    val positionMs: Long, val durationMs: Long,
)

@OptIn(UnstableApi::class)
class ShortsViewModel : ViewModel() {
    companion object {
        private const val MAX_WATCHED = 5000

        /** Plugins that know it leave out the related videos, see PlainPage there */
        private const val PLAIN_PAGE = "plain-page"
        private const val PAGE_TIMEOUT_MS = 15_000L

        /** A video has to be on screen this long to be a part of the history */
        private const val HISTORY_MS = 1_500L

        /** With less than this ahead all workers look for more, otherwise the phone would only be
         * busy with that */
        private const val HUNGRY = 14
        private const val CALM_WORKERS = 2

        /** Searches start on one of the first pages, sites are slower with later ones */
        private const val RANDOM_SEARCH_PAGES = 4
        private const val PAGES = 15
        private const val SITES_AT_ONCE = 5
        private const val CHECKS_AT_ONCE = 5
        private const val WORKERS = 7

        /** There always has to be a next video, no matter how fast somebody swipes. A link that does
         * not work any longer gets a new one, see [renew]. */
        private const val AHEAD = 30

        /** Found before the feed is opened */
        private const val PRELOADED = 6

        private const val PRELOAD_CHECKS = 40

        /** Without anything new for so long an older one comes again */
        private const val AGAIN_MS = 500L

        /** Of the last videos none comes again */
        private const val NOT_AGAIN = 5

        /** Kept together with the last one, so that the next start does not have to look for them */
        private const val SAVED_NEXT = 20
        private const val FRAME_FILE = "feed_frame.jpg"
        private const val LAST_TIMEOUT_MS = 45_000L
        private const val MAX_FAILURES = 5
        private const val CHECK_TIMEOUT_MS = 20_000L
        private const val SEARCH_TIMEOUT_MS = 10_000L

        /** So many videos of a site are looked at before it is the turn of another one */
        private const val TRIES = 5
        /** A word without any video counts like so many that did not fit */
        private const val EMPTY_WORD = 5

        /** So many pictures are looked at when the videos are counted */
        private const val MOST_SHAPES = 40
        private const val SHAPE_TIMEOUT_MS = 4_000L
        private const val COUNTED_AT_ONCE = 4
        private const val COUNT_TIMEOUT_MS = 60_000L

        /** After this time without a next video others may be shown, see [PlusSettings.shortsMixed] */
        private const val STRICT_MS = 5_000L
        private const val CATEGORY_TIMEOUT_MS = 30_000L
        private const val CATEGORY_PAGES = 50
        private const val RENEW_AGAIN_MS = 60_000L
        private const val ASK_AGAIN_MS = 60_000L

        /** Sites that begin every video with something else and do not say so */
        private val INTROS = mapOf("TubeSafari" to 5_000L)

        /** Categories start on one of the first pages */
        private val randomPages = RandomPages(20)

        /** What the links of the first video are loaded with */
        fun dataOf(page: LoadResponse): String? = when (page) {
            is MovieLoadResponse -> page.dataUrl
            is TvSeriesLoadResponse -> page.episodes.firstOrNull()?.data
            is AnimeLoadResponse ->
                page.episodes.values.firstOrNull { it.isNotEmpty() }?.first()?.data

            else -> null
        }

        fun sourceOf(api: MainAPI, link: ExtractorLink): MediaSource.Factory =
            DefaultMediaSourceFactory(
                ShortsCache.wrap(networkOf(api, link)), SeekPoints.extractors(link.url)
            )

        /** Asks the site itself */
        fun networkOf(api: MainAPI, link: ExtractorLink): DataSource.Factory {
            val interceptor = api.getVideoInterceptor(link)
            val client = if (interceptor == null) app.baseClient
            else app.baseClient.newBuilder().addInterceptor(interceptor).build()
            val agent = link.headers.entries
                .find { it.key.equals("User-Agent", ignoreCase = true) }?.value ?: USER_AGENT
            return OkHttpDataSource.Factory(client).setUserAgent(agent)
                .setDefaultRequestProperties(link.getAllHeaders())
        }

        /** @param startMs Everything before is cut off */
        fun mediaOf(link: ExtractorLink, startMs: Long = 0): MediaItem = MediaItem.Builder()
            .setUri(link.url)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).build()
            )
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

    private val _cover = MutableLiveData<ShortCover?>(null)
    val cover: LiveData<ShortCover?> get() = _cover

    private var savedCover: ShortCover? = null
    private var coverJob: Job? = null

    /** What the tab begins with is known, even if that is nothing */
    var isCoverRead = false
        private set

    /** Needs neither the plugins nor the internet, so the tab has it from the beginning */
    fun readCover() {
        if (coverJob != null || isStarted || playlist != null) return
        coverJob = viewModelScope.launch {
            savedCover = withContext(Dispatchers.IO) { safe { loadCover() } }
            _cover.value = savedCover
            isCoverRead = true
        }
    }

    private fun loadCover(): ShortCover? {
        val json = JSONObject(PlusSettings.shortsLast ?: return null).getJSONArray("videos")
            .optJSONObject(0) ?: return null
        val image = frameFile?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        return ShortCover(
            SavedSearch.cardOf(
                json.getString("site"), json.getString("name"), json.getString("url"),
                json.optString("poster").ifBlank { null }
            ), image, json.getBoolean("vertical"),
            json.optLong("time"), json.optLong("duration")
        )
    }

    /** What is on screen right now */
    @Volatile
    var position = 0

    /** Only a few videos are looked for while the tab is not open */
    @Volatile
    var isOpen = false
        set(value) {
            field = value
            if (!value) checksLeft.set(PRELOAD_CHECKS)
        }

    /** So that it does not search forever if nothing fits */
    private val checksLeft = AtomicInteger(PRELOAD_CHECKS)

    private fun isEnough(): Boolean {
        val ahead = found.size - position
        return if (isOpen) ahead > AHEAD else ahead > PRELOADED || checksLeft.get() <= 0
    }

    /** It was already playing before another tab, page or app was opened */
    var wasLeft = false

    /** It was playing when its page was opened, so it goes on after that */
    var goesOn = false

    /** The play button was touched */
    var isWanted = false
        private set

    /** Players of the videos, they stay for a while after leaving the tab */
    val players = ShortsPlayers().apply { onBroken = { renew(it) {} } }

    override fun onCleared() {
        players.release()
        super.onCleared()
    }

    private var job: Job? = null

    /** Links of everything that was watched, the last one is the newest */
    private val watched: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet(PlusSettings.shortsWatched))

    /** Those from before the feed was started, they come after everything new */
    @Volatile
    private var watchedBefore: Set<String> = emptySet()
    private val again: MutableList<Pair<APIRepository, SearchResponse>> =
        Collections.synchronizedList(ArrayList())

    fun onPageChanged(new: Int) {
        val old = position
        position = new
        _items.value?.getOrNull(new)?.card?.let { card ->
            historyJob?.cancel()
            historyJob = viewModelScope.launch(Dispatchers.IO) {
                delay(HISTORY_MS)
                if (!isWanted) return@launch
                ShortsHistory.add(card)
                WatchHistory.add(card)
            }
        }
        if (old == new) return
        val url = _items.value?.getOrNull(old)?.card?.url ?: return
        watched -= url
        watched += url
    }

    private var historyJob: Job? = null

    fun saveWatched() {
        // The feed remembers for itself what was watched there
        if (playlist != null) {
            ioSafe {
                ShortsHistory.save()
                WatchHistory.save()
            }
            return
        }
        ioSafe {
            VerticalCounter.save()
            ShortsWords.save()
            ShortsHistory.save()
            WatchHistory.save()
        }
        PlusSettings.shortsWatched =
            synchronized(watched) { watched.toList() }.takeLast(MAX_WATCHED)
    }

    fun forgetWatched() {
        watched.clear()
        saveWatched()
    }

    /** Only these are played, one after the other. Null for the feed itself. */
    var playlist: List<SearchResponse>? = null

    val isStarted: Boolean get() = job != null

    @Volatile
    private var found: MutableList<ShortVideo> = Collections.synchronizedList(ArrayList())

    fun start() {
        isWanted = true
        preload()
    }

    /** Begins with the video that was on screen when the app was closed, without playing it */
    fun preload() {
        readCover()
        if (!isStarted) restart(withLast = playlist == null)
    }

    private val frameFile get() = context?.let { File(it.cacheDir, FRAME_FILE) }

    /** Also keeps the links, most of them still work the next time */
    fun saveLast(video: ShortVideo) {
        if (playlist != null) return
        val next = synchronized(found) {
            val index = found.indexOf(video)
            if (index < 0) emptyList() else found.drop(index + 1).take(SAVED_NEXT)
        }
        PlusSettings.shortsLast =
            JSONObject().put("videos", JSONArray((listOf(video) + next).map { toJson(it) })).toString()
        val frame = video.frame
        ioSafe {
            val file = frameFile ?: return@ioSafe
            if (frame == null) file.delete()
            else file.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
    }

    private fun toJson(video: ShortVideo): JSONObject {
        val card = video.card
        val link = video.link
        return JSONObject().put("site", card.apiName).put("name", card.name)
            .put("url", card.url).put("poster", card.posterUrl).put("time", video.positionMs)
            .put("duration", video.durationMs)
            .put("vertical", video.isVertical).put("intro", video.introMs).apply {
                if (link.audioTracks.isEmpty()) put(
                    "link", JSONObject().put("source", link.source).put("name", link.name)
                        .put("url", link.url).put("type", link.type.name)
                        .put("referer", link.referer).put("quality", link.quality)
                        .put("headers", JSONObject(link.headers))
                )
            }
    }

    private suspend fun fromJson(json: JSONObject): ShortVideo? {
        val site = json.getString("site")
        // Plugins are loaded one by one after the start
        for (attempt in 1..300) {
            if (getApiFromNameNull(site) != null) break
            delay(100)
        }
        val api = getApiFromNameNull(site) ?: return null
        val card = api.newMovieSearchResponse(
            json.getString("name"), json.getString("url"), TvType.Movie, false
        ) { posterUrl = json.optString("poster").ifBlank { null } }
        if (HiddenVideos.filter(listOf(card)).isEmpty()) return null
        val saved = json.optJSONObject("link")
        val video = if (saved == null) {
            withTimeoutOrNull(CHECK_TIMEOUT_MS) { check(APIRepository(api), card, {}, {}) }
        } else {
            val link = newExtractorLink(
                saved.getString("source"), saved.getString("name"), saved.getString("url"),
                ExtractorLinkType.entries.firstOrNull { it.name == saved.getString("type") }
            ) {
                referer = saved.getString("referer")
                quality = saved.getInt("quality")
                val all = saved.getJSONObject("headers")
                headers = all.keys().asSequence().associateWith { all.getString(it) }
            }
            ShortVideo(
                card, api, link, json.getBoolean("vertical"), introMs = json.optLong("intro")
            )
        }
        return video?.also {
            it.positionMs = json.optLong("time")
            it.durationMs = json.optLong("duration")
        }
    }

    /** The videos from before the app was closed, [onFound] gets them one by one */
    private suspend fun findSaved(onFound: suspend (ShortVideo) -> Unit) {
        val videos = JSONObject(PlusSettings.shortsLast ?: return).getJSONArray("videos")
        for (index in 0 until videos.length()) {
            val json = videos.getJSONObject(index)
            if (index == 0) coverJob?.join()
            val video = fromJson(json)
            if (video != null) {
                if (index == 0) video.frame = savedCover?.image
                onFound(video)
            } else if (index == 0) _cover.postValue(null)
        }
    }

    /** Loads the first video while the tab is not open, so that it plays at once */
    private suspend fun prepareFirst(video: ShortVideo) = withContext(Dispatchers.Main) {
        val context = context ?: return@withContext
        if (!isOpen && position == 0) players.prepare(context, video)
    }

    /** When it was last tried to get a new link for a video, only used on the main thread */
    private val renewed = HashMap<String, Long>()
    private val renewing = HashSet<String>()

    /** Links stop working after some time, so [video] gets a new one if it has not just got one */
    fun renew(video: ShortVideo, onFail: () -> Unit) {
        val url = video.card.url
        if (url in renewing) return
        val other = video.others.firstOrNull()
        if (other != null) return replace(
            video, ShortVideo(
                video.card, video.api, other, video.isVertical, video.print,
                video.others.drop(1), video.introMs
            )
        )
        val now = System.currentTimeMillis()
        if (now - (renewed[url] ?: 0) < RENEW_AGAIN_MS) return onFail()
        renewed[url] = now
        renewing += url
        viewModelScope.launch {
            val new = withContext(Dispatchers.IO) {
                withTimeoutOrNull(CHECK_TIMEOUT_MS) {
                    check(APIRepository(video.api), video.card, {}, {})
                }
            }
            renewing -= url
            if (new == null) return@launch onFail()
            replace(video, new)
        }
    }

    /** Must be called on the main thread */
    private fun replace(video: ShortVideo, new: ShortVideo) {
        new.positionMs = video.positionMs
        new.durationMs = video.durationMs
        new.frame = video.frame
        val list = found
        val all = synchronized(list) {
            val index = list.indexOf(video)
            if (index >= 0) list[index] = new
            list.toList()
        }
        // Not on a page, so nobody else would load it again
        val old = players.ready.remove(video)
        old?.release()
        if (old != null && !isOpen) context?.let { players.prepare(it, new) }
        _items.value = all
    }

    /** There is no next vertical video, others are only shown if the user wants that */
    @Volatile
    private var isRelaxed = false

    /** Something that was stopped may still be about to show what it has found */
    private fun publish(list: List<ShortVideo>) {
        viewModelScope.launch {
            if (list === found) _items.value = synchronized(list) { list.toList() }
        }
    }

    /** Goes on with other sites. What was found before stays, only the next videos of a site that
     * was turned off are not shown any longer. */
    fun changeSites() {
        val selected = PlusSettings.shortsSites.toSet()
        val old = synchronized(found) { found.toList() }
        if (old.isEmpty()) return restart()
        val videos =
            SitePool.keep(old, position) { selected.isEmpty() || it.card.apiName in selected }
        for (video in players.ready.keys.toList()) {
            if (video !in videos) players.ready.remove(video)?.release()
        }
        found = Collections.synchronizedList(ArrayList(videos))
        _items.value = videos
        launchSearch(withLast = false)
    }

    /** The others move up */
    fun remove(video: ShortVideo) {
        watched += video.card.url
        val list = found
        _items.value = synchronized(list) {
            list.remove(video)
            list.toList()
        }
    }

    fun restart(withLast: Boolean = false) {
        job?.cancel()
        found = Collections.synchronizedList(ArrayList())
        players.release()
        position = 0
        _items.value = emptyList()
        if (!withLast) _cover.value = null
        launchSearch(withLast)
    }

    private fun launchSearch(withLast: Boolean) {
        job?.cancel()
        isRelaxed = false
        again.clear()
        watchedBefore = synchronized(watched) { watched.toSet() }
        _status.value = Status(0, false)
        job = viewModelScope.launch(Dispatchers.IO) {
            try {
                playlist?.let { runPlaylist(it) } ?: run(withLast)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    /** All of them again and again */
    private suspend fun runPlaylist(cards: List<SearchResponse>) {
        val found = found
        while (true) {
            var isAdded = false
            for (card in cards) {
                while (found.size - position > AHEAD) delay(300)
                val api = getApiFromNameNull(card.apiName) ?: continue
                val video = within(CHECK_TIMEOUT_MS) { check(APIRepository(api), card, {}, {}) }
                currentCoroutineContext().ensureActive()
                if (video == null) continue
                isAdded = true
                found += video
                publish(found)
            }
            // None of them works any longer
            if (!isAdded) break
        }
        _status.postValue(Status(cards.size, true))
    }

    private suspend fun run(withLast: Boolean) = coroutineScope {
        val found = found
        val checked = AtomicInteger(0)
        val failures = ConcurrentHashMap<String, Int>()
        val saved = Collections.synchronizedSet(HashSet<String>())
        synchronized(found) { found.mapTo(saved) { it.card.url } }
        if (withLast) try {
            withTimeoutOrNull(LAST_TIMEOUT_MS) {
                findSaved { video ->
                    saved += video.card.url
                    found += video
                    publish(found)
                    if (saved.size == 1) prepareFirst(video)
                }
            }
        } catch (e: JSONException) {
            logError(e)
        }
        /** @return if the video was added */
        suspend fun add(repo: APIRepository, card: SearchResponse): Boolean {
            while (isEnough()) delay(300)
            if (!isOpen) checksLeft.decrementAndGet()
            if ((failures[repo.name] ?: 0) >= MAX_FAILURES) {
                // Leaves out as many as it had failures, then it is tried again
                if (failures.merge(repo.name, 1) { old, one -> old + one }!! >= 2 * MAX_FAILURES)
                    failures.remove(repo.name)
                return false
            }
            var isBroken = true
            val video = within(CHECK_TIMEOUT_MS) {
                check(repo, card, { isBroken = false }) { ad ->
                    // One of them was already found before it was clear that it is an ad
                    synchronized(found) {
                        for (index in found.lastIndex downTo position + 1) {
                            if (found[index].print == ad) found.removeAt(index)
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (isBroken) failures.merge(repo.name, 1) { old, one -> old + one }
            else failures.remove(repo.name)
            if (video != null) {
                found += video
                publish(found)
                if (found.size == 1) prepareFirst(video)
            }
            _status.postValue(Status(checked.incrementAndGet(), false))
            return video != null
        }

        launch {
            var waited = 0L
            var next = 0
            while (true) {
                delay(AGAIN_MS)
                val ahead = found.size - position - 1
                if (isOpen && isWanted && ahead <= 1 && found.size > NOT_AGAIN) {
                    // Swiping down works in any case, what is found later comes after it
                    if (next >= found.size - NOT_AGAIN) next = 0
                    found += found[next++].copy()
                    publish(found)
                }
                waited = if (ahead > 0 || !isOpen) 0 else waited + 500
                isRelaxed = PlusSettings.shortsMixed &&
                        (waited >= STRICT_MS || isRelaxed && ahead < HUNGRY)
            }
        }
        val categories = PlusSettings.shortsCategories
        if (categories.isEmpty()) findOnSites { repo, card -> card.url !in saved && add(repo, card) }
        else {
            val candidates = Channel<Pair<APIRepository, SearchResponse>>(10)
            launch {
                try {
                    findInCategories(categories, candidates)
                } finally {
                    candidates.close()
                }
            }
            List(CHECKS_AT_ONCE) {
                launch {
                    for ((repo, card) in candidates) if (card.url !in saved) add(repo, card)
                }
            }.joinAll()
        }

        // A site that did not answer once is asked again later
        if (categories.isEmpty()) launch {
            while (true) {
                delay(ASK_AGAIN_MS)
                val known = synchronized(found) { found.map { it.card.url } }.toSet()
                if (known.isNotEmpty()) findOnSites { repo, card -> card.url !in known && add(repo, card) }
            }
        }

        // Never gives up, there is always something else to try
        while (true) {
            while (found.isEmpty() && again.isEmpty()) {
                failures.clear()
                findOnSites { repo, card -> add(repo, card) }
                if (found.isEmpty() && again.isEmpty()) delay(3000)
            }

            // Nothing new is left, so everything that was watched comes again, the oldest first
            val order = watchedBefore.withIndex().associate { it.value to it.index }
            var round = synchronized(again) { again.toList() }.distinctBy { it.second.url }.sortedBy { order[it.second.url] ?: 0 }
            while (true) {
                failures.clear()
                var isAdded = false
                for ((repo, card) in round) if (add(repo, card)) isAdded = true
                if (!isAdded && round.isNotEmpty() || found.isEmpty()) break
                round = synchronized(found) { found.toList() }.distinctBy { it.card.url }
                    .map { APIRepository(it.api) to it.card }
            }
            again.clear()
            delay(3000)
        }
    }

    private var counting: Job? = null
    private val _counted = MutableLiveData(0)

    /** Changes when more is known about the number of vertical videos */
    val counted: LiveData<Int> get() = _counted

    /** The sites that have not answered yet */
    private val uncounted: MutableSet<String> = Collections.synchronizedSet(HashSet())

    fun verticalText(site: String): String? =
        VerticalCounter.textOf(site) ?: if (site in uncounted) "…" else "?"

    /** No site tells how many vertical videos it has. So the results for that word are counted, and
     * some of them are looked at to find out how many of them really are vertical. */
    fun countVertical() {
        counting?.cancel()
        val sites = context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false).orEmpty()
            .distinctBy { it.name }.filter { VerticalCounter.textOf(it.name).let { text -> text == null || text.endsWith("+") } }
        uncounted.clear()
        uncounted += sites.map { it.name }
        val queue = ConcurrentLinkedQueue(sites.shuffled())
        counting = viewModelScope.launch(Dispatchers.IO) {
            List(COUNTED_AT_ONCE) {
                launch {
                    while (true) {
                        val api = queue.poll() ?: break
                        try {
                            countVertical(APIRepository(api))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            logError(t)
                        }
                        uncounted -= api.name
                        _counted.postValue((0..Int.MAX_VALUE).random())
                    }
                }
            }.joinAll()
            VerticalCounter.save()
        }
    }

    fun stopCounting() {
        counting?.cancel()
        ioSafe { VerticalCounter.save() }
    }

    private suspend fun countVertical(repo: APIRepository) = coroutineScope {
        suspend fun load(query: String, page: Int) = (within(SEARCH_TIMEOUT_MS) {
            repo.search(query, page)
        } as? Resource.Success)?.value

        suspend fun lookAt(cards: List<SearchResponse>) {
            for (card in cards) {
                within(CHECK_TIMEOUT_MS) { look(repo, card) }
                _counted.postValue((0..Int.MAX_VALUE).random())
            }
        }

        val missing = VerticalCounter.MIN_CHECKED + 3 - (VerticalCounter.of(repo.name)?.checked ?: 0)
        // Not every site knows the same words
        var result: Pair<String, SearchResponseList>? = null
        for (word in ShortsWords.toCount(repo.api.lang)) {
            result = word to (load(word, 1)?.takeIf { it.items.isNotEmpty() } ?: continue)
            break
        }
        val (query, first) = result ?: run {
            // It has none of them, but there may still be vertical videos
            if (missing <= 0 || !repo.api.hasMainPage) return@coroutineScope
            val section = ShortsWords.sections(repo.api.mainPage.map { it.name }).lastOrNull()
            val home = (within(SEARCH_TIMEOUT_MS) {
                repo.getMainPage(1, section ?: return@within null)
            } as? Resource.Success)?.value.orEmpty()
            val cards = home.filterNotNull().flatMap { it.items }.flatMap { it.list }.take(MOST_SHAPES)
            return@coroutineScope lookAt(PosterShape.best(marked(cards), missing).take(missing))
        }
        val cards = first.items.shuffled().take(MOST_SHAPES)
        val best = async { PosterShape.best(marked(cards), VerticalCounter.MIN_CHECKED + 3) }
        val total = async {
            if (VerticalCounter.totalOf(repo.name) != null) return@async
            val count = if (!first.hasNext) first.items.size else within(COUNT_TIMEOUT_MS) {
                PluginExtras.totalOf(repo.api, query) ?: PageCounter.count { page ->
                    load(query, page)?.items.orEmpty().map { it.url }.toSet()
                }?.count
            }
            // Only this part of them is worth a look, the others do not count
            if (count != null) VerticalCounter.setTotal(
                repo.name, (count.toLong() * best.await().size / cards.size).toInt().coerceAtLeast(1)
            )
        }
        if (missing > 0) lookAt(best.await().shuffled().take(missing))
        total.await()
    }

    /** Only finds out if the video is vertical */
    private suspend fun look(repo: APIRepository, card: SearchResponse) {
        val page = loadPage(repo, card.url) ?: return
        val said = PluginExtras.isVertical(repo.api, card.url)
        // Much faster than looking at the video
        if (said != null && ShortsWords.isTrusted(repo.name))
            return VerticalCounter.add(repo.name, card.url, said)
        val data = dataOf(page) ?: return
        val links = Collections.synchronizedList(ArrayList<ExtractorLink>())
        withContext(pluginDispatcher) { repo.loadLinks(data, false, {}) { links += it } }
        val all = synchronized(links) { links.toList() }
            .filter { it !is DrmExtractorLink && !AdFilter.isAdLink(it.url) }
        for (link in all.sortedBy { it.quality }.take(2)) {
            val info = probe(context ?: return, repo.api, link) ?: continue
            info.isVertical?.let { VerticalCounter.add(repo.name, card.url, it) }
            ShortsWords.learnSize(repo.name, said, info.isVertical)
            return
        }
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

    /** Some plugins do not notice that nobody waits for them anymore, so they are left behind */
    private suspend fun <T> within(millis: Long, block: suspend () -> T): T? {
        val work = viewModelScope.async(Dispatchers.IO) { block() }
        return try {
            withTimeoutOrNull(millis) { work.await() }
        } finally {
            work.cancel()
        }
    }

    /** Decoding pictures needs memory */
    private val shapeLimit = Semaphore(4)

    /** Those that look like a vertical video first */
    private suspend fun byShape(cards: List<SearchResponse>): List<SearchResponse> =
        marked(cards).sortedByDescending { it.second }.map { it.first }

    /** In a random order together with their [PosterShape.mark] */
    private suspend fun marked(cards: List<SearchResponse>): List<Pair<SearchResponse, Int>> =
        cards.shuffled().map { it to shapeOf(it) }
            .map { (card, shape) -> card to PosterShape.mark(shape.await(), card.name) }

    private fun shapeOf(card: SearchResponse) = viewModelScope.async(Dispatchers.IO) {
        val url = card.posterUrl ?: return@async 0
        withTimeoutOrNull(SHAPE_TIMEOUT_MS) {
            shapeLimit.withPermit { context?.loadBitmap(url, card.posterHeaders, 160) }
        }?.let { image ->
            PosterShape.guess(image.width, image.height) { x, y ->
                val color = image.getPixel(x, y)
                (Color.red(color) + Color.green(color) + Color.blue(color)) / 3
            }
        } ?: 0
    }

    /** The page of a video without everything that is not needed to play it */
    private suspend fun loadPage(repo: APIRepository, url: String): LoadResponse? {
        val result = safeApiCall {
            withContext(pluginDispatcher + CoroutineName(PLAIN_PAGE)) {
                withTimeout(PAGE_TIMEOUT_MS) { repo.api.load(repo.api.fixUrl(url)) }
            }
        }
        return (result as? Resource.Success)?.value
    }

    /** Every worker takes any site and looks for one video there, then it goes on with another
     * site. So nobody waits for a site that is slow or has nothing. */
    private suspend fun findOnSites(
        add: suspend (APIRepository, SearchResponse) -> Boolean
    ) = coroutineScope {
        val sites = findSites()
        val pool = SitePool(sites.map { it.name }, System::currentTimeMillis) { name ->
            if (!PlusSettings.shortsVertical) null
            else VerticalCounter.of(name)?.takeIf { it.checked >= TRIES }
                ?.let { it.vertical.toDouble() / it.checked }
        }
        val seen = Collections.synchronizedSet(HashSet<String>())
        val feeds = sites.associate { it.name to SiteFeed(it, seen) }
        repeat(WORKERS) { worker ->
            launch {
                while (!pool.isDone) {
                    val isCalm = worker >= CALM_WORKERS &&
                            (!isOpen || found.size - position > HUNGRY)
                    // The list of the sites is open, which needs the connection for itself
                    val isCounting = counting?.isActive == true && found.size - position > 1
                    if (isEnough() || isCalm || isCounting) {
                        delay(300)
                        continue
                    }
                    val name = pool.take()
                    if (name == null) {
                        delay(200)
                        continue
                    }
                    var answer = SitePool.Answer.BROKEN
                    try {
                        answer = feeds.getValue(name).findOne(add)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        logError(t)
                    } finally {
                        pool.give(name, answer)
                    }
                }
            }
        }
    }

    /** The videos of one site in a random order, only used by one worker at a time */
    private inner class SiteFeed(
        private val repo: APIRepository, private val seen: MutableSet<String>
    ) {
        private val cards = ArrayDeque<SearchResponse>()

        /** A word to search for, or a category if it is null. The best ones come first. */
        private inner class Source(val query: String?, val section: Int, val expected: Double) {
            var page = 1
            var first = 1
            private val key = query ?: "#$section"

            val score get() = ShortsWords.score(ShortsWords.of(repo.name, key), expected)

            fun add(isFound: Boolean, checked: Int = 1) =
                ShortsWords.add(repo.name, key, isFound, checked)
        }

        private val sources = ArrayList<Source>().apply {
            if (repo.api.hasMainPage) {
                ShortsWords.sections(repo.api.mainPage.map { it.name })
                    .mapTo(this) { Source(null, it, if (it == 0) 0.1 else 0.15) }
            }
            ShortsWords.of(repo.api.lang).mapIndexedTo(this) { index, word ->
                Source(word, 0, if (index < 2) 0.4 else 0.3)
            }
        }
        private var failures = 0

        /** Which source the cards come from */
        private var source: Source? = null

        private suspend fun load(source: Source, page: Int): SearchResponseList? {
            val result = within(SEARCH_TIMEOUT_MS) {
                if (source.query != null) repo.search(source.query, page)
                else when (val home = repo.getMainPage(page, source.section)) {
                    is Resource.Success -> Resource.Success(
                        newSearchResponseList(
                            home.value.filterNotNull().flatMap { it.items }.flatMap { it.list },
                            home.value.any { it?.hasNext == true }
                        )
                    )

                    is Resource.Failure -> home
                    is Resource.Loading -> null
                }
            }
            currentCoroutineContext().ensureActive()
            if (result is Resource.Success) failures = 0 else failures++
            return (result as? Resource.Success)?.value?.takeIf { it.items.isNotEmpty() }
        }

        /** @return false if there is nothing more */
        private suspend fun loadMore(): Boolean {
            while (cards.isEmpty()) {
                val best = sources.shuffled().maxByOrNull { it.score } ?: return false
                source = best
                var list: SearchResponseList? = null
                if (best.page == 1) {
                    val random = (1..RANDOM_SEARCH_PAGES).random()
                    if (random > 1) list = load(best, random)
                    // Does not answer at all, so the next one is not better
                    if (failures > 1) return false
                    // Not all of them have this many pages
                    best.first = if (list == null) 1 else random
                }
                if (list == null) list = load(best, CustomHome.pageOf(best.page, best.first))
                if (failures > 1) return false
                // Not asked first the next time
                if (list == null && failures == 0 && best.page == 1) best.add(false, EMPTY_WORD)
                // No answer, which says nothing about this word
                if (list == null && failures > 0) continue
                val hasNext = list != null && (list.hasNext || best.page < best.first)
                if (!hasNext || ++best.page > PAGES) sources -= best
                val new = usable(list?.items.orEmpty(), seen).mapNotNull { card ->
                    if (card.url !in watchedBefore) return@mapNotNull card
                    again += repo to card
                    null
                }
                // Every site has far more others, but their pictures look different
                cards += if (!PlusSettings.shortsVertical) new.shuffled()
                else byShape(new)
            }
            return true
        }

        suspend fun findOne(
            add: suspend (APIRepository, SearchResponse) -> Boolean
        ): SitePool.Answer {
            // Another chance after a rest
            failures = 0
            repeat(TRIES) {
                if (!loadMore()) {
                    return if (sources.isEmpty()) SitePool.Answer.DONE else SitePool.Answer.BROKEN
                }
                val isFound = add(repo, cards.removeFirst())
                source?.add(isFound)
                if (isFound) return SitePool.Answer.FOUND
            }
            return SitePool.Answer.NOTHING
        }
    }

    private fun usable(
        list: List<SearchResponse>, seen: MutableSet<String>
    ): List<SearchResponse> = AdFilter.dropAds(HiddenVideos.filter(list)).filter { card ->
        card.type != TvType.Live && card.type != TvType.Torrent && seen.add(card.url) && mayFit(card)
    }

    private fun mayFit(card: SearchResponse): Boolean {
        val meta = SearchMetaStore[card]
        return ShortsFilter.mayFit(
            meta?.durationSeconds, meta?.exact == true, PlusSettings.shortsSeconds
        )
    }

    private suspend fun sendAll(
        lists: List<List<SearchResponse>>, seen: MutableSet<String>,
        out: SendChannel<Pair<APIRepository, SearchResponse>>, repoOf: (String) -> APIRepository?
    ) {
        val old = watchedBefore
        for (card in SearchFilterEngine.interleave(
            lists.map { usable(it, seen) }
        )) {
            val repo = repoOf(card.apiName) ?: continue
            if (card.url in old) again += repo to card else out.send(repo to card)
        }
    }

    private suspend fun findInCategories(
        rows: List<CustomHomeRow>, out: SendChannel<Pair<APIRepository, SearchResponse>>
    ) {
        // Plugins are loaded one by one after the start
        for (attempt in 1..30) {
            if (rows.all { getApiFromNameNull(it.site) != null }) break
            delay(1000)
        }
        val repos = rows.map { it.site }.distinct()
            .mapNotNull { getApiFromNameNull(it) }.associate { it.name to APIRepository(it) }
        val seen = HashSet<String>()
        val finished = Collections.synchronizedSet(HashSet<String>())
        // Not the same videos every time
        val first = ConcurrentHashMap<String, Int>()

        suspend fun load(row: CustomHomeRow, page: Int): SiteCategories.Videos? {
            val api = repos[row.site]?.api ?: return null
            val result = withTimeoutOrNull(CATEGORY_TIMEOUT_MS) {
                withContext(pluginDispatcher) {
                    try {
                        CustomHome.loadPage(api, row, page)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        logError(t)
                        null
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            return result
        }

        for (page in 1..CATEGORY_PAGES) for (group in rows.shuffled().chunked(SITES_AT_ONCE)) {
            while (!isOpen && isEnough()) delay(300)
            val lists = group.filter { it.label !in finished }.amap { row ->
                var videos: SiteCategories.Videos? = null
                if (page == 1) {
                    val random = randomPages.next(row.label)
                    if (random > 1) videos = load(row, random)
                    // Not all of them have this many pages
                    first[row.label] = if (videos == null) 1 else random
                    if (videos == null && random > 1) randomPages.fail(row.label, random)
                }
                val start = first[row.label] ?: 1
                if (videos == null) videos = load(row, CustomHome.pageOf(page, start))
                if (videos == null || (!videos.hasNext && page >= start)) finished += row.label
                videos?.items.orEmpty().shuffled()
            }
            sendAll(lists, seen, out) { repos[it] }
        }
    }

    /** Which card had which video, an ad is played for many of them */
    private val cardsOf = ConcurrentHashMap<String, String>()

    /** Kept, as at first it is not known that it is an ad */
    private val ads: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet(PlusSettings.shortsAds))

    private fun isAd(print: String, card: SearchResponse): Boolean {
        if (print in ads) return true
        val other = cardsOf.putIfAbsent(print, card.url)
        if (other == null || other == card.url) return false
        ads += print
        PlusSettings.shortsAds = synchronized(ads) { ads.toList() }.takeLast(300)
        return true
    }

    /** @param onAnswer The site works, even if the video is not what we look for
     * @param onAd Gets the [ShortVideo.print] of what was found out to be an ad */
    private suspend fun check(
        repo: APIRepository, card: SearchResponse, onAnswer: () -> Unit, onAd: (String) -> Unit
    ): ShortVideo? {
        // Whatever was liked is shown
        val isLiked = playlist != null
        val limit = if (isLiked) 0 else PlusSettings.shortsSeconds
        // The length is often only known a moment after the search result
        if (!isLiked && !mayFit(card)) {
            onAnswer()
            return null
        }
        val page = loadPage(repo, card.url) ?: return null
        if (!isLiked && HiddenVideos.isStopped(repo.name, page.name, page.tags.orEmpty())) {
            onAnswer()
            return null
        }
        val length = page.duration?.takeIf { it > 0 }?.times(60)
        if (!ShortsFilter.mayFit(length, false, limit)) {
            onAnswer()
            return null
        }
        val said = PluginExtras.isVertical(repo.api, card.url)
        if (!isLiked && PlusSettings.shortsVertical && !isRelaxed && said == false &&
            ShortsWords.isTrusted(repo.name)
        ) {
            onAnswer()
            VerticalCounter.add(repo.name, card.url, false)
            return null
        }
        val links = Collections.synchronizedList(ArrayList<ExtractorLink>())
        val minQuality = PlusSettings.shortsMinQuality
        val data = dataOf(page) ?: return null
        withContext(pluginDispatcher) { repo.loadLinks(data, false, {}) { links += it } }
        val meta = SearchMetaStore[card]?.takeIf { it.durationSeconds != null }

        val sorted = ShortsFilter.sortLinks(
            synchronized(links) { links.toList() }, minQuality, PlusSettings.shortsMaxQuality
        )
            .filter { it !is DrmExtractorLink && !AdFilter.isAdLink(it.url) }
        for (link in sorted.take(4)) {
            val info = probe(context ?: return null, repo.api, link) ?: continue
            onAnswer()
            if (AdFilter.isOtherVideo(
                    meta?.durationSeconds ?: length, meta?.exact == true, info.seconds
                )
            ) continue
            info.isVertical?.let { VerticalCounter.add(repo.name, card.url, it) }
            ShortsWords.learnSize(repo.name, said, info.isVertical)
            val print = info.print?.let { "${repo.name}|$it" }
            if (!isLiked && print != null && isAd(print, card)) {
                onAd(print)
                continue
            }
            if (info.seconds != null) {
                SearchMetaStore.put(card, SearchMeta(durationSeconds = info.seconds, exact = true))
            }
            if (!ShortsFilter.mayFit(info.seconds, true, limit)) return null
            if (!isLiked && PlusSettings.shortsVertical && !isRelaxed && info.isVertical != true) return null
            if (info.quality in 1 until minQuality) continue
            return ShortVideo(
                card, repo.api, link, info.isVertical == true, print,
                sorted.dropWhile { it !== link }.drop(1).take(3),
                // Nothing would be left of a very short one
                maxOf(PluginExtras.introOf(repo.api, card.url), INTROS[repo.name] ?: 0)
                    .takeIf { (info.seconds ?: 0) * 1000L > it * 2 } ?: 0
            )
        }
        return null
    }

    /** @param quality Of the best track, 0 if it is not known */
    private class Info(
        val seconds: Int?, val isVertical: Boolean?, val print: String?, val quality: Int
    )

    /** Only reads the beginning of the video, no site tells if it is vertical */
    private suspend fun probe(context: Context, api: MainAPI, link: ExtractorLink): Info? = try {
        MetadataRetriever.Builder(context, mediaOf(link))
            .setMediaSourceFactory(sourceOf(api, link)).build().use { retriever ->
                val (groups, duration) = runInterruptible {
                    retriever.retrieveTrackGroups().get(8, TimeUnit.SECONDS) to
                            retriever.retrieveDurationUs().get(8, TimeUnit.SECONDS)
                }
                val formats = (0 until groups.length).map { groups.get(it) }
                    .flatMap { group -> (0 until group.length).map { group.getFormat(it) } }
                    .filter { it.width > 0 && it.height > 0 }
                val format = formats.firstOrNull()
                val seconds =
                    duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { (it / 1_000_000).toInt() }
                Info(
                    seconds,
                    format?.let { ShortsFilter.isVertical(it.width, it.height, it.rotationDegrees) },
                    if (format == null || seconds == null || seconds > AdFilter.MAX_AD_SECONDS) null
                    else "$duration ${format.width}x${format.height}",
                    formats.maxOfOrNull { minOf(it.width, it.height) } ?: 0
                )
            }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        logError(t)
        null
    }
}
