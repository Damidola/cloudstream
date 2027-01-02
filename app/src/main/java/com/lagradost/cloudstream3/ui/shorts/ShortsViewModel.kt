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
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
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
import com.lagradost.cloudstream3.ui.clips.PageLinks
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.history.WatchHistoryLog
import com.lagradost.cloudstream3.ui.StopWords
import com.lagradost.cloudstream3.ui.home.CustomHome
import com.lagradost.cloudstream3.ui.home.CustomHomeRow
import com.lagradost.cloudstream3.ui.home.PageCounter
import com.lagradost.cloudstream3.ui.home.RandomPages
import com.lagradost.cloudstream3.ui.home.SiteCategories
import com.lagradost.cloudstream3.ui.result.PageAhead
import com.lagradost.cloudstream3.ui.search.SavedSearch
import com.lagradost.cloudstream3.ui.search.SearchFilterEngine
import com.lagradost.cloudstream3.ui.search.SearchMeta
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.ImageLoader.loadBitmap
import com.lagradost.cloudstream3.utils.AppContextUtils.isNetworkAvailable
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import android.app.ActivityManager
import android.os.SystemClock
import android.util.Log
import com.lagradost.cloudstream3.utils.shortsPluginDispatcher
import java.io.File
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response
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
    /** What the page of the video said, the feed looks at new stop words with it */
    @Volatile
    var pageName: String? = null
    @Volatile
    var pageTags: List<String> = emptyList()
    @Volatile
    var pageDescription: String? = null
    @Volatile
    var pageAuthor: String? = null

    fun info() = PluginExtras.ShortsInfo(pageTags, pageDescription, pageAuthor)

    /** Where it was when the tab was left */
    var positionMs = 0L

    /** Known once it was played, so the line at the bottom is right at once */
    var durationMs = 0L

    /** What was on screen there, shown until it plays again */
    var frame: Bitmap? = null

    /** Emergency reserve item, which may intentionally replay an earlier video. */
    var isReserveReplay = false
}

/** Shown until the first video is there, it looks the same
 * @param image What was on screen */
class ShortCover(
    val card: SearchResponse, val image: Bitmap?, val isVertical: Boolean,
    val positionMs: Long, val durationMs: Long,
    val info: PluginExtras.ShortsInfo = PluginExtras.ShortsInfo(),
)

@OptIn(UnstableApi::class)
class ShortsViewModel : ViewModel() {
    companion object {

        /** Plugins that know it leave out the related videos, see PlainPage there */
        private const val PLAIN_PAGE = "plain-page"
        private const val PAGE_TIMEOUT_MS = ShortsFeedFlow.SOURCE_TIMEOUT_MS

        /** A video has to be on screen this long to be a part of the history */

        /** With less than this ahead all workers look for more, otherwise the phone would only be
         * busy with that */
        private const val HUNGRY = ShortsFeedFlow.PREFETCH_AHEAD
        private const val CALM_WORKERS = 2

        /** Searches start on one of the first pages, sites are slower with later ones */
        private const val RANDOM_SEARCH_PAGES = 6
        private const val PAGES = 100
        private const val SITES_AT_ONCE = 5
        private const val CHECKS_AT_ONCE = 5
        private const val BASE_WORKERS = 3
        private const val WORKERS = 4
        private const val MAX_LOAD_MORE_PAGES = 2
        private const val SITE_TURN_TIMEOUT_MS = 12_000L
        private const val HEAP_GUARD_RATIO = 0.75

        /** There always has to be a next video, no matter how fast somebody swipes. A link that does
         * not work any longer gets a new one, see [renew]. */
        private const val AHEAD = 30

        /** Found before the feed is opened */
        private const val PRELOADED = 12

        private const val PRELOAD_CHECKS = 60

        private const val LOOK_MS = 500L

        /** All sites were asked, they rest for so long if there was nothing new */
        private const val ROUND_MS = 1_000L
        private const val EMPTY_ROUND_MS = 10_000L

        /** After so many times without anything new it begins with the first pages again */
        private const val EMPTY_ROUNDS = 3

        /** Kept together with the last one, so that the next start does not have to look for them */
        private const val SAVED_NEXT = 30
        private const val FRAME_FILE = "feed_frame.jpg"
        private const val PLUGIN_TIMEOUT_MS = 45_000L
        private const val ALIVE_TIMEOUT_MS = 8_000L
        private const val REFRESHED_AT_ONCE = 2
        private const val MAX_FAILURES = 5
        private const val CHECK_TIMEOUT_MS = ShortsFeedFlow.SOURCE_TIMEOUT_MS

        private const val PERF_TAG = "ShortsPerf"

        /** So many links of a video are looked at, and each one only for so long */
        private const val PROBE_LINKS = 2
        private const val PROBE_TIMEOUT_MS = 2_500L
        private const val BY_SHAPE_CAP = 12
        private const val BY_SHAPE_BUDGET_MS = 1_500L
        private const val STARTS_AT_ONCE = 3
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
        private const val CATEGORY_TIMEOUT_MS = ShortsFeedFlow.SOURCE_TIMEOUT_MS
        private const val CATEGORY_PAGES = 50
        private const val RENEW_AGAIN_MS = 60_000L

        /** Sites that begin every video with something else and do not say so */
        private val INTROS = mapOf("TubeSafari" to 5_000L)

        /** @param known What the plugin or the saved video says
         * @param seconds Length of the whole video, null if it is not known */
        private fun introOf(site: String, known: Long, seconds: Int?): Long =
            maxOf(known, INTROS[siteTitle(site)] ?: 0)
                // Nothing would be left of a very short one
                .takeIf { seconds == null || seconds * 1000L > it * 2 } ?: 0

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
            val plugin = getApiFromNameNull(api.name)
            val interceptor = if (plugin == null && api is SavedSearch.SavedApi)
                PluginInterceptor(api.name, link) else (plugin ?: api).getVideoInterceptor(link)
            val client = if (interceptor == null) app.baseClient
            else app.baseClient.newBuilder().addInterceptor(interceptor).build()
            val agent = link.headers.entries
                .find { it.key.equals("User-Agent", ignoreCase = true) }?.value ?: USER_AGENT
            return OkHttpDataSource.Factory(client).setUserAgent(agent)
                .setDefaultRequestProperties(link.getAllHeaders())
        }

        /** The videos from the last time are there before their plugins are */
        private class PluginInterceptor(
            private val site: String, private val link: ExtractorLink
        ) : Interceptor {
            private val own by lazy { getApiFromNameNull(site)?.getVideoInterceptor(link) }

            override fun intercept(chain: Interceptor.Chain): Response {
                val interceptor = if (getApiFromNameNull(site) == null) null else own
                return interceptor?.intercept(chain) ?: chain.proceed(chain.request())
            }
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

    /** Sets an immediate cover for the first item of a liked playlist so buttons and title draw right away without a spinner */
    fun setPlaylistCover(card: SearchResponse) {
        _cover.value = ShortCover(card, null, true, 0L, 0L)
        isCoverRead = true
    }

    /** Needs neither the plugins nor the internet, so the tab has it from the beginning */
    fun readCover() {
        if (coverJob != null || isStarted || playlist != null) return
        coverJob = viewModelScope.launch {
            savedCover = withContext(Dispatchers.IO) { safe { loadCover() } }?.takeUnless { cover ->
                val seconds = (cover.durationMs / 1000L).toInt()
                seconds > 0 && !ShortsFilter.mayFit(
                    seconds, true, ShortsShared.seconds(cover.card.apiName), ShortsShared.minSeconds(cover.card.apiName)
                )
            }
            _cover.value = savedCover
            isCoverRead = true
        }
    }

    /** Plugins are loaded one by one after the start, so a missing plugin only counts once they are there */
    @Volatile
    private var pluginsSettled = false

    /** Saved videos of a plugin that is turned off or gone are taken out once the plugins are loaded */
    private fun dropGonePlugins(list: MutableList<ShortVideo>) {
        if (playlist != null) return
        val removed = synchronized(list) {
            val gone = list.filter { !fromSelectedSite(it.card.apiName) || ShortsBadItems.isBad(it.card) }
            if (gone.isNotEmpty()) list.removeAll(gone.toSet())
            gone
        }
        if (removed.isEmpty()) return
        val all = synchronized(list) { list.toList() }
        if (position >= all.size) position = (all.size - 1).coerceAtLeast(0)
        if (all.none { it.card.url == savedCover?.card?.url }) {
            savedCover = null
            _cover.postValue(null)
        }
        Log.d(PERF_TAG, "dropped " + removed.size + " saved videos of disabled or failed plugins")
        publish(list)
    }

    @Volatile
    private var fallbackToAllShorts = false

    private fun fromSelectedSite(site: String): Boolean =
        playlist != null || ((fallbackToAllShorts && site !in PlusSettings.archivedFeedSites) || ShortsSourceSelection.allows(
            site, PlusSettings.shortsSites, PlusSettings.archivedFeedSites
        )) && (!pluginsSettled || getApiFromNameNull(site) != null)

    private fun loadCover(): ShortCover? {
        val json = JSONObject(PlusSettings.shortsLast ?: return null).getJSONArray("videos")
            .optJSONObject(0) ?: return null
        if (!fromSelectedSite(json.optString("site"))) return null
        if (com.lagradost.cloudstream3.utils.HtmlTextCleaner.isJunkTitle(json.optString("name")) ||
            junkXnxxUrl(json.optString("url"))) return null
        val card = SavedSearch.cardOf(
            json.getString("site"), json.getString("name"), json.getString("url"),
            json.optString("poster").ifBlank { null }
        )
        val image = frameFile?.takeIf { it.exists() }?.let {
            BitmapFactory.decodeFile(it.path, com.lagradost.cloudstream3.utils.CoverMemory.savedFrameOptions())
        }?.takeUnless { bmp ->
            if (ShortsFrameCheck.isMostlyBlack(bmp)) {
                bmp.recycle()
                true
            } else false
        }
        return ShortCover(
            card, image, json.getBoolean("vertical"),
            json.optLong("time"), json.optLong("duration"), savedInfo(json)
        )
    }

    private fun savedInfo(json: JSONObject): PluginExtras.ShortsInfo {
        val tags = json.optJSONArray("pageTags")
        return PluginExtras.ShortsInfo(
            if (tags == null) emptyList() else (0 until tags.length()).map { tags.optString(it) },
            (json.opt("pageDescription") as? String)?.ifBlank { null },
            (json.opt("pageAuthor") as? String)?.ifBlank { null },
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

    private fun isLowRamDevice(): Boolean =
        (context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true

    private fun isEnough(): Boolean {
        val ahead = found.size - position
        val targetAhead = ShortsFeedFlow.prefetchAheadWindow(isLowRamDevice())
        return if (isOpen) ahead > targetAhead else ahead > PRELOADED || checksLeft.get() <= 0
    }

    /** It was already playing before another tab, page or app was opened */
    var wasLeft = false
    var leftAtMs = 0L

    /** It was playing when its page was opened, so it goes on after that */
    var goesOn = false

    /** The play button was touched */
    var isWanted = false
        private set

    /** Players of the videos, they stay for a while after leaving the tab */
    val players = ShortsPlayers().apply {
        onBroken = { video ->
            renew(video) {
                forgetReserve(video)
                drop(video)
            }
        }
    }

    override fun onCleared() {
        if (reserveDirty && reserveLoaded) ioSafe { persistReserve() }
        StopWords.unlisten(stopWordsChanged)
        players.release()
        super.onCleared()
    }

    private var job: Job? = null

    /** The first-load watchdog has fired; keep the empty state visible until a video arrives. */
    @Volatile
    private var initialFeedTimedOut = false

    /** Rounds in a row that found nothing new */
    @Volatile
    private var emptyRounds = 0

    /** Wakes a waiting search when the user gets near the bottom */
    private val moreRequests = Channel<Unit>(Channel.CONFLATED)

    private fun aheadNow(): Int = found.size - position - 1

    /** Tag priority gives way while the buffer is low, so swiping down never ends */
    private fun tagsRelaxed(): Boolean =
        playlist == null && ShortsFeedFlow.relaxTags(aheadNow(), emptyRounds)

    private suspend fun pauseSearch(ms: Long) {
        val started = System.currentTimeMillis()
        withTimeoutOrNull(ms) { moreRequests.receive() }
        // A wake-up that was already queued returns at once; never spin on it
        if (System.currentTimeMillis() - started < 20L) delay(50L)
    }

    /**
     * Called when the page changes. Near the bottom, or with few videos ahead, a waiting
     * search is woken at once, and a search that stopped is started again.
     */
    fun ensureAhead(at: Int) {
        if (playlist != null) return
        val size = synchronized(found) { found.size }
        val ahead = size - at - 1
        if (!ShortsFeedFlow.nearEnd(at, size) && !ShortsFeedFlow.isHungry(ahead)) return
        moreRequests.trySend(Unit)
        val current = job
        if (current == null || !current.isActive) launchSearch(withLast = false)
    }

    /** Atomic multi-key deduplicator across parallel workers, reserve, and source cycling. */
    internal val deduplicator = ShortsDeduplicator()

    /** [WatchedLinks.keysOf] of everything that is in the feed right now */
    private val taken: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** @return If neither this video nor the same one from another site is there already */
    private fun claim(card: SearchResponse): Boolean = synchronized(taken) {
        val keys = WatchedLinks.keysOf(card) + listOfNotNull(SeenMedia.keyOf(card))
        if (keys.any { it in taken }) false else {
            taken += keys
            true
        }
    }

    /** The same video was already shown, also when it was posted again under another id or title */
    private fun seenMedia(card: SearchResponse): Boolean =
        playlist == null && SeenMedia.keyOf(card)?.let { it in SeenMedia || it in taken } == true

    private fun isNew(card: SearchResponse) =
        !WatchHistoryLog.isShortWatched(card) &&
                WatchedLinks.keysOf(card).none { it in taken } &&
                !seenMedia(card) &&
                (playlist != null || !deduplicator.isSeen(card.apiName, card.url, card.name))

    private var relatedJob: Job? = null

    /** While a video plays, the posters and lengths of its first related videos are prepared */
    private fun prepareRelated(card: com.lagradost.cloudstream3.SearchResponse) {
        relatedJob?.cancel()
        if (PlusSettings.firstRelated == 0) return
        relatedJob = viewModelScope.launch(Dispatchers.IO) {
            delay(500)
            val api = getApiFromNameNull(card.apiName) ?: return@launch
            try {
                APIRepository(api).prepareRelated(card.url)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    fun onPageChanged(new: Int) {
        val old = position
        position = new
        _items.value?.getOrNull(new)?.card?.let { prepareRelated(it) }
        _items.value?.getOrNull(new)?.card?.let { card ->
            historyJob?.cancel()
            val deletion = WatchHistoryLog.changes.deleted
            historyJob = viewModelScope.launch(Dispatchers.IO) {
                if (!isWanted || deletion != WatchHistoryLog.changes.deleted) return@launch
                val watchedVideo = _items.value?.getOrNull(new)?.takeIf { it.card === card }
                WatchHistoryLog.addShort(
                    card, watchedVideo?.positionMs ?: 0L, deletion, watchedVideo
                )
                if (deletion != WatchHistoryLog.changes.deleted) return@launch
                ShortsHistory.add(card)
                WatchHistory.add(card)
                WatchHistoryLog.saveLater()
                if (playlist == null) {
                    WatchedLinks.add(card)
                    SeenMedia.add(SeenMedia.keyOf(card))
                }
            }
        }
        if (old != new) {
            _items.value?.getOrNull(old)?.let { previous ->
                val card = previous.card
                val time = previous.positionMs
                val deletion = WatchHistoryLog.changes.deleted
                ioSafe {
                    if (deletion == WatchHistoryLog.changes.deleted)
                        WatchHistoryLog.updateShort(card, time, previous)
                }
            }
        }
        if (old == new || playlist != null) return
        // Also excluded when it was skipped too quickly to be a part of the history
        val left = _items.value?.getOrNull(old)?.card ?: return
        WatchedLinks.add(left)
        SeenMedia.add(SeenMedia.keyOf(left))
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
            WatchedLinks.save()
        }
    }

    fun forgetWatched() {
        // The same as clearing History > Shorts
        clearReserve()
        WatchHistoryLog.clearShorts(saveAsync = true)
        appliedHistory = WatchHistoryLog.changes
        savedCover = null
        _cover.value = null
        PlusSettings.shortsLast = null
    }

    /** Only these are played, one after the other. Null for the feed itself. */
    var playlist: List<SearchResponse>? = null

    val isStarted: Boolean get() = job != null

    @Volatile
    private var found: MutableList<ShortVideo> = Collections.synchronizedList(ArrayList())

    fun start() {
        val wasWanted = isWanted
        isWanted = true
        preload()
        // The first video may have been selected before playback was wanted
        if (playlist == null && !wasWanted) onPageChanged(position)
    }

    /** Begins with the video that was on screen when the app was closed, without playing it */
    fun preload() {
        readCover()
        if (!isStarted) restart(withLast = playlist == null)
    }

    /** Restarts Shorts loading from scratch when the user taps Retry after a timeout or error. */
    fun retry() {
        isWanted = true
        initialFeedTimedOut = false
        restart(withLast = false)
    }

    private val frameFile get() = context?.let { File(it.cacheDir, FRAME_FILE) }

    /** Also keeps the links, most of them still work the next time */
    fun saveLast(video: ShortVideo) {
        val card = video.card
        val time = video.positionMs
        val deletion = WatchHistoryLog.changes.deleted
        ioSafe {
            if (deletion == WatchHistoryLog.changes.deleted)
                WatchHistoryLog.updateShort(card, time, video)
            WatchHistoryLog.save()
        }
        if (playlist != null || PlusSettings.incognito) return
        val next = synchronized(found) {
            val index = found.indexOf(video)
            if (index < 0) emptyList() else found.drop(index + 1).take(SAVED_NEXT)
        }
        PlusSettings.shortsLast =
            JSONObject().put("videos", JSONArray((listOf(video) + next).map { toJson(it) })).toString()
        val frame = video.frame?.takeUnless { ShortsFrameCheck.isMostlyBlack(it) }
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
            .put("vertical", video.isVertical).put("intro", video.introMs)
            .put("pageName", video.pageName).put("pageTags", JSONArray(video.pageTags))
            .put("pageDescription", video.pageDescription).put("pageAuthor", video.pageAuthor)
            .put("bitrate", ShortsAhead.bitrateOf(link.url) ?: 0).apply {
                if (link.audioTracks.isEmpty()) put(
                    "link", JSONObject().put("source", link.source).put("name", link.name)
                        .put("url", link.url).put("type", link.type.name)
                        .put("referer", link.referer).put("quality", link.quality)
                        .put("headers", JSONObject(link.headers))
                )
            }
    }

    /** Plugins are loaded one by one after the start */
    private suspend fun apiOf(site: String): MainAPI? = withTimeoutOrNull(PLUGIN_TIMEOUT_MS) {
        while (getApiFromNameNull(site) == null) delay(100)
        getApiFromNameNull(site)
    }

    /** Needs neither the plugin nor the internet, null if the link was not saved */
    private suspend fun fromJson(json: JSONObject): ShortVideo? {
        val site = json.getString("site")
        if (!fromSelectedSite(site)) return null
        val card = SavedSearch.cardOf(
            site, json.getString("name"), json.getString("url"),
            json.optString("poster").ifBlank { null }
        )
        if (HiddenVideos.filter(listOf(card)).isEmpty()) return null
        val cleaner = com.lagradost.cloudstream3.utils.HtmlTextCleaner
        if (playlist == null && (cleaner.isJunkTitle(card.name) || junkXnxxUrl(card.url) ||
                json.optString("pageName").let { it.isNotBlank() && cleaner.isJunkTitle(it) })) return null
        val saved = json.optJSONObject("link") ?: return null
        val pageTags = json.optJSONArray("pageTags")?.let { tags ->
            (0 until tags.length()).map { tags.optString(it) }
        }.orEmpty()
        val pageName = json.optString("pageName").ifBlank { null }
        if (playlist == null &&
            (feedStopped(site, pageName ?: card.name, pageTags) || feedStopped(site, card.name, pageTags) ||
                descriptionStopped(site, savedInfo(json).description, pageTags))
        ) return null
        val all = saved.getJSONObject("headers")
        val link = newExtractorLink(
            saved.getString("source"), saved.getString("name"), saved.getString("url"),
            ExtractorLinkType.entries.firstOrNull { it.name == saved.getString("type") }
        ) {
            referer = saved.getString("referer")
            quality = saved.getInt("quality")
            headers = all.keys().asSequence().associateWith { all.getString(it) }
        }
        return ShortVideo(
            card, getApiFromNameNull(site) ?: SavedSearch.SavedApi(site), link,
            json.getBoolean("vertical"),
            introMs = introOf(site, json.optLong("intro"), SearchMetaStore[card]?.durationSeconds)
        ).also {
            it.pageName = pageName
            it.pageTags = pageTags
            val info = savedInfo(json)
            it.pageDescription = info.description
            it.pageAuthor = info.author
            it.positionMs = json.optLong("time")
            it.durationMs = json.optLong("duration")
        }
    }

    /** The videos from before the app was closed. All of them are there at once, so the feed can be
     * swiped right after the start. */
    private fun junkXnxxUrl(url: String): Boolean =
        "xnxx.com/" in url && "_font_style_vertical-align" in url.lowercase()

    private suspend fun findSaved(): List<ShortVideo> {
        val videos = JSONObject(PlusSettings.shortsLast ?: return emptyList()).getJSONArray("videos")
        coverJob?.join()
        val all = (0 until videos.length()).map { index ->
            val json = videos.getJSONObject(index)
            fromJson(json)?.also { ShortsAhead.restore(it, json.optInt("bitrate")) }
        }
        // The video the feed was on is shown again, even though it is in the history now
        // A saved video of a site that is not selected is left out, the first one too
        val saved = all.filterNotNull()
        val first = saved.firstOrNull()
        if (first == null) {
            savedCover = null
            _cover.postValue(null)
        } else {
            first.frame = savedCover?.image
            claim(first.card)
        }
        val next = saved.drop(1).filter { isNew(it.card) && claim(it.card) }
            .sortedByDescending { ShortsAhead.isReady(it) }
        return listOfNotNull(first) + next
    }

    /** Loads the first video while the tab is not open, so that it plays at once */
    private suspend fun prepareFirst(video: ShortVideo) = withContext(Dispatchers.Main) {
        val context = context ?: return@withContext
        if (!isOpen && position == 0) players.prepare(context, video)
    }

    /** When it was last tried to get a new link for a video, only used on the main thread */
    private val renewed = HashMap<String, Long>()

    /** The links that are on their way and who waits for them */
    private val renewing = HashMap<String, MutableList<() -> Unit>>()

    /** Links stop working after some time, so [video] gets a new one if it has not just got one */
    fun renew(video: ShortVideo, onFail: () -> Unit) {
        val url = video.card.url
        renewing[url]?.let {
            it += onFail
            return
        }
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
        renewing[url] = arrayListOf(onFail)
        viewModelScope.launch {
            val new = withContext(Dispatchers.IO) {
                withTimeoutOrNull(CHECK_TIMEOUT_MS) {
                    check(APIRepository(getApiFromNameNull(video.api.name) ?: video.api), video.card, {}, {})
                }?.also { if (isAhead(video)) loadStart(it) }
            }
            val waiting = renewing.remove(url).orEmpty()
            if (new == null) return@launch waiting.forEach { it() }
            replace(video, new)
        }
    }

    /** Must be called on the main thread */
    private fun replace(video: ShortVideo, new: ShortVideo) {
        new.positionMs = video.positionMs
        new.durationMs = video.durationMs
        new.frame = video.frame
        if (new.pageName == null && new.pageTags.isEmpty()) {
            new.pageName = video.pageName
            new.pageTags = video.pageTags
        }
        if (new.pageDescription == null) new.pageDescription = video.pageDescription
        if (new.pageAuthor == null) new.pageAuthor = video.pageAuthor
        val list = found
        val all = synchronized(list) {
            val index = list.indexOf(video)
            if (index >= 0) list[index] = new
            list.toList()
        }
        // Not on a page, so nobody else would load it again
        val old = players.ready.remove(video)
        old?.let { players.retire(it) }
        if (old != null && !isOpen) context?.let { players.prepare(it, new) }
        _items.value = all
    }

    private fun isAhead(video: ShortVideo) =
        synchronized(found) { found.indexOf(video) } > position

    private suspend fun loadStart(video: ShortVideo): Boolean =
        ShortsAhead.loadStart(context ?: return false, video)

    /** It does not play, so the last one takes its place before anybody sees it. All others stay
     * where they are. Must be called on the main thread. */
    private fun drop(video: ShortVideo) {
        // Without a connection none of them plays
        if (context?.isNetworkAvailable() != true) return
        val list = found
        val all = synchronized(list) {
            val index = list.indexOf(video)
            if (index <= position) return
            val last = list.removeAt(list.lastIndex)
            if (last !== video) list[index] = last
            list.toList()
        }
        players.ready.remove(video)?.let { players.retire(it) }
        _items.value = all
    }

    /** If the site still gives the video away, links only work for some time */
    private suspend fun isAlive(video: ShortVideo): Boolean = try {
        // A timeout is a failed probe, not evidence that an expired saved link is still alive.
        withTimeoutOrNull(ALIVE_TIMEOUT_MS) {
            runInterruptible(Dispatchers.IO) {
                val source = networkOf(video.api, video.link).createDataSource()
                try {
                    source.open(DataSpec.Builder().setUri(video.link.url).setLength(2).build())
                } finally {
                    source.close()
                }
            }
        } != null
    } catch (e: HttpDataSource.InvalidResponseCodeException) {
        e.responseCode !in 400..499
    } catch (e: IOException) {
        // Nobody knows, there may be no connection
        true
    }

    /** Beginnings that are loaded ahead at the same time, the connection is shared with the feed */
    private val startsLimit = Semaphore(STARTS_AT_ONCE)
    private val sourceScorer = ShortsSourceScorer()
    private val diversity = ShortsDiversity()

    /** The videos from the last time are shown at once, and are looked at before their turn */
    private suspend fun refresh(videos: List<ShortVideo>) = coroutineScope {
        val limit = Semaphore(REFRESHED_AT_ONCE)
        for (video in videos) launch {
            val api = apiOf(video.api.name)
                ?: return@launch withContext(Dispatchers.Main) { drop(video) }
            limit.withPermit {
                while (players.isBusy) delay(200)
                if (!isAhead(video)) return@withPermit
                if (isAlive(video) && loadStart(video)) return@withPermit
                val new = within(CHECK_TIMEOUT_MS) { check(APIRepository(api), video.card, {}, {}) }
                    ?.takeIf { loadStart(it) }
                withContext(Dispatchers.Main) {
                    if (!isAhead(video)) return@withContext
                    if (new != null) replace(video, new) else drop(video)
                }
            }
        }
    }

    /** There is no next vertical video, others are only shown if the user wants that */
    @Volatile
    private var isRelaxed = false

    /** Something that was stopped may still be about to show what it has found */
    private fun publish(list: List<ShortVideo>) {
        viewModelScope.launch {
            if (list === found) {
                val wasEmpty = _items.value.isNullOrEmpty()
                val snapshot = synchronized(list) { list.toList() }
                _items.value = snapshot
                if (snapshot.isNotEmpty() && initialFeedTimedOut) {
                    initialFeedTimedOut = false
                    _status.value = Status(_status.value?.checked ?: 0, false)
                }
                if (wasEmpty && isWanted)
                    _items.value?.getOrNull(position)?.card?.let { prepareRelated(it) }
            }
        }
    }

    /** Goes on with other sites. What was found before stays, only the next videos of a site that
     * was turned off or blocked by newly updated tags are not shown any longer. */
    fun changeSites() {
        val selected = PlusSettings.activeShortsSites().toSet()
        val old = synchronized(found) { found.toList() }
        if (old.isEmpty()) return restart()
        val purge = ShortsFeedFlow.purgeFrom(old, position) { video ->
            video.card.apiName !in selected || isStopped(video)
        }
        val videos = purge.kept
        if (purge.removed.isNotEmpty()) {
            synchronized(stoppedVideos) { stoppedVideos.addAll(purge.removed) }
        }
        for (video in players.ready.keys.toList()) {
            if (video !in videos) players.ready.remove(video)?.let { players.retire(it) }
        }
        found = Collections.synchronizedList(ArrayList(videos))
        if (videos.isEmpty()) {
            position = 0
            savedCover = null
            _cover.value = null
            PlusSettings.shortsLast = null
            _items.value = emptyList()
            launchSearch(withLast = false)
            return
        }
        if (position >= videos.size) position = videos.lastIndex
        _items.value = videos
        if (purge.removedCurrent) {
            saveLast(videos[position])
            onPageChanged(position)
        }
        launchSearch(withLast = false)
    }

    /** Videos that went away because of new stop words */
    private val stoppedVideos: MutableSet<ShortVideo> =
        Collections.newSetFromMap(java.util.WeakHashMap<ShortVideo, Boolean>())

    fun wasStopped(video: ShortVideo): Boolean = synchronized(stoppedVideos) { video in stoppedVideos }

    /** The plugins of the shorts group are not filtered by the stop words unless that is turned on
     * for all of them or for this one */
    private fun skipsFilters(apiName: String) =
        !ShortsStopWords.active(apiName) &&
            !ShortsShared.hasActiveTagFilters(apiName) &&
            PluginExtras.isShortsSource(apiName)

    private val graySlotCounter = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()

    private fun feedStopped(site: String, name: String, tags: List<String>, url: String = ""): Boolean {
        if (PluginExtras.isShortsSource(site)) {
            ShortsShared.recordSiteTags(site, tags)
            val profile = ShortsShared.effectiveTagProfileFor(site)
            // Red (blocked) tags (global + per-plugin + stop words): strictly NEVER shown (0%)
            if (ShortsTagEngine.isBlocked(name, tags, profile.blocked, url)) {
                return true
            }
            // Strong priority for pinned (#1, #2, #3...) and selected global/per-plugin tags,
            // ONLY enforced on sites that have per-plugin tags or actually support at least one active global tag
            // (so plugins without a global tag keep working normally!)
            val enforcePriority = profile.hasPluginPriority ||
                (profile.hasGlobalPriority && ShortsShared.siteHasAnyGlobalTag(site))
            if (enforcePriority && (tags.isNotEmpty() || name.isNotBlank())) {
                val score = ShortsTagEngine.scoreMatch(name, tags, profile)
                if (score <= 0) {
                    val slot = graySlotCounter.getOrPut(site) { java.util.concurrent.atomic.AtomicInteger(0) }
                        .incrementAndGet()
                    if (!ShortsTagEngine.shouldAllowNonMatching(slot, profile.hasAnyPinned, tagsRelaxed())) return true
                }
            }
            return ShortsStopWords.isStopped(site, name, tags)
        }
        val profile = ShortsShared.effectiveTagProfileFor(site)
        if (ShortsTagEngine.isBlocked(name, tags, profile.blocked, url)) return true
        // Formerly regular plugins can pick tags too, so their priority counts the same way
        if (profile.hasAnyPriority && (tags.isNotEmpty() || name.isNotBlank())) {
            val score = ShortsTagEngine.scoreMatch(name, tags, profile)
            if (score <= 0) {
                val slot = graySlotCounter.getOrPut(site) { java.util.concurrent.atomic.AtomicInteger(0) }
                    .incrementAndGet()
                if (!ShortsTagEngine.shouldAllowNonMatching(slot, profile.hasAnyPinned, tagsRelaxed())) return true
            }
        }
        return HiddenVideos.isStopped(site, name, tags)
    }

    private fun descriptionStopped(site: String, description: String?, tags: List<String>): Boolean =
        !description.isNullOrBlank() && PluginExtras.isShortsSource(site) &&
            feedStopped(site, description, tags)

    /** Strict blocking (off by default) also checks listed cards of formerly regular sites. */
    private fun checksListedCards(site: String): Boolean =
        PlusSettings.strictTagBlocking || PluginExtras.isShortsSource(site)

    private fun listedStopped(site: String, card: SearchResponse): Boolean {
        val listed = if (PluginExtras.isShortsSource(site)) PluginExtras.shortsInfo(site, card.url) else null
        val tags = (SearchMetaStore[card]?.tags.orEmpty() + listed?.tags.orEmpty()).distinct()
        return feedStopped(site, card.name, tags, card.url) || descriptionStopped(site, listed?.description, tags)
    }

    private fun isStopped(video: ShortVideo): Boolean {
        if (playlist != null) return false
        if (skipsFilters(video.card.apiName)) return false
        val card = video.card
        return listedStopped(card.apiName, card) ||
                feedStopped(video.api.name, video.pageName ?: card.name, video.pageTags, card.url) ||
                descriptionStopped(video.api.name, video.pageDescription, video.pageTags)
    }

    private val stopWordsChanged: () -> Unit = { applyStopWords() }

    init {
        StopWords.listen(stopWordsChanged)
    }

    /** Main thread. The videos that do not fit anymore are left out, the one on screen too. */
    private var appliedStopWords = StopWords.version

    fun applyStopWords() {
        if (playlist != null) return
        val changes = StopWords.version
        if (changes == appliedStopWords) return
        appliedStopWords = changes
        val list = found
        val removed = ArrayList<ShortVideo>()
        var removedCurrent = false
        val all = synchronized(list) {
            val current = position.coerceAtLeast(0)
            val kept = ArrayList<ShortVideo>(list.size)
            for (index in list.indices) {
                val video = list[index]
                if (index >= current && isStopped(video)) {
                    removed += video
                    if (index == current) removedCurrent = true
                } else kept += video
            }
            if (removed.isNotEmpty()) {
                list.clear()
                list.addAll(kept)
            }
            kept.toList()
        }
        val cover = _cover.value
        if (cover != null && (
                listedStopped(cover.card.apiName, cover.card) ||
                feedStopped(cover.card.apiName, cover.card.name, cover.info.tags) ||
                descriptionStopped(cover.card.apiName, cover.info.description, cover.info.tags)
            )
        ) {
            savedCover = null
            _cover.value = null
        }
        if (removed.isEmpty()) return

        synchronized(stoppedVideos) { stoppedVideos.addAll(removed) }
        for (video in removed) players.ready.remove(video)?.let { players.retire(it) }

        if (all.isEmpty()) {
            position = 0
            savedCover = null
            _cover.value = null
            if (removedCurrent) PlusSettings.shortsLast = null
        } else if (position >= all.size) {
            // Nothing comes after it yet
            position = all.lastIndex
        }

        if (removedCurrent && all.isNotEmpty()) {
            saveLast(all[position])
        }
        _items.value = all
        if (removedCurrent && all.isNotEmpty()) onPageChanged(position)
        if (all.isEmpty()) launchSearch(withLast = false) else ensureAhead(position)
    }

    /** The others move up */
    /** A video that never showed a picture is taken out of the feed */
    fun dropUnplayable(video: ShortVideo) {
        if (playlist != null) return
        forgetReserve(video)
        val list = found
        val all = synchronized(list) {
            list.remove(video)
            list.toList()
        }
        if (position >= all.size) position = (all.size - 1).coerceAtLeast(0)
        _items.value = all
        Log.d(PERF_TAG, "dropped unplayable site=" + video.card.apiName + " left=" + all.size)
        if (all.isEmpty()) ensureAhead(0) else ensureAhead(position)
    }

    fun remove(video: ShortVideo) {
        forgetReserve(video)
        WatchedLinks.add(video.card)
        SeenMedia.add(SeenMedia.keyOf(video.card))
        val list = found
        _items.value = synchronized(list) {
            list.remove(video)
            list.toList()
        }
    }

    /** Opened the page of the video that plays now, coming back continues it */
    var openedOwnCard = false
    private var appliedHistory = WatchHistoryLog.changes

    /** Main thread, when the feed is shown again */
    fun applyHistory() {
        if (playlist != null) return
        val changes = WatchHistoryLog.changes
        val before = appliedHistory
        if (changes.cleared != before.cleared) {
            appliedHistory = changes
            historyJob?.cancel()
            savedCover = null
            _cover.value = null
            if (isStarted) restart()
            return
        }
        if (!isStarted) {
            appliedHistory = changes
            return
        }
        appliedHistory = changes
        val deleted = changes.removed != before.removed
        val list = found
        val removed = ArrayList<ShortVideo>()
        var removedCurrent = false
        val all: List<ShortVideo>
        synchronized(list) {
            val current = position.coerceIn(0, maxOf(0, list.lastIndex))
            val kept = ArrayList<ShortVideo>()
            var nextPosition = 0
            for (index in list.indices) {
                val video = list[index]
                val watched = !list[index].isReserveReplay && WatchHistoryLog.isShortWatched(video.card)
                // The video on screen stays, it was shown and is in the history because of that
                val continuing = index == current && !deleted
                // History only excludes videos that have not been shown yet. Videos already
                // passed in this session stay, so the user can always swipe back to them.
                if (index >= current && watched && !continuing) {
                    removed += video
                    if (index == current) removedCurrent = true
                } else kept += video
                if (index < current) nextPosition = kept.size
            }
            if (removed.isNotEmpty()) {
                // Neither earlier videos nor anything after the current video: begin a new feed
                // With earlier videos, go back to the last of them instead
                if (removedCurrent && kept.isEmpty()) {
                    removed += kept
                    kept.clear()
                }
                list.clear()
                list.addAll(kept)
                position = nextPosition.coerceIn(0, maxOf(0, kept.lastIndex))
            }
            all = kept.toList()
        }
        val cover = _cover.value
        if (cover != null && deleted) {
            savedCover = null
            _cover.value = null
        }

        if (all.isEmpty() && (removed.isNotEmpty() || deleted)) {
            historyJob?.cancel()
            restart()
            return
        }

        if (deleted) {
            synchronized(taken) {
                taken.clear()
                for (video in all) taken += WatchedLinks.keysOf(video.card)
            }
            // Begin searching again, so that deleted videos can be found from the first pages
            launchSearch(withLast = false)
        }

        if (removed.isEmpty()) return
        synchronized(stoppedVideos) { stoppedVideos.addAll(removed) }
        for (video in removed) players.ready.remove(video)?.let { players.retire(it) }
        if (removedCurrent) historyJob?.cancel()
        _items.value = all
        if (removedCurrent && isWanted) saveLast(all[position.coerceIn(all.indices)])
        if (removedCurrent) onPageChanged(position)
    }

    /** Videos already checked against the length the player itself reports */
    private val durationChecked: MutableMap<ShortVideo, Long> =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<ShortVideo, Long>())
    private var lastDurationEnforceAt = 0L

    /**
     * The length is often unknown while the list is made, so a video longer than the limit can
     * get into the feed. Once a player knows the real length it is written into the video, and
     * this takes out every video from the one on screen onward that does not fit the limit.
     * The one on screen is only taken out once there is a next one, so the feed never goes empty.
     * @return true if the video on screen was taken out
     */
    fun enforceKnownDurations(): Boolean {
        if (playlist != null) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastDurationEnforceAt < 500L) return false
        lastDurationEnforceAt = now
        val list = found
        val removed = ArrayList<ShortVideo>()
        var removedCurrent = false
        val current = position.coerceAtLeast(0)
        val all = synchronized(list) {
            if (list.isEmpty()) return false
            val kept = ArrayList<ShortVideo>(list.size)
            for (index in list.indices) {
                val video = list[index]
                var drop = false
                if (index >= current && video.durationMs > 0 && durationChecked[video] != video.durationMs) {
                    val site = video.api.name
                    val seconds = (video.durationMs / 1000L).toInt()
                    drop = !ShortsFilter.mayFit(
                        seconds, true, ShortsShared.seconds(site), ShortsShared.minSeconds(site)
                    )
                    if (!drop) durationChecked[video] = video.durationMs
                }
                // Nothing after it yet: it still goes, and the feed shows that it is loading
                // the next ones instead of leaving a video that is too long on screen
                if (drop) {
                    removed += video
                    if (index == current) removedCurrent = true
                } else kept += video
            }
            if (removed.isNotEmpty()) {
                list.clear()
                list.addAll(kept)
            }
            kept.toList()
        }
        if (removed.isEmpty()) return false
        for (video in removed) {
            forgetReserve(video)
            players.ready.remove(video)?.let { players.retire(it) }
        }
        synchronized(stoppedVideos) { stoppedVideos.addAll(removed) }
        Log.d(PERF_TAG, "duration limit removed " + removed.size + " current=" + removedCurrent)
        if (removedCurrent) {
            historyJob?.cancel()
            position = if (all.isEmpty()) 0 else position.coerceIn(all.indices)
            savedCover = null
            _cover.value = null
            PlusSettings.shortsLast = null
        }
        _items.value = all
        if (removedCurrent && all.isNotEmpty()) {
            saveLast(all[position.coerceIn(all.indices)])
            onPageChanged(position)
        }
        ensureAhead(position)
        return removedCurrent
    }

    /** A saved video whose length is known and does not fit the length limits any more */
    private fun savedTooLong(video: ShortVideo): Boolean {
        val seconds = (video.durationMs / 1000L).toInt().takeIf { it > 0 } ?: return false
        val site = video.api.name
        return !ShortsFilter.mayFit(seconds, true, ShortsShared.seconds(site), ShortsShared.minSeconds(site))
    }

    private fun videoFitsSettings(video: ShortVideo): Boolean {
        if (isStopped(video)) return false
        val site = video.api.name
        val enabled = PlusSettings.shortsSites.toSet()
        if (enabled.isNotEmpty() && site !in enabled) return false
        if (ShortsShared.vertical(site) && !video.isVertical) return false
        val seconds = (video.durationMs / 1000L).toInt().takeIf { it > 0 }
        if (seconds != null) {
            val maxLimit = ShortsShared.seconds(site)
            val minLimit = ShortsShared.minSeconds(site)
            if (!ShortsFilter.mayFit(seconds, true, maxLimit, minLimit)) return false
        }
        return true
    }

    /**
     * Re-evaluates the queue after Shorts settings change:
     * - If the current video STILL matches the new settings, keeps it playing seamlessly
     *   with zero spinner/reset and silently re-filters & refills only upcoming videos.
     * - If the current video NO LONGER matches, advances immediately to the next matching
     *   queued video (or cleanly restarts without leaving the stale old thumbnail behind a spinner).
     */
    fun applyOptionsChanged() {
        if (playlist != null) return
        val list = found
        val removed = ArrayList<ShortVideo>()
        var removedCurrent = false
        val current = position.coerceAtLeast(0)
        val all = synchronized(list) {
            if (list.isEmpty()) return@synchronized emptyList<ShortVideo>()
            val kept = ArrayList<ShortVideo>(list.size)
            for (index in list.indices) {
                val video = list[index]
                if (index >= current && !videoFitsSettings(video)) {
                    removed += video
                    if (index == current) removedCurrent = true
                } else {
                    kept += video
                }
            }
            if (removed.isNotEmpty()) {
                list.clear()
                list.addAll(kept)
            }
            kept.toList()
        }

        if (removed.isNotEmpty()) {
            synchronized(stoppedVideos) { stoppedVideos.addAll(removed) }
            for (video in removed) players.ready.remove(video)?.let { players.retire(it) }
        }

        if (!removedCurrent) {
            // Current video still matches: keep playing uninterrupted, update upcoming queue & refill in background
            if (removed.isNotEmpty()) {
                _items.value = all
            }
            launchSearch(withLast = false)
            return
        }

        // Current video no longer matches: never show stale old cover behind a spinner
        historyJob?.cancel()
        savedCover = null
        _cover.value = null
        if (!isWanted) PlusSettings.shortsLast = null

        val nextAvailable = all.getOrNull(current)
        if (nextAvailable != null) {
            position = current
            _items.value = all
            if (isWanted) saveLast(nextAvailable)
            onPageChanged(position)
            launchSearch(withLast = false)
        } else {
            restart(withLast = false)
        }
    }

    fun restart(withLast: Boolean = false) {
        job?.cancel()
        historyJob?.cancel()
        found = Collections.synchronizedList(ArrayList())
        players.release()
        position = 0
        _items.value = emptyList()
        if (!withLast && playlist == null) _cover.value = null
        launchSearch(withLast)
    }

    private fun launchSearch(withLast: Boolean) {
        job?.cancel()
        initialFeedTimedOut = false
        fallbackToAllShorts = false
        if (playlist == null) {
            ShortsDiagnostics.resetRunStats()
            ShortsDiagnostics.log("launchSearch withLast=" + withLast)
        }
        isRelaxed = false
        deduplicator.clear()
        synchronized(taken) {
            taken.clear()
            synchronized(found) {
                found.forEach { v ->
                    taken.addAll(WatchedLinks.keysOf(v.card))
                    deduplicator.markSeen(v.card.apiName, v.card.url, v.card.name, v.link.url)
                }
            }
        }
        _status.value = Status(0, false)
        job = viewModelScope.launch(Dispatchers.IO) {
            try {
                playlist?.let { runPlaylist(it) } ?: run(withLast)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logError(t)
                if (synchronized(found) { found.isEmpty() }) {
                    initialFeedTimedOut = true
                    _status.postValue(Status(_status.value?.checked ?: 0, true))
                }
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

    private val reserve = ShortsReserve<JSONObject>(
        key = { it.optString("site") + "|" + it.optString("url") }
    )
    private val reserveDiskLock = Any()
    @Volatile private var reserveLoaded = false
    @Volatile private var reserveDirty = false
    @Volatile private var lastFreshVideoAt = 0L

    private fun reserveKey(video: ShortVideo): String = video.card.apiName + "|" + video.card.url
    private fun reserveFile(): File? = context?.let { File(it.filesDir, "plus_shorts_reserve.json") }

    private fun loadReserve() {
        synchronized(reserveDiskLock) {
            if (reserveLoaded) return
            try {
                val file = reserveFile()
                if (file != null && file.exists()) {
                    val array = JSONArray(android.util.AtomicFile(file).openRead().use {
                        it.readBytes().toString(Charsets.UTF_8)
                    })
                    val items = (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                    reserve.restore(items)
                }
            } catch (e: Exception) {
                logError(e)
            }
            reserveLoaded = true
        }
    }

    private fun rememberReserve(video: ShortVideo) {
        if (playlist != null || !video.link.audioTracks.isEmpty()) return
        if (HiddenVideos.isHidden(video.card) || WatchHistoryLog.isShortWatched(video.card)) return
        val json = toJson(video).put("time", 0L)
        video.print?.let { json.put("print", it) }
        reserve.put(json)
        reserveDirty = true
    }

    private fun forgetReserve(video: ShortVideo) {
        reserve.remove(reserveKey(video))
        reserveDirty = true
    }

    private fun persistReserve() {
        if (!reserveLoaded || !reserveDirty || PlusSettings.incognito) return
        synchronized(reserveDiskLock) {
            if (!reserveDirty || PlusSettings.incognito) return
            val file = reserveFile() ?: return
            val atomic = android.util.AtomicFile(file)
            var output: java.io.FileOutputStream? = null
            try {
                reserveDirty = false
                output = atomic.startWrite()
                output.write(JSONArray(reserve.snapshot()).toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (e: Exception) {
                if (output != null) atomic.failWrite(output)
                reserveDirty = true
                logError(e)
            }
        }
    }

    private fun clearReserve() {
        synchronized(reserveDiskLock) {
            reserve.clear()
            reserveLoaded = true
            reserveDirty = false
            reserveFile()?.let { android.util.AtomicFile(it).delete() }
        }
    }

    private fun reserveAllowed(video: ShortVideo): Boolean {
        if (!fromSelectedSite(video.card.apiName) || HiddenVideos.isHidden(video.card)) return false
        if (isStopped(video) || video.print?.let { it in ads } == true) return false
        val site = video.card.apiName
        if (ShortsShared.vertical(site) && !isRelaxed && !video.isVertical) return false
        val seconds = (video.durationMs / 1000L).toInt().takeIf { it > 0 }
        if (!ShortsFilter.mayFit(seconds, true, ShortsShared.seconds(site), ShortsShared.minSeconds(site))) return false
        val quality = video.link.quality
        if (quality > 0 && quality != Qualities.Unknown.value) {
            if (quality < ShortsShared.minQuality(site) || quality > ShortsShared.maxQuality(site)) return false
        }
        return true
    }

    private suspend fun fillFromReserve(list: MutableList<ShortVideo>): Int {
        if (playlist != null || list !== found) return 0
        loadReserve()
        val snapshot = synchronized(list) { list.toList() }
        val current = position.coerceIn(0, maxOf(0, snapshot.lastIndex))
        val protectedKeys = snapshot.drop(current).mapTo(HashSet()) { reserveKey(it) }
        val seenKeys = snapshot.mapTo(HashSet()) { reserveKey(it) }
        for (json in reserve.snapshot()) {
            val k = json.optString("site") + "|" + json.optString("url")
            if (k !in seenKeys) {
                val restored = try { fromJson(json) } catch (e: JSONException) { null }
                if (restored != null && !isNew(restored.card)) seenKeys.add(k)
            }
        }
        val candidates = reserve.candidates(protectedKeys, seenKeys)
        var added = 0
        for (json in candidates) {
            currentCoroutineContext().ensureActive()
            if (added >= 3 || list !== found) break
            val video = try {
                fromJson(JSONObject(json.toString()).put("time", 0L))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError(e)
                null
            } ?: continue
            val print = json.optString("print").ifBlank { null }
            if (print != null && print in ads) {
                reserve.consume(json)
                reserveDirty = true
                continue
            }
            if (WatchHistoryLog.isShortWatched(video.card)) {
                reserve.consume(json)
                reserveDirty = true
                continue
            }
            video.positionMs = 0L
            video.isReserveReplay = false
            if (!reserveAllowed(video) || ShortsBadItems.isBad(video.card)) continue
            if (!deduplicator.tryClaimCard(video.card.apiName, video.card.url, video.card.name)) {
                reserve.consume(json)
                reserveDirty = true
                continue
            }
            if (!deduplicator.tryClaimMedia(video.link.url)) {
                reserve.consume(json)
                reserveDirty = true
                continue
            }

            val inserted = synchronized(list) {
                if (list !== found) false
                else {
                    if (list.any { reserveKey(it) == reserveKey(video) }) false
                    else if (!claim(video.card)) false
                    else {
                        list.add(video)
                        true
                    }
                }
            }
            if (inserted) {
                added++
                reserve.consume(json)
                reserveDirty = true
                publish(list)
                if (synchronized(list) { list.size == 1 }) prepareFirst(video)
                else if (isAhead(video)) loadStart(video)
            }
        }
        return added
    }

    private suspend fun run(withLast: Boolean) = coroutineScope {
        val found = found
        val checked = AtomicInteger(0)
        val failures = ConcurrentHashMap<String, Int>()
        val initialLoadStartedAt = android.os.SystemClock.elapsedRealtime()
        launch {
            delay(ShortsFeedFlow.INITIAL_EMPTY_STATE_TIMEOUT_MS)
            val elapsed = android.os.SystemClock.elapsedRealtime() - initialLoadStartedAt
            val hasVideos = synchronized(found) { found.isNotEmpty() }
            Log.d(PERF_TAG, "initial timeout elapsed=" + elapsed + " hasVideos=" + hasVideos)
            if (ShortsFeedFlow.shouldShowInitialEmptyState(elapsed, hasVideos)) {
                initialFeedTimedOut = true
                _status.postValue(Status(checked.get(), true))
            }
        }
        if (withLast) try {
            val saved = findSaved().filterNot { isStopped(it) || savedTooLong(it) || ShortsBadItems.isBad(it.card) }
            val uniqueSaved = saved.filter { v ->
                deduplicator.tryClaimCard(v.card.apiName, v.card.url, v.card.name) &&
                    deduplicator.tryClaimMedia(v.link.url)
            }
            found += uniqueSaved
            if (uniqueSaved.isNotEmpty()) {
                publish(found)
                uniqueSaved.take(2).forEach { prepareFirst(it) }
                launch { refresh(uniqueSaved.drop(1)) }
            }
        } catch (e: JSONException) {
            logError(e)
        }
        val reserveList = found
        launch {
            loadReserve()
            for (video in synchronized(reserveList) { reserveList.toList() }) {
                if (!isStopped(video)) rememberReserve(video)
            }
            val timer = ShortsReserveTimer()
            lastFreshVideoAt = android.os.SystemClock.elapsedRealtime()
            var lastWrite = android.os.SystemClock.elapsedRealtime()
            try {
                while (true) {
                    delay(250L)
                    if (reserveList !== this@ShortsViewModel.found) break
                    val now = android.os.SystemClock.elapsedRealtime()
                    try {
                        if (isOpen) {
                            val listSize = synchronized(reserveList) { reserveList.size }
                            val ahead = listSize - position - 1
                            if (timer.shouldFill(ahead, now, lastFreshVideoAt, isEmpty = listSize == 0)) {
                                fillFromReserve(reserveList)
                                timer.reset()
                            }
                        } else {
                            timer.reset()
                        }
                        if (now - lastWrite >= 3_000L) {
                            lastWrite = now
                            persistReserve()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logError(e)
                    }
                }
            } finally {
                if (reserveDirty) ioSafe { persistReserve() }
            }
        }

        /** The beginning is loaded in the background, so a video comes into the feed as soon as it
         * is known. [ShortsAhead] loads the next ones again while the feed is open, and a site that
         * is too slow for that does not hold the others up. */
        fun prepareStart(video: ShortVideo) {
            fun ahead() = found.size - position - 1
            if (ShortsAhead.isReady(video)) return
            // Paid for by the size, so only the nearest ones are loaded ahead
            if (ahead() >= ShortsAhead.METERED_VIDEOS && PageAhead.isMetered(context ?: return))
                return
            viewModelScope.launch(Dispatchers.IO) {
                // Not while the page moves, everything the phone has is for it then
                while (players.isBusy) delay(100)
                startsLimit.withPermit { if (isAhead(video)) loadStart(video) }
            }
        }

        var finder = Finder()
        val retryQueue = ShortsRetryQueue<Pair<APIRepository, SearchResponse>>()

        fun retryLater(repo: APIRepository, card: SearchResponse) {
            if (playlist != null || this@ShortsViewModel.found !== found) return
            if (!deduplicator.releaseForRetry(card.apiName, card.url, card.name)) return
            val queued = retryQueue.add(
                repo to card, repo.name, System.nanoTime() / 1_000_000L
            )
            // If the queue is full, let the next pass over the source pages find this card again.
            if (!queued) finder.forget(card.url)
        }

        /** @return if the video was added */
        suspend fun add(repo: APIRepository, card: SearchResponse): Boolean {
            while (isEnough()) pauseSearch(300)
            // Everything the phone has is for the page that moves
            while (players.isBusy && found.size - position > 3) delay(100)
            if (!isNew(card)) return false
            if (playlist == null && !deduplicator.tryClaimCard(card.apiName, card.url, card.name)) return false
            if (!isOpen) checksLeft.decrementAndGet()
            if ((failures[repo.name] ?: 0) >= MAX_FAILURES) {
                // Leaves out as many as it had failures, then it is tried again
                if (failures.merge(repo.name, 1) { old, one -> old + one }!! >= 2 * MAX_FAILURES)
                    failures.remove(repo.name)
                // This card was never checked because its site was failing.
                retryLater(repo, card)
                return false
            }
            var isBroken = true
            val resolveStartMs = SystemClock.elapsedRealtime()
            val video = within(CHECK_TIMEOUT_MS) {
                check(repo, card, { isBroken = false }) { ad ->
                    // One of them was already found before it was clear that it is an ad
                    synchronized(found) {
                        for (index in found.lastIndex downTo position + 1) {
                            if (found[index].print == ad) {
                                forgetReserve(found[index])
                                found.removeAt(index)
                            }
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (isBroken) failures.merge(repo.name, 1) { old, one -> old + one }
            else failures.remove(repo.name)
            // A temporary failure or timeout must not permanently remove an unseen video.
            if (video == null && isBroken) retryLater(repo, card)
            // It may have been watched while this one was being loaded
            val mediaUnique = video != null && (playlist != null || deduplicator.tryClaimMedia(video.link.url))
            val isAdded = video != null && mediaUnique && !isStopped(video) &&
                    (playlist != null || !WatchHistoryLog.isShortWatched(card) &&
                            !WatchHistoryLog.isShortWatched(video.card)) && claim(card)
            var actuallyAdded = false
            if (video != null && isAdded) {
                var first = false
                actuallyAdded = synchronized(found) {
                    val duplicate = found.any {
                        reserveKey(it) == reserveKey(video)
                    }
                    if (duplicate || this@ShortsViewModel.found !== found) false
                    else {
                        found += video
                        first = found.size == 1
                        true
                    }
                }
                if (!actuallyAdded) return false
                // The words may have changed while this one was added
                if (isStopped(video)) {
                    synchronized(found) {
                        val iterator = found.iterator()
                        while (iterator.hasNext()) if (iterator.next() === video) iterator.remove()
                    }
                    publish(found)
                    return false
                }
                lastFreshVideoAt = android.os.SystemClock.elapsedRealtime()
                if (playlist == null) diversity.record(PluginExtras.isShortsSource(video.card.apiName))
                rememberReserve(video)
                publish(found)
                if (first) prepareFirst(video)
                prepareStart(video)
                Log.d(
                    PERF_TAG,
                    "resolve ok site=${repo.name} ms=${SystemClock.elapsedRealtime() - resolveStartMs} ahead=${aheadNow()}"
                )
            } else if (isBroken) {
                Log.d(
                    PERF_TAG,
                    "resolve fail site=${repo.name} ms=${SystemClock.elapsedRealtime() - resolveStartMs} ahead=${aheadNow()}"
                )
            }
            if (actuallyAdded) initialFeedTimedOut = false
            _status.postValue(
                Status(checked.incrementAndGet(), initialFeedTimedOut && found.isEmpty())
            )
            return actuallyAdded
        }

        launch {
            var waited = 0L
            while (true) {
                delay(LOOK_MS)
                val ahead = found.size - position - 1
                waited = if (ahead > 0 || !isOpen) 0 else waited + LOOK_MS
                isRelaxed = PlusSettings.shortsMixed &&
                        (waited >= STRICT_MS || isRelaxed && ahead < HUNGRY)
            }
        }
        val categories = PlusSettings.shortsCategories

        // Finder remembers discovered URLs, so retry failed cards directly instead of waiting
        // for their source page to return them. One worker keeps normal searching responsive.
        if (playlist == null) launch {
            while (this@ShortsViewModel.found === found) {
                delay(500L)
                try {
                    if (isEnough() || players.isBusy) continue
                    val retry = retryQueue.take(System.nanoTime() / 1_000_000L) { site ->
                        (failures[site] ?: 0) < MAX_FAILURES
                    } ?: continue
                    val (repo, card) = retry
                    if (this@ShortsViewModel.found !== found) break
                    if (!fromSelectedSite(repo.name) || !fromSelectedSite(card.apiName)) continue
                    if (HiddenVideos.isHidden(card)) continue
                    if (!skipsFilters(card.apiName) && checksListedCards(card.apiName) &&
                        listedStopped(card.apiName, card)) continue
                    if (!isNew(card) || !mayFit(card) || isTooShort(card)) continue
                    add(repo, card)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    logError(t)
                }
            }
        }

        suspend fun findAll(finder: Finder) {
            if (categories.isEmpty()) return findOnSites(finder, ::add)
            val candidates = Channel<Pair<APIRepository, SearchResponse>>(10)
            coroutineScope {
                launch {
                    try {
                        findInCategories(categories, candidates)
                    } finally {
                        candidates.close()
                    }
                }
                repeat(CHECKS_AT_ONCE) {
                    launch { for ((repo, card) in candidates) add(repo, card) }
                }
            }
            if (found.isEmpty()) findOnSites(finder, ::add)
        }

        // Never gives up and never shows anything twice. Every round goes on with the pages after
        // those of the last one.
        var empty = 0
        emptyRounds = 0
        try {
            while (true) {
                failures.clear()
                val size = found.size
                try {
                    findAll(finder)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // One broken round never ends the search
                    logError(t)
                }
                if (found.size > size) {
                    empty = 0
                    emptyRounds = 0
                    pauseSearch(ROUND_MS)
                    continue
                }
                empty++
                emptyRounds = empty
                if (ShortsFeedFlow.shouldFinishInitialLoadWithoutVideos(
                        hasVideos = synchronized(found) { found.isNotEmpty() },
                        emptyRounds = empty,
                    )
                ) {
                    initialFeedTimedOut = true
                    _status.postValue(Status(checked.get(), true))
                }
                if (empty % EMPTY_ROUNDS == 0) finder = Finder()
                // Near the bottom it tries again almost at once instead of resting
                pauseSearch(ShortsFeedFlow.emptyWaitMs(aheadNow(), empty))
            }
        } finally {
            emptyRounds = 0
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
        val sites = context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false, includeShorts = true).orEmpty()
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
        withContext(shortsPluginDispatcher) { repo.loadLinks(data, false, {}) { links += it } }
        val all = synchronized(links) { links.toList() }
            .filter { it !is DrmExtractorLink && !AdFilter.isAdLink(it.url) }
        for (link in all.sortedBy { it.quality }.take(2)) {
            val info = probe(context ?: return, repo.api, link) ?: continue
            info.isVertical?.let { VerticalCounter.add(repo.name, card.url, it) }
            ShortsWords.learnSize(repo.name, said, info.isVertical)
            return
        }
    }

    private fun toRepo(api: MainAPI): APIRepository {
        if (PluginExtras.isShortsSource(api)) {
            PluginExtras.useShortsGenres(
                api,
                ShortsShared.genresFor(api.name, api).filterNot { it.startsWith("tag:") }
            )
        }
        return APIRepository(api)
    }

    private fun resolveFallbackApis(all: List<MainAPI>, archived: Set<String>): List<MainAPI> {
        val nonArchived = all.filter { it.name !in archived }.distinctBy { it.name }
        val nativeShorts = nonArchived.filter { PluginExtras.isShortsSource(it) }
        return nativeShorts.ifEmpty { nonArchived }
    }

    private fun augmentWithNativeShorts(
        sites: List<MainAPI>,
        all: List<MainAPI>,
        archived: Set<String>,
        selected: Set<String>,
    ): List<MainAPI> {
        val distinct = sites.distinctBy { it.name }
        val maxSec = PlusSettings.shortsSeconds
        val nativeInSites = distinct.count { PluginExtras.isShortsSource(it) }
        // When user has a short duration limit (<= 3 min) and selected mostly long-form sites,
        // include all enabled non-archived native Shorts providers in parallel right away so the
        // first clip loads in seconds instead of churning long-form pages.
        if (selected.isNotEmpty() && maxSec in 1..180 && nativeInSites < 6) {
            val nativeAll = all.filter { it.name !in archived && PluginExtras.isShortsSource(it) }
            if (nativeAll.size > nativeInSites) {
                fallbackToAllShorts = true
                ShortsDiagnostics.fallbackActive = true
                ShortsDiagnostics.fallbackReason = "лимит " + maxSec + "с: добавлены Shorts-источники (" + nativeAll.size + ")"
                return (nativeAll + distinct).distinctBy { it.name }
            }
        }
        return distinct
    }

    private suspend fun findSites(): List<APIRepository> {
        // Plugins load concurrently; do not wait for PluginManager.loadedOnlinePlugins (which
        // waits on remote repo update checks for 10-15s). Start as soon as native Shorts are
        // loaded or ~1.2s elapsed; findOnSites() dynamically adds remaining plugins as they load.
        var previousCount = -1
        var stable = 0
        repeat(20) { attempt ->
            val all = context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false, includeShorts = true).orEmpty()
            val selected = PlusSettings.shortsSites.toSet()
            val archived = PlusSettings.archivedFeedSites
            val active = ShortsSourceSelection.resolve(
                all.map { it.name }, selected, archived
            ).toSet()
            val sites = all.filter { it.name in active }
            stable = if (all.size == previousCount) stable + 1 else 0
            previousCount = all.size
            val requiredSelected = selected.filterNot { it in archived }
            val hasAnyNative = all.any { it.name !in archived && PluginExtras.isShortsSource(it) }
            val hasSelectedNative = sites.any { PluginExtras.isShortsSource(it) }
            val ready = sites.isNotEmpty() && (
                (hasSelectedNative && (attempt >= 2 || stable >= 1)) ||
                (hasAnyNative && attempt >= 3) ||
                attempt >= 5 ||
                stable >= 3
            )
            if (ready) {
                val chosen = augmentWithNativeShorts(sites, all, archived, selected)
                return chosen.map { toRepo(it) }
            }
            if (sites.isEmpty() && (attempt >= 6 || stable >= 4)) {
                if (requiredSelected.isNotEmpty() && all.isNotEmpty()) {
                    val fb = resolveFallbackApis(all, archived)
                    if (fb.isNotEmpty()) {
                        fallbackToAllShorts = true
                        ShortsDiagnostics.fallbackActive = true
                        ShortsDiagnostics.fallbackReason = "выбранные сайты не найдены -> все Shorts (" + fb.size + ")"
                        ShortsDiagnostics.log("fallback: selected matched 0 apis -> using " + fb.size + " providers")
                        return fb.map { toRepo(it) }
                    }
                }
                if (all.isNotEmpty() && stable >= 4) return emptyList()
            }
            delay(300)
        }
        val all = context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false, includeShorts = true).orEmpty()
        val archived = PlusSettings.archivedFeedSites
        val active = ShortsSourceSelection.resolve(all.map { it.name }, PlusSettings.shortsSites, archived).toSet()
        val sites = all.filter { it.name in active }
        if (sites.isNotEmpty()) return sites.distinctBy { it.name }.map { toRepo(it) }
        val fb = resolveFallbackApis(all, archived)
        if (fb.isNotEmpty()) {
            fallbackToAllShorts = true
            ShortsDiagnostics.fallbackActive = true
            ShortsDiagnostics.fallbackReason = "таймаут ожидания сайтов -> все Shorts (" + fb.size + ")"
            ShortsDiagnostics.log("fallback after wait -> using " + fb.size + " providers")
            return fb.map { toRepo(it) }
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
    private val shapeLimit = Semaphore(2)

    /** Bound concurrent ExoPlayer MetadataRetriever instances so heap never spikes. */
    private val probeLimit = Semaphore(2)

    @Volatile
    private var lastHeapGuardLogMs = 0L

    internal fun heapUsageRatio(): Double {
        val rt = Runtime.getRuntime()
        val max = rt.maxMemory().coerceAtLeast(1L)
        val used = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        return used.toDouble() / max.toDouble()
    }

    private fun isHeapHigh(): Boolean {
        val ratio = heapUsageRatio()
        if (ratio > HEAP_GUARD_RATIO) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastHeapGuardLogMs >= 5_000L) {
                lastHeapGuardLogMs = now
                ShortsDiagnostics.log("memory guard: heap=" + (ratio * 100).toInt() + "% pausing prefetch")
            }
            return true
        }
        return false
    }

    /** Score at most [BY_SHAPE_CAP] posters within [BY_SHAPE_BUDGET_MS] so loadMore never stalls or times out. */
    private suspend fun byShape(cards: List<SearchResponse>): List<SearchResponse> {
        val shuffled = cards.shuffled()
        val head = shuffled.take(BY_SHAPE_CAP)
        val tail = shuffled.drop(BY_SHAPE_CAP)
        val rankedHead = withTimeoutOrNull(BY_SHAPE_BUDGET_MS) {
            marked(head).sortedByDescending { it.second }.map { it.first }
        } ?: head
        return rankedHead + tail
    }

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
            withContext(shortsPluginDispatcher + CoroutineName(PLAIN_PAGE)) {
                withTimeout(PAGE_TIMEOUT_MS) { repo.api.load(repo.api.fixUrl(url)) }
            }
        }
        if (result is Resource.Failure) {
            ShortsDiagnostics.recordErrorText(repo.name, result.errorString)
        }
        return (result as? Resource.Success)?.value?.also {
            APIRepository.rememberPlain(repo.api, url, it)
        }
    }

    /** Every worker takes any site and looks for one video there, then it goes on with another
     * site. So nobody waits for a site that is slow or has nothing. */
    private suspend fun findOnSites(
        finder: Finder, add: suspend (APIRepository, SearchResponse) -> Boolean
    ) = coroutineScope {
        val sites = findSites()
        ShortsDiagnostics.captureStartSnapshot(context, sites.map { it.name })
        ShortsDiagnostics.log("providers ready count=" + sites.size + " names=" + sites.joinToString { it.name })
        pluginsSettled = true
        dropGonePlugins(found)
        diversity.clear()
        val pool = SitePool(
            sites = sites.map { it.name },
            now = System::currentTimeMillis,
            isFast = { PluginExtras.isShortsSource(it) || sourceScorer.isFastByLatency(it) },
            recycle = true,
            speedWeight = { sourceScorer.speedMultiplier(it, System.currentTimeMillis()) },
        ) { name ->
            if (!PlusSettings.shortsVertical) null
            else VerticalCounter.of(name)?.takeIf { it.checked >= TRIES }
                ?.let { it.vertical.toDouble() / it.checked }
        }
        val feeds = ConcurrentHashMap<String, SiteFeed>()
        for (site in sites) feeds[site.name] = finder.feedOf(site)
        // Dynamically pick up plugins that finish loading after search starts, and auto-fallback
        // to all enabled Shorts providers if explicit selection yields 0 videos after 8s.
        val startedSearchAt = android.os.SystemClock.elapsedRealtime()
        launch {
            while (!pool.isDone) {
                delay(1_500L)
                val all = context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false, includeShorts = true).orEmpty()
                val archived = PlusSettings.archivedFeedSites
                val selected = PlusSettings.shortsSites.toSet()
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedSearchAt
                val needFallback = !fallbackToAllShorts &&
                    selected.isNotEmpty() &&
                    elapsed >= 8_000L &&
                    synchronized(found) { found.isEmpty() }
                if (needFallback) {
                    val fb = resolveFallbackApis(all, archived)
                    if (fb.isNotEmpty()) {
                        fallbackToAllShorts = true
                        ShortsDiagnostics.fallbackActive = true
                        ShortsDiagnostics.fallbackReason = "выбранные сайты не дали видео -> все Shorts (" + fb.size + ")"
                        val addedNames = ArrayList<String>()
                        for (api in fb) {
                            if (!feeds.containsKey(api.name)) {
                                feeds[api.name] = finder.feedOf(toRepo(api))
                                addedNames += api.name
                            }
                        }
                        if (addedNames.isNotEmpty()) {
                            pool.addSites(addedNames)
                            ShortsDiagnostics.log("fallback added " + addedNames.size + " providers: " + addedNames.joinToString())
                        }
                    }
                } else {
                    val allowed = if (fallbackToAllShorts) {
                        resolveFallbackApis(all, archived)
                    } else {
                        val active = ShortsSourceSelection.resolve(all.map { it.name }, selected, archived).toSet()
                        all.filter { it.name in active }
                    }
                    val newlyLoaded = ArrayList<String>()
                    for (api in allowed.distinctBy { it.name }) {
                        if (!feeds.containsKey(api.name)) {
                            feeds[api.name] = finder.feedOf(toRepo(api))
                            newlyLoaded += api.name
                        }
                    }
                    if (newlyLoaded.isNotEmpty()) {
                        pool.addSites(newlyLoaded)
                        ShortsDiagnostics.log("late plugins added count=" + newlyLoaded.size + " names=" + newlyLoaded.joinToString())
                    }
                }
            }
        }
        repeat(WORKERS) { worker ->
            launch {
                while (!pool.isDone) {
                    val ahead = aheadNow()
                    val allowedWorkers = ShortsFeedFlow.activeWorkers(
                        ahead = ahead,
                        isOpen = isOpen,
                        baseWorkers = BASE_WORKERS,
                        calmWorkers = CALM_WORKERS,
                        boostWorkers = WORKERS,
                    )
                    val isCalm = worker >= allowedWorkers
                    // The list of the sites is open, which needs the connection for itself
                    val isCounting = counting?.isActive == true && found.size - position > 1
                    if (isHeapHigh()) {
                        delay(1_000L)
                        continue
                    }
                    if (isEnough() || isCalm || isCounting) {
                        delay(if (ahead <= ShortsFeedFlow.BOOST_WORKERS_AHEAD) 120 else 300)
                        continue
                    }
                    val dedicated = ShortsFeedFlow.isDedicatedFastWorker(worker)
                    val isBoostSlot = worker >= BASE_WORKERS
                    // Fast Shorts plugins are preferred only while they are not already most of the
                    // recent videos, so regular sites keep showing up in the feed.
                    val dominated = diversity.nativeDominates()
                    val name = pool.take(
                        preferFast = ShortsDiversity.allowFastPreference(
                            dedicated || isBoostSlot || ShortsFeedFlow.preferFastSources(ahead), dominated
                        ),
                        fastOnly = ShortsDiversity.allowFastPreference(dedicated, dominated),
                    )
                    if (name == null) {
                        delay(150)
                        continue
                    }
                    var answer = SitePool.Answer.BROKEN
                    val startedAt = android.os.SystemClock.elapsedRealtime()
                    try {
                        val feed = feeds[name]
                        val timed = if (feed != null) {
                            withTimeoutOrNull(SITE_TURN_TIMEOUT_MS) { feed.findOne(add) }
                        } else null
                        if (timed == null) {
                            ShortsDiagnostics.recordErrorText(name, "site-timeout-12s")
                            answer = SitePool.Answer.BROKEN
                        } else {
                            answer = timed
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        ShortsDiagnostics.recordError(name, t)
                        logError(t)
                    } finally {
                        val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                        val st = ShortsDiagnostics.stats(name)
                        st.attempts.incrementAndGet()
                        when (answer) {
                            SitePool.Answer.FOUND -> {
                                st.found.incrementAndGet()
                                sourceScorer.recordSuccess(name, elapsed)
                            }
                            SitePool.Answer.NOTHING -> st.nothing.incrementAndGet()
                            SitePool.Answer.BROKEN -> {
                                st.broken.incrementAndGet()
                                sourceScorer.recordFailure(name, elapsed)
                            }
                            SitePool.Answer.DONE -> st.done.incrementAndGet()
                        }
                        pool.give(name, answer)
                        ShortsDiagnostics.log(
                            "site " + name + " " + answer + " ms=" + elapsed +
                                " feed=" + synchronized(found) { found.size } + " pos=" + position
                        )
                    }
                }
            }
        }
    }

    /** Remembers for all sites which pages were looked at */
    private inner class Finder {
        private val seen = Collections.synchronizedSet(HashSet<String>())
        private val feeds = ConcurrentHashMap<String, SiteFeed>()

        fun feedOf(repo: APIRepository) = feeds.getOrPut(repo.name) { SiteFeed(repo, seen) }

        fun forget(url: String) {
            seen.remove(url)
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
            var recycled = false
            var lastPage = PAGES
            var startPage = 1
            val key = query ?: "#$section"

            val score get() = ShortsWords.score(ShortsWords.of(repo.name, key), expected)

            fun add(isFound: Boolean, checked: Int = 1) =
                ShortsWords.add(repo.name, key, isFound, checked)
        }

        private fun buildSources(): ArrayList<Source> = ArrayList<Source>().apply {
            if (repo.api.hasMainPage) {
                val names = repo.api.mainPage.map { it.name }
                ShortsWords.feedSections(names).mapTo(this) {
                    val tagScore = ShortsShared.tagScoreFor(repo.name, names[it], emptyList())
                    Source(
                        null, it,
                        when {
                            tagScore >= 800 -> 0.96
                            tagScore >= 250 -> 0.86
                            tagScore > 0 -> 0.68
                            ShortsWords.isPopular(names[it]) -> 0.4
                            it == 0 -> 0.1
                            else -> 0.15
                        }
                    )
                }
            }
            for ((tagQuery, weight) in ShortsShared.preferredSearchQueriesFor(repo.name, repo.api)) {
                add(Source(tagQuery, 0, weight))
            }
            ShortsWords.of(repo.api.lang).mapIndexedTo(this) { index, word ->
                Source(word, 0, if (index < 2) 0.4 else 0.3)
            }
        }

        private val sources = buildSources()
        private val pageCycle = ShortsPageCycle(PAGES)
        private var cycleExhausted = false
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
            when (result) {
                is Resource.Success -> {
                    failures = 0
                    val count = result.value.items.size
                    if (count > 0) ShortsDiagnostics.stats(repo.name).cardsLoaded.addAndGet(count)
                }
                is Resource.Failure -> {
                    failures++
                    ShortsDiagnostics.recordErrorText(repo.name, result.errorString)
                }
                else -> {
                    failures++
                    if (result == null) ShortsDiagnostics.recordErrorText(repo.name, "timeout")
                }
            }
            return (result as? Resource.Success)?.value?.takeIf { it.items.isNotEmpty() }
        }

        /** @return false if there is nothing more */
        private suspend fun loadMore(): Boolean {
            var cyclesThisCall = 0
            var pagesFetched = 0
            cycleExhausted = false
            while (cards.isEmpty()) {
                currentCoroutineContext().ensureActive()
                if (pagesFetched >= MAX_LOAD_MORE_PAGES) return false
                if (pagesFetched > 0) delay(150L)
                pagesFetched++
                if (sources.isEmpty()) {
                    // Restart every category at the beginning, indefinitely, but yield to other sites
                    // after a complete cycle that contains no unseen videos.
                    if (cyclesThisCall >= 1) {
                        cycleExhausted = true
                        return false
                    }
                    val rebuilt = buildSources()
                    if (rebuilt.isEmpty()) return false
                    cyclesThisCall++
                    pageCycle.nextCycle()
                    rebuilt.forEach {
                        it.recycled = true
                        it.page = pageCycle.start(it.key)
                        it.startPage = it.page
                        it.lastPage = it.page + PAGES - 1
                    }
                    sources.addAll(rebuilt)
                }
                val best = sources.maxByOrNull {
                    // The good ones come more often, but not always the same one first
                    it.score * (0.6 + 0.4 * Math.random())
                } ?: return false
                source = best
                var list: SearchResponseList? = null
                if (best.page == 1) {
                    val random = if (best.recycled) 1 else (1..RANDOM_SEARCH_PAGES).random()
                    if (random > 1) list = load(best, random)
                    // Does not answer at all, so the next one is not better
                    if (failures > 1) return false
                    // Not all of them have this many pages
                    best.first = if (list == null) 1 else random
                }
                if (list == null) {
                    val targetPage = CustomHome.pageOf(best.page, best.first)
                    val srcKey = best.query ?: "#${best.section}"
                    if (playlist == null && !pageCycle.claim(srcKey, targetPage)) {
                        if (++best.page > best.lastPage) {
                            pageCycle.finish(best.key, best.page, best.lastPage, hasNext = true)
                            sources -= best
                        }
                        continue
                    }
                    list = load(best, targetPage)
                }
                if (failures > 1) return false
                // Not asked first the next time
                if (list == null && failures == 0 && best.page == 1) best.add(false, EMPTY_WORD)
                // No answer, which says nothing about this word
                if (list == null && failures > 0) continue
                val hasNext = list != null && (list.hasNext || best.page < best.first)
                if (!hasNext || ++best.page > best.lastPage) {
                    pageCycle.finish(best.key, best.page, best.lastPage, hasNext, startedAt = best.startPage)
                    sources -= best
                }
                val new = usable(list?.items.orEmpty(), seen)
                // Skip blocking poster shape checks when the feed is starving so clips flow immediately.
                val shaped = if (
                    !PlusSettings.shortsVertical ||
                    PluginExtras.isShortsSource(repo.name) ||
                    aheadNow() <= ShortsFeedFlow.STARVING_AHEAD ||
                    heapUsageRatio() > 0.65
                ) new.shuffled()
                else byShape(new)
                cards += ShortsTagEngine.rankItemsByTagScore(shaped) { card ->
                    ShortsShared.cardTagScore(repo.name, card)
                }
            }
            return true
        }

        suspend fun findOne(
            add: suspend (APIRepository, SearchResponse) -> Boolean
        ): SitePool.Answer {
            // Another chance after a rest
            failures = 0
            // Drop any prefetched cards that became blocked while buffered
            if (!skipsFilters(repo.name) && checksListedCards(repo.name) && cards.isNotEmpty()) {
                val iter = cards.iterator()
                while (iter.hasNext()) {
                    if (listedStopped(repo.name, iter.next())) iter.remove()
                }
            }
            val isNative = PluginExtras.isShortsSource(repo.name)
            val starvingSlow = ShortsFeedFlow.preferFastSources(aheadNow()) && !isNative
            val maxTries = when {
                starvingSlow -> 1
                aheadNow() <= 0 -> 2
                else -> TRIES
            }
            val deadline = System.currentTimeMillis() + if (starvingSlow) ShortsFeedFlow.SOURCE_TIMEOUT_MS else ShortsFeedFlow.SOURCE_TIMEOUT_MS * 2
            repeat(maxTries) {
                if (System.currentTimeMillis() >= deadline) return SitePool.Answer.NOTHING
                val loaded = within(ShortsFeedFlow.SOURCE_TIMEOUT_MS) { loadMore() }
                if (loaded == null) return SitePool.Answer.BROKEN
                if (!loaded) {
                    return if (cycleExhausted || sources.isEmpty()) SitePool.Answer.DONE else SitePool.Answer.BROKEN
                }
                val batchSize = ShortsFeedFlow.parallelCardChecks(
                    isNative = PluginExtras.isShortsSource(repo.name),
                    isLowRam = isLowRamDevice(),
                )
                if (isOpen && batchSize > 1) {
                    val batch = ArrayList<SearchResponse>(batchSize)
                    while (cards.isNotEmpty() && batch.size < batchSize) {
                        val candidate = cards.removeFirst()
                        if (!skipsFilters(repo.name) && checksListedCards(repo.name) &&
                            listedStopped(repo.name, candidate)) continue
                        batch.add(candidate)
                    }
                    val batchSource = source
                    val added = AtomicInteger(0)
                    coroutineScope {
                        for (candidate in batch) {
                            launch {
                                val ok = add(repo, candidate)
                                batchSource?.add(ok)
                                if (ok) added.incrementAndGet()
                            }
                        }
                    }
                    if (added.get() > 0) return SitePool.Answer.FOUND
                    return@repeat
                }
                val card = cards.removeFirst()
                if (!skipsFilters(repo.name) && checksListedCards(repo.name) && listedStopped(repo.name, card)) return@repeat
                val isFound = add(repo, card)
                source?.add(isFound)
                if (isFound) return SitePool.Answer.FOUND
            }
            return SitePool.Answer.NOTHING
        }
    }

    private fun usable(
        list: List<SearchResponse>, seen: MutableSet<String>
    ): List<SearchResponse> = FeedPick.withoutRepeats(
        AdFilter.dropAds(list.filterNot { HiddenVideos.isHidden(it) }).filter { card ->
            if (skipsFilters(card.apiName)) {
                return@filter card.type != TvType.Live && card.type != TvType.Torrent &&
                        seen.add(card.url) && isNew(card) && mayFit(card) && !isTooShort(card)
            }
            card.type != TvType.Live && card.type != TvType.Torrent &&
                    !(checksListedCards(card.apiName) && listedStopped(card.apiName, card)) &&
                    seen.add(card.url) &&
                    isNew(card) && mayFit(card) && !isTooShort(card)
        }
    )

    private fun isTooShort(card: SearchResponse): Boolean {
        val meta = SearchMetaStore[card]
        return FeedPick.isTooShort(meta?.durationSeconds, meta?.exact == true)
    }

    private fun mayFit(card: SearchResponse): Boolean {
        val meta = SearchMetaStore[card]
        val ok = ShortsFilter.mayFit(
            meta?.durationSeconds, meta?.exact == true, ShortsShared.seconds(card.apiName), ShortsShared.minSeconds(card.apiName)
        )
        if (!ok) ShortsDiagnostics.stats(card.apiName).filteredDuration.incrementAndGet()
        return ok
    }

    private suspend fun sendAll(
        lists: List<List<SearchResponse>>, seen: MutableSet<String>,
        out: SendChannel<Pair<APIRepository, SearchResponse>>, repoOf: (String) -> APIRepository?
    ) {
        for (card in SearchFilterEngine.interleave(
            lists.map { usable(it, seen) }
        )) {
            val repo = repoOf(card.apiName) ?: continue
            out.send(repo to card)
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
                withContext(shortsPluginDispatcher) {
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
        val limit = if (isLiked) 0 else ShortsShared.seconds(repo.name)
        // The length is often only known a moment after the search result
        if (!isLiked && !mayFit(card)) {
            onAnswer()
            return null
        }
        val diag = ShortsDiagnostics.stats(repo.name)
        if (!isLiked && ShortsBadItems.isBad(card)) {
            diag.filteredBad.incrementAndGet()
            onAnswer()
            return null
        }
        val cleaner = com.lagradost.cloudstream3.utils.HtmlTextCleaner
        if (!isLiked && (cleaner.isJunkTitle(card.name) || junkXnxxUrl(card.url))) {
            diag.filteredStopWords.incrementAndGet()
            onAnswer()
            return null
        }
        if (!isLiked && !skipsFilters(repo.name) && checksListedCards(repo.name) && listedStopped(repo.name, card)) {
            onAnswer()
            return null
        }
        val page = loadPage(repo, card.url) ?: return null
        // The plugin leaves the name empty for a video hidden by its category filter
        if (!isLiked && page.name.isBlank()) {
            onAnswer()
            return null
        }
        if (!isLiked && cleaner.isJunkTitle(page.name)) {
            onAnswer()
            return null
        }
        val shortsInfo = if (PluginExtras.isShortsSource(repo.name)) {
            PluginExtras.ShortsInfo(
                (SearchMetaStore[card]?.tags.orEmpty() + page.tags.orEmpty()).distinct(),
                page.plot?.trim()?.ifBlank { null },
                page.actors?.map { it.actor.name.trim() }?.filter { it.isNotEmpty() }
                    ?.distinct()?.take(4)?.joinToString(", ")?.ifBlank { null },
            ).merge(PluginExtras.shortsInfo(repo.api, card.url))
        } else null
        val pageTags = shortsInfo?.tags ?: page.tags.orEmpty().toList()
        if (!isLiked && !skipsFilters(repo.name) &&
            (feedStopped(repo.name, page.name, pageTags, card.url) ||
                checksListedCards(repo.name) &&
                feedStopped(repo.name, card.name, pageTags, card.url) ||
                descriptionStopped(repo.name, shortsInfo?.description, pageTags))
        ) {
            onAnswer()
            return null
        }
        val length = page.duration?.takeIf { it > 0 }?.times(60)
        if (!ShortsFilter.mayFit(length, false, limit)) {
            diag.filteredDuration.incrementAndGet()
            onAnswer()
            return null
        }
        val said = PluginExtras.isVertical(repo.api, card.url)
        if (!isLiked && ShortsShared.vertical(repo.name) && !isRelaxed && said == false &&
            ShortsWords.isTrusted(repo.name)
        ) {
            diag.filteredVertical.incrementAndGet()
            onAnswer()
            VerticalCounter.add(repo.name, card.url, false)
            return null
        }
        val links = Collections.synchronizedList(ArrayList<ExtractorLink>())
        val minQuality = ShortsShared.minQuality(repo.name)
        val maxQuality = ShortsShared.maxQuality(repo.name)
        val data = dataOf(page) ?: return null
        withTimeoutOrNull(ShortsFeedFlow.SOURCE_TIMEOUT_MS) {
            withContext(shortsPluginDispatcher) { repo.loadLinks(data, false, {}) { links += it } }
        }
        val meta = SearchMetaStore[card]?.takeIf { it.durationSeconds != null }

        val sorted = ShortsFilter.sortLinks(
            synchronized(links) { links.toList() }, minQuality, maxQuality
        )
            .filter { it !is DrmExtractorLink && !AdFilter.isAdLink(it.url) }
        sorted.map { it.quality }.filter { it > 0 && it != Qualities.Unknown.value }.maxOrNull()
            ?.let {
                PageLinks.remember(card.url, it)
                PageLinks.remember(page.url, it)
            }
        if (!isLiked) {
            val direct = sorted.firstOrNull {
                it.type == ExtractorLinkType.VIDEO &&
                    it.url.substringBefore('#').substringBefore('?').endsWith(".mp4", ignoreCase = true)
            }
            if (direct != null) {
                val exact = meta?.exact == true
                val duration = meta?.durationSeconds ?: length
                if (ShortsFeedFlow.canSkipNativeProbe(
                        native = PluginExtras.isShortsSource(repo.name),
                        directMp4 = true,
                        duration = duration,
                        exactDuration = exact,
                        maxSeconds = limit,
                        minSeconds = ShortsShared.minSeconds(repo.name),
                        requireVertical = ShortsShared.vertical(repo.name) && !isRelaxed,
                        vertical = said,
                        quality = direct.quality,
                        unknownQuality = Qualities.Unknown.value,
                        minQuality = minQuality,
                        maxQuality = maxQuality,
                    )
                ) {
                    onAnswer()
                    val identified = said ?: true
                    return ShortVideo(
                        card, repo.api, direct, identified, null,
                        sorted.dropWhile { it !== direct }.drop(1).take(3),
                        introOf(repo.name, PluginExtras.introOf(repo.api, card.url), duration)
                    ).also {
                        it.pageName = page.name
                        it.pageTags = pageTags
                        it.pageDescription = shortsInfo?.description
                        it.pageAuthor = shortsInfo?.author
                        if (duration != null) it.durationMs = duration * 1000L
                    }
                }
            }
        }

        if (sorted.isEmpty()) {
            diag.filteredNoLinks.incrementAndGet()
            return null
        }
        var probedAny = false
        val isNative = PluginExtras.isShortsSource(repo.name)
        for (link in sorted.take(PROBE_LINKS)) {
            val info = probe(context ?: return null, repo.api, link) ?: continue
            probedAny = true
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
            val minLimit = if (isLiked) 0 else ShortsShared.minSeconds(repo.name)
            // Unknown duration (null) passes ShortsFilter.mayFit and is enforced once ExoPlayer loads it.
            if (!ShortsFilter.mayFit(info.seconds, true, limit, minLimit)) {
                diag.filteredDuration.incrementAndGet()
                return null
            }
            val verticalOk = info.isVertical == true || (info.isVertical == null && (isNative || said == true))
            if (!isLiked && ShortsShared.vertical(repo.name) && !isRelaxed && !verticalOk) {
                diag.filteredVertical.incrementAndGet()
                return null
            }
            if (info.quality in 1 until minQuality) continue
            // Only when every known track is better than the limit; unknown quality stays
            if (!isLiked && info.lowestQuality in 1..Int.MAX_VALUE && info.lowestQuality > maxQuality) continue
            return ShortVideo(
                card, repo.api, link, verticalOk, print,
                sorted.dropWhile { it !== link }.drop(1).take(3),
                introOf(repo.name, PluginExtras.introOf(repo.api, card.url), info.seconds)
            ).also {
                it.pageName = page.name
                it.pageTags = pageTags
                it.pageDescription = shortsInfo?.description
                it.pageAuthor = shortsInfo?.author
                if (info.seconds != null) it.durationMs = info.seconds * 1000L
            }
        }
        // If MetadataRetriever timed out or failed on every link, never drop a playable native
        // Shorts clip (or non-vertical-restricted clip): play it with unknown duration and let
        // enforceKnownDurations() enforce the limit once ExoPlayer reports the real duration.
        if (!probedAny) {
            diag.filteredProbeFail.incrementAndGet()
            if (isLiked || isNative || !ShortsShared.vertical(repo.name) || isRelaxed || said == true) {
                onAnswer()
                val fallbackLink = sorted.first()
                ShortsDiagnostics.log("probe-fallback site=" + repo.name + " native=" + isNative)
                return ShortVideo(
                    card, repo.api, fallbackLink, said ?: isNative, null,
                    sorted.drop(1).take(3),
                    introOf(repo.name, PluginExtras.introOf(repo.api, card.url), meta?.durationSeconds ?: length)
                ).also {
                    it.pageName = page.name
                    it.pageTags = pageTags
                    it.pageDescription = shortsInfo?.description
                    it.pageAuthor = shortsInfo?.author
                }
            }
        }
        return null
    }

    /** @param quality Of the best track, 0 if it is not known */
    private class Info(
        val seconds: Int?, val isVertical: Boolean?, val print: String?, val quality: Int,
        /** Of the lowest track, 0 if it is not known */
        val lowestQuality: Int = 0
    )

    /** Only reads the beginning of the video, no site tells if it is vertical */
    private suspend fun probe(context: Context, api: MainAPI, link: ExtractorLink): Info? = probeLimit.withPermit { try {
        MetadataRetriever.Builder(context, mediaOf(link))
            .setMediaSourceFactory(sourceOf(api, link)).build().use { retriever ->
                val (groups, duration) = runInterruptible {
                    // Start both futures together and share a tight 2.5s budget instead of 5s + 5s sequentially.
                    val deadline = SystemClock.elapsedRealtime() + PROBE_TIMEOUT_MS
                    val groupsFuture = retriever.retrieveTrackGroups()
                    val durationFuture = retriever.retrieveDurationUs()
                    val g = groupsFuture.get(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    val left = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(150L)
                    val d = durationFuture.get(left, TimeUnit.MILLISECONDS)
                    g to d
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
                    formats.maxOfOrNull { minOf(it.width, it.height) } ?: 0,
                    formats.minOfOrNull { minOf(it.width, it.height) } ?: 0
                )
            }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        logError(t)
        null
    } }
}
