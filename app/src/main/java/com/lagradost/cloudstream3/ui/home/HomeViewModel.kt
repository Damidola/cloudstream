package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.ui.search.siteTitle
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.APIRepository.Companion.noneApi
import com.lagradost.cloudstream3.ui.APIRepository.Companion.randomApi
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_FOCUSED
import com.lagradost.cloudstream3.ui.search.PluginSearchSettings
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.search.SourceOrder
import com.lagradost.cloudstream3.ui.search.SearchHelper
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.search.MissingLengths
import com.lagradost.cloudstream3.utils.ImageLoader.preloadImage
import com.lagradost.cloudstream3.utils.AppContextUtils.addProgramsToContinueWatching
import com.lagradost.cloudstream3.utils.AppContextUtils.filterHomePageListByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.filterSearchResultByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.isNetworkAvailable
import com.lagradost.cloudstream3.utils.AppContextUtils.loadResult
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE_BACKUP
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.DataStoreHelper.deleteAllResumeStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllResumeStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllWatchStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getCurrentAccount
import com.lagradost.cloudstream3.utils.DataStoreHelper.getLastWatched
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.withTimeoutOrNull

/** Sites that do not answer take a while, so do not go through all of them */
private const val MAX_HOME_ATTEMPTS = 6

/** Rows that load before all others, more are not on screen */
private const val FIRST_ROWS = 4
private const val FIRST_ROWS_MS = 2_500L

/** So many videos of a row are on screen */
const val START_VIDEOS = 4

/** Pages of a site that are read until a row has its first videos */
private const val START_PAGES = 4
private const val RETRY_MS = 8_000L
private const val POSTERS_MS = 900L

/** All rows change in the same moment. Mostly they are ready long before that, otherwise it waits
 * so long for them, and for the first ones a bit longer if nothing is on screen until then. */
private const val REFRESH_MS = 650L
private const val COVERED_FIRST_MS = 2_500L
private const val REFRESH_COVERS_MS = 450L
private const val REFRESH_HERO_WARM_MS = 450L
private const val COVERED_MS = 10_000L

/** The next reload is prepared so long after this one */
private const val NEXT_MS = 1_000L
private const val NEXT_COVERS_MS = 6_000L
private const val NEXT_COVER_ROWS = 6

/** Every row has at least this many without scrolling */
const val READY_VIDEOS = START_VIDEOS + 10
private const val MORE_MS = 700L

class HomeViewModel : ViewModel() {
    companion object {
        suspend fun getResumeWatching(): List<DataStoreHelper.ResumeWatchingResult>? {
            val resumeWatching = withContext(Dispatchers.IO) {
                getAllResumeStateIds()?.mapNotNull { id ->
                    getLastWatched(id)
                }?.sortedBy { -it.updateTime }
            }
            val resumeWatchingResult = withContext(Dispatchers.IO) {
                resumeWatching?.mapNotNull { resume ->
                    val headerCache = getKey<DownloadObjects.DownloadHeaderCached>(
                        DOWNLOAD_HEADER_CACHE,
                        resume.parentId.toString()
                    )

                    val data = if (headerCache == null) {
                        // We store resume watching data in download header cache
                        // Because downloads automatically pruned outdated download headers we
                        // removed resume watching data. We should restore the data for affected users.
                        val oldData = getKey<DownloadObjects.DownloadHeaderCached>(
                            DOWNLOAD_HEADER_CACHE_BACKUP,
                            resume.parentId.toString()
                        ) ?: return@mapNotNull null

                        // Restore data
                        setKey(DOWNLOAD_HEADER_CACHE, resume.parentId.toString(), oldData)
                        oldData
                    } else {
                        headerCache
                    }

                    val watchPos = getViewPos(resume.episodeId)

                    DataStoreHelper.ResumeWatchingResult(
                        data.name,
                        data.url,
                        data.apiName,
                        data.type,
                        data.poster,
                        watchPos,
                        resume.episodeId,
                        resume.parentId,
                        resume.episode,
                        resume.season,
                        resume.isFromDownload
                    )
                }
            }
            return resumeWatchingResult?.filter { HiddenVideos.filter(listOf(it)).isNotEmpty() }
        }
    }

    fun deleteResumeWatching() {
        deleteAllResumeStateIds()
        loadResumeWatching()
    }

    fun deleteBookmarks(list: List<SearchResponse>) {
        list.forEach { DataStoreHelper.deleteBookmarkedData(it.id) }
        loadStoredData()
    }

    var repo: APIRepository? = null

    private val _apiName = MutableLiveData<String>()
    val apiName: LiveData<String> = _apiName

    private val _currentAccount = MutableLiveData<DataStoreHelper.Account?>()
    val currentAccount: MutableLiveData<DataStoreHelper.Account?> = _currentAccount

    private val _randomItems = MutableLiveData<List<SearchResponse>?>(null)
    val randomItems: LiveData<List<SearchResponse>?> = _randomItems

    private var currentShuffledList: List<SearchResponse> = listOf()

    private fun autoloadRepo(): APIRepository {
        return APIRepository(apis.withLock { apis.first { it.hasMainPage && !PluginExtras.isShortsSource(it) } })
    }

    private val _availableWatchStatusTypes =
        MutableLiveData<Pair<Set<WatchType>, Set<WatchType>>>()
    val availableWatchStatusTypes: LiveData<Pair<Set<WatchType>, Set<WatchType>>> =
        _availableWatchStatusTypes
    private val _bookmarks = MutableLiveData<Pair<Boolean, List<SearchResponse>>>()
    val bookmarks: LiveData<Pair<Boolean, List<SearchResponse>>> = _bookmarks

    private val _resumeWatching = MutableLiveData<List<SearchResponse>>()
    private val _preview = MutableLiveData<Resource<Pair<Boolean, List<LoadResponse>>>>()
    private val previewResponses = CopyOnWriteArrayList<LoadResponse>()
    private val previewResponsesAdded = mutableSetOf<String>()
    private val heroLock = HomeHeroLock()

    private fun publishHero(epoch: Int, candidates: List<SearchResponse>, final: Boolean): Boolean {
        synchronized(heroLock) {
            if (epoch != heroLock.epoch) return false
            if (heroLock.isLocked && previewResponses.isNotEmpty()) {
                if (final) currentShuffledList = heroLock.order(candidates) { it.url }
                return true
            }
            val ordered = heroLock.order(candidates) { it.url }
            val hero = ordered.firstOrNull()
            if (hero == null) {
                if (final) {
                    currentShuffledList = ordered
                    previewResponses.clear()
                    previewResponsesAdded.clear()
                    _preview.postValue(Resource.Failure(false, "No homepage responses"))
                }
                return false
            }
            currentShuffledList = ordered
            previewResponses.clear()
            previewResponsesAdded.clear()
            updatePreviewResponses(previewResponses, previewResponsesAdded, ordered, 3, isNewHero = true)
            heroLock.lock(hero.url)
            _preview.postValue(
                Resource.Success(
                    (previewResponsesAdded.size < currentShuffledList.size) to ArrayList(previewResponses)
                )
            )
            return true
        }
    }

    private suspend fun prepareAndPublishHero(
        epoch: Int,
        candidates: List<SearchResponse>,
        final: Boolean,
        warmTimeoutMs: Long = 1_200L
    ): Boolean {
        val alreadyLocked = synchronized(heroLock) {
            if (epoch != heroLock.epoch) return false
            heroLock.isLocked && previewResponses.isNotEmpty()
        }
        if (alreadyLocked) return publishHero(epoch, candidates, final)

        val ctx = context?.applicationContext
        val lastHero = HomeStart.lastHeroUrl()
        val preparedUrl = HomeStart.takePreparedHeroUrl()?.takeIf { prepared ->
            prepared != lastHero || candidates.none { it.url != lastHero }
        }
        val fresh = HomeStart.withoutLastHero(candidates, lastHero) { it.url }
        val prioritized = if (ctx != null && candidates.size > 1) {
            HomeStart.prioritizeHeroCandidates(
                candidates = fresh,
                preparedUrl = preparedUrl,
                urlOf = { it.url },
                isReady = { HomeStart.heroReady(ctx, it.posterUrl) },
                isOnDisk = { HomeStart.isHeroSavedOnDisk(ctx, it.posterUrl) }
            )
        } else fresh

        val ordered = synchronized(heroLock) {
            if (epoch != heroLock.epoch) return false
            heroLock.order(prioritized) { it.url }
        }
        val hero = ordered.firstOrNull()
        if (hero != null && ctx != null) {
            HomeStart.warmHero(ctx, hero.posterUrl, hero.posterHeaders, millis = warmTimeoutMs)
        }
        currentCoroutineContext().ensureActive()
        return publishHero(epoch, ordered, final)
    }

    private fun disableHero(epoch: Int, reason: String = "Turned off") {
        synchronized(heroLock) {
            if (epoch != heroLock.epoch) return
            heroLock.clear()
            previewResponses.clear()
            previewResponsesAdded.clear()
            HomeStart.isHeroReady = true
            _preview.postValue(Resource.Failure(false, reason))
        }
    }

    private fun homeHeroCandidates(items: List<SearchResponse>): List<SearchResponse> {
        val filtered = items.distinctBy { it.url }
            .filterNot { item -> com.lagradost.cloudstream3.ui.StopWords.addedFor(item.apiName).any { w -> w.isNotBlank() && item.name.contains(w, ignoreCase = true) } }
            .let { HiddenVideos.filter(it) }
            .shuffled()
        return context?.filterSearchResultByFilmQuality(filtered) ?: filtered
    }

    fun currentHeroCard(): LoadResponse? = previewResponses.firstOrNull()

    val resumeWatching: LiveData<List<SearchResponse>> = _resumeWatching
    val preview: LiveData<Resource<Pair<Boolean, List<LoadResponse>>>> = _preview

    private fun loadResumeWatching() = viewModelScope.launchSafe {
        // Phones only have videos of the sites there, the lists are in the library
        if (isLayout(PHONE)) return@launchSafe
        val resumeWatchingResult = getResumeWatching()
        if (isLayout(TV) && resumeWatchingResult != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ioSafe {
                // this WILL crash on non tvs, so keep this inside a try catch
                activity?.addProgramsToContinueWatching(resumeWatchingResult)
            }
        }
        resumeWatchingResult?.let {
            _resumeWatching.postValue(it)
        }
    }

    fun loadStoredData(preferredWatchStatus: Set<WatchType>?) = viewModelScope.launchSafe {
        if (isLayout(PHONE)) return@launchSafe
        val watchStatusIds = withContext(Dispatchers.IO) {
            getAllWatchStateIds()?.map { id ->
                Pair(id, getResultWatchState(id))
            }
        }?.distinctBy { it.first } ?: return@launchSafe

        val length = WatchType.entries.size
        val currentWatchTypes = mutableSetOf<WatchType>()

        for (watch in watchStatusIds) {
            currentWatchTypes.add(watch.second)
            if (currentWatchTypes.size >= length) {
                break
            }
        }

        currentWatchTypes.remove(WatchType.NONE)
        fun isLeftOut(type: WatchType) =
            type == WatchType.HIDDEN || type == WatchType.IMPORTED || !type.isOn || type == WatchType.WATCHING && isLayout(PHONE)
        currentWatchTypes.removeAll { isLeftOut(it) }

        if (currentWatchTypes.size <= 0) {
            DataStoreHelper.homeBookmarkedList = intArrayOf()
            _availableWatchStatusTypes.postValue(setOf<WatchType>() to setOf())
            _bookmarks.postValue(Pair(false, ArrayList()))
            return@launchSafe
        }

        val watchPrefNotNull = (preferredWatchStatus ?: EnumSet.of(currentWatchTypes.first()))
            .filter { !isLeftOut(it) }.toSet()
        //if (currentWatchTypes.any { watchPrefNotNull.contains(it) }) watchPrefNotNull else listOf(currentWatchTypes.first())

        DataStoreHelper.homeBookmarkedList = watchPrefNotNull.map { it.internalId }.toIntArray()
        _availableWatchStatusTypes.postValue(

            watchPrefNotNull to
                    currentWatchTypes,

            )

        val list = withContext(Dispatchers.IO) {
            watchStatusIds.filter { watchPrefNotNull.contains(it.second) }
                .mapNotNull { getBookmarkedData(it.first) }
                .sortedBy { -it.latestUpdatedTime }
        }
        _bookmarks.postValue(Pair(true, list))
    }

    private var onGoingLoad: Job? = null
    private var isCurrentlyLoadingName: String? = null

    /** What was asked for, not always what is loading as that can be a replacement */
    private var requestedName: String? = null

    /** @param findWorking Try other sites if this one does not work */
    private val _isCovered = MutableLiveData(false)

    /** Nothing of the homepage is on screen until all of it was loaded again */
    val isCovered: LiveData<Boolean> = _isCovered

    /** Rows on screen and the first card shown in each, also when the user is not at the top */
    @Volatile
    var homeViewport: Map<String, Int> = emptyMap()

    /** Everything new, and all of it in the same moment. Called on the main thread. */
    fun reloadCovered(name: String?) {
        // There are no sites, so what is on screen stays
        if (PluginManager.isSafeMode()) return
        _isCovered.value = true
        viewModelScope.launchSafe {
            loadAndCancel(name, forceReload = true, fromUI = true).join()
            val job = onGoingLoad
            // Nothing may ever leave the screen empty
            withTimeoutOrNull(COVERED_MS) {
                while (job?.isActive == true && _isCovered.value == true) delay(50)
            }
            _isCovered.postValue(false)
        }
    }

    private fun loadAndCancel(
        api: MainAPI, findWorking: Boolean = false, resetHero: Boolean = true
    ) {
        //println("loaded ${api.name}")
        onGoingLoad?.cancel()
        addJob?.cancel()
        isCurrentlyLoadingName = api.name
        val heroEpoch = synchronized(heroLock) { heroLock.begin(api.name, resetHero) }
        onGoingLoad = if (api.name == CustomHome.NAME) loadRows(api, findWorking, heroEpoch = heroEpoch)
        else load(api, findWorking, heroEpoch)
    }

    data class ExpandableHomepageList(
        var list: HomePageList,
        var currentPage: Int,
        var hasNext: Boolean,
        /** There is only the place for the videos */
        val isLoading: Boolean = false,
        /** Changes when everything was loaded again */
        val generation: Int = 0,
    )

    private var generation = 0

    private val expandable: MutableMap<String, ExpandableHomepageList> =
        Collections.synchronizedMap(LinkedHashMap())
    private val _page =
        MutableLiveData<Resource<Map<String, ExpandableHomepageList>>>(Resource.Loading())
    val page: LiveData<Resource<Map<String, ExpandableHomepageList>>> = _page

    /** Nothing is left out here, what is on screen may not go away by itself */
    private fun postPage() =
        _page.postValue(Resource.Success(synchronized(expandable) { LinkedHashMap(expandable) }))

    /** Something else may have to be hidden now */
    fun hideAgain() {
        _resumeWatching.value?.let { currentResume ->
            val filteredResume = HiddenVideos.filter(currentResume)
            if (filteredResume.size != currentResume.size) {
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                    _resumeWatching.value = filteredResume
                } else {
                    _resumeWatching.postValue(filteredResume)
                }
            }
        }
        if (_page.value !is Resource.Success) return
        val updated = synchronized(expandable) {
            var isChanged = false
            val next = LinkedHashMap<String, ExpandableHomepageList>(expandable.size)
            for ((key, row) in expandable) {
                val left = HiddenVideos.filter(row.list.list)
                if (left.size != row.list.list.size) {
                    val newList = com.lagradost.cloudstream3.HomePageList(
                        row.list.name,
                        left,
                        row.list.isHorizontalImages
                    )
                    val newRow = row.copy(list = newList)
                    next[key] = newRow
                    isChanged = true
                } else {
                    next[key] = row
                }
            }
            if (isChanged) {
                expandable.clear()
                expandable.putAll(next)
                next
            } else null
        }
        if (updated != null) {
            val res = Resource.Success(updated)
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                _page.value = res
            } else {
                _page.postValue(res)
            }
        }
    }

    val lock: MutableSet<String> = Collections.synchronizedSet(HashSet())

    suspend fun expandAndReturn(name: String): ExpandableHomepageList? {
        if (lock.contains(name)) return null
        lock += name

        val used = repo
        used?.apply {
            waitForHomeDelay()

            expandable[name]?.let { current ->
                debugAssert({ !current.hasNext }) {
                    "Expand called when not needed"
                }

                val nextPage = current.currentPage + 1
                val next = getMainPage(nextPage, mainPage.indexOfFirst { it.name == name })
                // The row was loaded again in the meantime
                if (used !== repo || expandable[name] !== current) {
                    lock -= name
                    return expandable[name]
                }
                if (next is Resource.Success) {
                    next.value.filterNotNull().forEach { main ->
                        main.items.forEach { newList ->
                            val key = newList.name
                            expandable[key]?.apply {
                                hasNext = main.hasNext
                                currentPage = nextPage

                                debugWarning({ newList.list.any { outer -> this.list.list.any { it.url == outer.url } } }) {
                                    "Expanded contained an item that was previously already in the list\n${list.name} = ${this.list.list}\n${newList.name} = ${newList.list}"
                                }

                                // Just to be sure we are not adding the same again
                                val known = this.list.list.mapTo(HashSet()) { it.url }
                                this.list.list += HiddenVideos.filter(newList.list)
                                    .filter { it.url !in known }
                            } ?: debugWarning {
                                "Expanded an item not in main load named $key, current list is ${expandable.keys}"
                            }
                        }
                    }
                } else {
                    current.hasNext = false
                }
            }
            postPage()
        }

        lock -= name

        return expandable[name]
    }

    // this is soo over engineered, but idk how I can make it clean without making the main api harder to use :pensive:
    fun expand(name: String) = viewModelScope.launchSafe {
        expandAndReturn(name)
    }

    // returns the amount of items added and modifies current
    private fun updatePreviewResponses(
        current: MutableList<LoadResponse>,
        alreadyAdded: MutableSet<String>,
        shuffledList: List<SearchResponse>,
        size: Int,
        isNewHero: Boolean = false
    ): Int = synchronized(heroLock) {
        val addItems = arrayListOf<SearchResponse>()
        for (searchResponse in shuffledList) {
            if (alreadyAdded.add(searchResponse.url)) {
                addItems.add(searchResponse)
                if (addItems.size >= size) break
            }
        }

        val add = addItems.map { sr ->
            com.lagradost.cloudstream3.ui.result.ResultViewModel2.LoadResponseFromSearch(
                name = sr.name,
                url = sr.url,
                apiName = sr.apiName,
                type = sr.type ?: com.lagradost.cloudstream3.TvType.Movie,
                posterUrl = sr.posterUrl,
                posterHeaders = sr.posterHeaders,
                backgroundPosterUrl = sr.posterUrl,
                id = sr.id,
            )
        }
        current.addAll(add)
        if (isNewHero) addItems.firstOrNull()?.let { heroSr ->
            val appCtx = context?.applicationContext
            // Only warms the cache; never changes which hero is shown
            ioSafe {
                if (appCtx != null) com.lagradost.cloudstream3.ui.result.PageAhead.load(appCtx, heroSr)
                com.lagradost.cloudstream3.ui.result.PageAhead.loadLinks(heroSr)
            }
        }
        add.size
    }

    private var addJob: Job? = null
    fun loadMoreHomeScrollResponses() {
        val epoch = synchronized(heroLock) { heroLock.epoch }
        addJob = ioSafe {
            currentCoroutineContext().ensureActive()
            synchronized(heroLock) {
                if (epoch != heroLock.epoch || !heroLock.isLocked) return@ioSafe
                val added = updatePreviewResponses(
                    previewResponses, previewResponsesAdded, currentShuffledList, 1
                )
                if (added > 0) _preview.postValue(
                    Resource.Success(
                        (previewResponsesAdded.size < currentShuffledList.size) to ArrayList(previewResponses)
                    )
                )
            }
        }
    }

    /** Rows of the own homepage that do not have a plugin yet */
    private val absent: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** The videos of a row, as many as fit on the screen or more
     * @param known They only come if there is nothing else
     * @param isChecked Nothing of the first ones is found out to be left out later. That takes a
     * while, so it is only for what nobody waits for. */
    private suspend fun fetch(
        repo: APIRepository, name: String, known: Set<String>, isChecked: Boolean
    ): NextVideos.Row? {
        val index = repo.mainPage.indexOfFirst { it.name == name }
        suspend fun load(page: Int) =
            (repo.getMainPage(page, index) as? Resource.Success)?.value?.firstOrNull()

        val start = SystemClock.uptimeMillis()
        var home = load(1)
        currentCoroutineContext().ensureActive()
        if (home == null && SystemClock.uptimeMillis() - start < RETRY_MS &&
            getApiFromNameNull(CustomHome.siteOf(name)) != null
        ) {
            // Mostly just an error of the connection
            delay(1_000)
            home = load(1)
        }
        val first = ArrayList<SearchResponse>()
        val others = ArrayDeque<SearchResponse>()
        val old = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        var page = 1
        while (true) {
            val items = home?.items ?: break
            for (list in items) for (video in HiddenVideos.filter(
                (context?.filterHomePageListByFilmQuality(list) ?: list).list
            )) if (seen.add(video.url)) {
                if (video.url in known) old.add(video) else others.addLast(video)
            }
            while (first.size < START_VIDEOS && others.isNotEmpty()) {
                val some = List(minOf(START_VIDEOS - first.size, others.size)) { others.removeFirst() }
                first += if (!isChecked) some else CustomHome.filterLength(
                    name, some.amap { video -> video.takeIf { MissingLengths.mayStay(it) } }.filterNotNull()
                )
            }
            currentCoroutineContext().ensureActive()
            if (first.size >= START_VIDEOS || home?.hasNext != true || page >= START_PAGES) break
            val next = load(page + 1) ?: break
            page++
            home = next
        }
        val videos = first + others + if (first.size < START_VIDEOS) old else emptyList()
        return if (videos.isEmpty()) null else NextVideos.Row(videos, page, home?.hasNext == true)
    }

    /** What the next reload shows is found, checked and on the phone before anybody asks for it */
    private val nexts = ConcurrentHashMap<String, Job>()

    /** Nobody waits for these again */
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** @param count So many reloads have to be ready
     * @return The rows that are not, as long as they are loading */
    @Synchronized
    private fun prepare(names: List<String>, count: Int): Map<String, Job> {
        // Every one of these begins somewhere else
        val repo = APIRepository(CustomHome.createApi())
        return names.mapNotNull { name ->
            val rows = if (count == 1) listOfNotNull(NextVideos.peek(name)) else NextVideos.all(name)
            if (rows.size >= count) return@mapNotNull null
            nexts[name]?.takeIf { it.isActive }?.let { return@mapNotNull name to it }
            name to viewModelScope.launch(Dispatchers.IO) {
                try {
                    val known = if (!CustomHome.isRandom) emptySet() else
                        (expandable[name]?.list?.list.orEmpty().toList() + rows.flatMap { it.videos })
                            .mapTo(HashSet()) { it.url }
                    val row = fetch(repo, name, known, isChecked = true)
                    if (row == null) {
                        failed.add(name)
                    } else {
                        failed.remove(name)
                        NextVideos.put(name, row)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    logError(t)
                    failed += name
                }
            }.also { nexts[name] = it }
        }.toMap()
    }

    /** The covers of the visible rows of the next reload, in the memory */
    private suspend fun warmNext(names: List<String>) {
        val context = context ?: return
        HomeStart.prepare(
            context, names.take(NEXT_COVER_ROWS).mapNotNull { NextVideos.peek(it)?.videos },
            NEXT_COVERS_MS
        )
    }

    /** Every row of the own homepage has its place from the beginning. After the start of the app
     * they have what was prepared before, only a row without any videos asks its site.
     * @param labels Only load these */
    private fun loadRows(
        api: MainAPI, findWorking: Boolean, labels: Set<String>? = null,
        heroEpoch: Int = synchronized(heroLock) { heroLock.epoch }
    ): Job = ioSafe {
        addJob?.cancel()
        val names = api.mainPage.map { it.name }
        val rows = synchronized(expandable) { expandable.mapValues { it.value.list.list.toList() } }
        val isRefresh = labels == null && rows.values.any { it.isNotEmpty() }
        val isCovered = isRefresh && _isCovered.value == true
        if (labels == null) HiddenVideos.applyRefused()
        val next: Map<String, NextVideos.Row> = when {
            labels != null -> emptyMap()
            isRefresh -> {
                val viewport = homeViewport
                val visibleNames = (names.take(FIRST_ROWS) + names.filter { it in viewport }).distinct()
                val offscreenNames = names.filter { it !in visibleNames }
                CustomHome.awaitPreloads(visibleNames, REFRESH_MS)
                // A site that did not answer the last time is not worth waiting for
                val hopeless = failed.toSet()
                // Prioritize visible rows first so they get semaphore permits before off-screen rows
                val missingVisible = prepare(visibleNames, 1)
                if (offscreenNames.isNotEmpty()) prepare(offscreenNames, 1)
                val visibleJobs = visibleNames.filter { it !in hopeless }.mapNotNull { missingVisible[it] }
                if (visibleJobs.isNotEmpty()) {
                    withTimeoutOrNull(if (isCovered) COVERED_FIRST_MS else REFRESH_MS) {
                        visibleJobs.joinAll()
                    }
                }
                currentCoroutineContext().ensureActive()
                names.mapNotNull { name -> NextVideos.take(name)?.let { name to it } }.toMap()
            }

            else -> (HomeStart.take() ?: NextVideos.loadStart(names).also { videos ->
                // The covers are there in the same moment
                context?.let { HomeStart.warm(it, names, videos) }
            }).filterKeys { it in names }.onEach { (name, row) -> NextVideos.use(name, row) }
        }
        currentCoroutineContext().ensureActive()
        if (labels == null) {
            generation++
            lock.clear()
        }
        val loadId = generation
        val repo = APIRepository(api)
        this@HomeViewModel.repo = repo
        synchronized(expandable) {
            val old = LinkedHashMap(expandable)
            expandable.clear()
            for (name in names) {
                val row = next[name]
                expandable[name] = if (row != null) ExpandableHomepageList(
                    HomePageList(name, CopyOnWriteArrayList(row.videos)), row.page, row.hasNext,
                    generation = loadId
                )
                // What was there stays, and it does not change a moment later
                else old[name]?.takeIf { it.list.list.isNotEmpty() }
                    ?: if (labels == null || name in labels) ExpandableHomepageList(
                        HomePageList(name, emptyList()), 1, false,
                        isLoading = true, generation = loadId
                    ) else continue
            }
        }
        _apiName.postValue(api.name)
        NextVideos.current = {
            synchronized(expandable) { expandable.mapValues { it.value.list.list.toList() } }
        }
        val hasPreview = PlusSettings.randomOnHome && PluginSearchSettings[api.name].randomOnHome
        val heroWarmMs = if (isRefresh) REFRESH_HERO_WARM_MS else 1_200L
        // Warm visible row covers AND the random hero cover in parallel so refresh appears fast with zero black flash
        coroutineScope {
            if (isRefresh) context?.let { ctx ->
                val viewport = homeViewport
                val extra = viewport.mapNotNull { (name, start) ->
                    next[name]?.videos?.let { videos ->
                        val from = start.coerceIn(0, maxOf(0, videos.size - 1))
                        videos.drop(from).take(START_VIDEOS + 2)
                    }
                }
                val visibleCoverRows = names.take(FIRST_ROWS).mapNotNull { next[it]?.videos } + extra
                launch {
                    HomeStart.prepare(ctx, visibleCoverRows, REFRESH_COVERS_MS)
                }
                HomeStart.prepareAsync(
                    ctx,
                    names.drop(FIRST_ROWS).take(NEXT_COVER_ROWS - FIRST_ROWS)
                        .mapNotNull { next[it]?.videos },
                    NEXT_COVERS_MS
                )
            }
            if (!hasPreview) {
                disableHero(heroEpoch)
            } else {
                val locked = synchronized(heroLock) { heroLock.isLocked }
                if (!locked) {
                    val initialVideos = synchronized(expandable) { expandable.values.toList() }
                        .flatMap { it.list.list }
                    val initialRandom = homeHeroCandidates(initialVideos)
                    launch {
                        val published = prepareAndPublishHero(
                            heroEpoch, initialRandom, final = false, warmTimeoutMs = heroWarmMs
                        )
                        synchronized(heroLock) {
                            if (heroEpoch == heroLock.epoch) {
                                if (!published) currentShuffledList = initialRandom
                                _randomItems.postValue(currentShuffledList)
                                if (!published && labels == null && _preview.value !is Resource.Success)
                                    _preview.postValue(Resource.Loading())
                            }
                        }
                    }
                } else {
                    // An automatic or partial load keeps the banner that is already there
                    _randomItems.postValue(currentShuffledList)
                }
            }
        }
        hydratedFromSnapshot = false
        postPage()
        _isCovered.postValue(false)
        if (labels == null) viewModelScope.launchSafe(Dispatchers.IO) { SeenVideos.save() }

        val isPlanned = AtomicBoolean(false)
        coroutineScope {
            suspend fun load(name: String) {
                val row = fetch(repo, name, emptySet(), isChecked = false)
                currentCoroutineContext().ensureActive()
                if (row == null) {
                    if (getApiFromNameNull(CustomHome.siteOf(name)) == null) absent += name
                    expandable.remove(name)
                } else {
                    absent -= name
                    // The videos and their pictures come together
                    context?.let { HomeStart.prepare(it, listOf(row.videos), POSTERS_MS) }
                    currentCoroutineContext().ensureActive()
                    expandable[name] = ExpandableHomepageList(
                        HomePageList(name, CopyOnWriteArrayList(row.videos)), row.page, row.hasNext,
                        generation = loadId
                    )
                    // Show the first eligible hero as soon as any row has one
                    if (hasPreview && !synchronized(heroLock) { heroLock.isLocked }) {
                        val candidates = homeHeroCandidates(row.videos)
                        currentCoroutineContext().ensureActive()
                        if (candidates.isNotEmpty()) {
                            prepareAndPublishHero(heroEpoch, candidates, final = false)
                            synchronized(heroLock) {
                                if (heroEpoch == heroLock.epoch) {
                                    _randomItems.postValue(currentShuffledList)
                                }
                            }
                        }
                    }
                }
                // Those that answer at the same time are drawn together
                if (isPlanned.compareAndSet(false, true)) launch {
                    delay(80)
                    isPlanned.set(false)
                    postPage()
                }
            }

            val empty = synchronized(expandable) { expandable.filterValues { it.isLoading }.keys.toList() }
            // What is on screen comes first
            val first = empty.take(FIRST_ROWS).map { launch { load(it) } }
            withTimeoutOrNull(FIRST_ROWS_MS) { first.joinAll() }
            for (name in empty.drop(FIRST_ROWS)) {
                launch { load(name) }
                delay(60)
            }
        }
        CustomHome.saveFiles()
        NextVideos.save()
        context?.filesDir?.let { dir ->
            val lists = synchronized(expandable) {
                expandable.values.map { it.list }.filter { it.list.isNotEmpty() }
            }
            if (lists.isNotEmpty()) HomeDiskSnapshot.save(dir, api.name, lists)
        }
        context?.let { ctx ->
            val shownLists = synchronized(expandable) {
                expandable.values.map { it.list }.filter { it.list.isNotEmpty() }
            }
            val shownRows = shownLists.map { it.list.toList() }
            val nextRows = names.mapNotNull { NextVideos.peek(it)?.videos?.takeIf { v -> v.isNotEmpty() } }
            val heroUrl = currentHeroCard()?.let { it.backgroundPosterUrl ?: it.posterUrl }
            HomeStart.keepHomeCovers(ctx, heroUrl, shownRows, nextRows)
            // Preload first 3 covers of ALL categories (top categories prioritized first)
            HomeStart.prepareAllCategoriesAsync(ctx, shownLists, cardsPerRow = 3)
            // Silently pre-extract links for hero + top 2 cards in low-priority background (0ms open on tap)
            val topTapCandidates = shownRows.firstOrNull()?.take(3).orEmpty()
            com.lagradost.cloudstream3.ui.player.WarmPlayerHandoff.warmLinksSilently(topTapCandidates)
        }
        // Not a part of this job, as a slow site must not stop what comes after it
        viewModelScope.launchSafe(Dispatchers.IO) {
            delay(MORE_MS)
            val short = synchronized(expandable) {
                expandable.filterValues { it.hasNext && it.list.list.size < READY_VIDEOS }.keys.toList()
            }
            for (name in short) launch { if (loadId == generation) expandAndReturn(name) }
        }
        viewModelScope.launchSafe(Dispatchers.IO) {
            // Warm cached SiteCategories from disk into RAM so My homepage opens with exact counts immediately
            SiteCategories.warmMemory(context?.filterProviderByPreferredMedia().orEmpty())
            // What the next reload shows is in the memory at once, also when it is asked for soon
            if (loadId == generation) warmNext(names)
            delay(NEXT_MS)
            if (loadId != generation) return@launchSafe
            // Always the same videos if it is not random, so there is nothing after the next ones
            for (count in 1..if (CustomHome.isRandom) NextVideos.AHEAD else 1) {
                val jobs = prepare(if (count == 1) names else names.filter { it !in failed }, count)
                jobs.values.joinAll()
                if (loadId != generation) return@launchSafe
                if (jobs.isNotEmpty()) NextVideos.save()
                val ready = names
                    .mapNotNull { NextVideos.all(it).getOrNull(count - 1)?.videos?.take(START_VIDEOS) }
                // The memory is not big enough for all of them, the others are on the phone
                val first = if (count == 1) NEXT_COVER_ROWS else 0
                context?.let { context ->
                    HomeStart.prepare(context, ready.take(first), NEXT_COVERS_MS)
                    // The reloads after the next one have the covers of their visible rows on the
                    // disk, so that they only have to be decoded when they are shown
                    if (count > 1) HomeStart.save(context, ready.take(FIRST_ROWS), NEXT_COVERS_MS)
                    for (video in ready.drop(first).flatten())
                        context.preloadImage(video.posterUrl ?: continue, video.posterHeaders)
                }
            }
            SiteCategories.loadAhead(context?.filterProviderByPreferredMedia().orEmpty())
        }

        val videos = synchronized(expandable) { expandable.values.toList() }
            .flatMap { it.list.list }
            .distinctBy { it.url }
            .filterNot { item -> com.lagradost.cloudstream3.ui.StopWords.addedFor(item.apiName).any { w -> w.isNotBlank() && item.name.contains(w, ignoreCase = true) } }
            .let { HiddenVideos.filter(it) }
            .shuffled()
        if (videos.isEmpty()) {
            // Another site has to help out
            currentCoroutineContext().ensureActive()
            load(api, findWorking, heroEpoch).join()
            return@ioSafe
        }
        val random = context?.filterSearchResultByFilmQuality(videos) ?: videos
        currentCoroutineContext().ensureActive()
        synchronized(heroLock) {
            if (heroEpoch == heroLock.epoch) {
                if (hasPreview) publishHero(heroEpoch, random, final = true)
                else currentShuffledList = random
                _randomItems.postValue(currentShuffledList)
            }
        }
        isCurrentlyLoadingName = null
    }

    private fun load(
        api: MainAPI, findWorking: Boolean,
        heroEpoch: Int = synchronized(heroLock) { heroLock.epoch }
    ): Job = ioSafe {
        val tried = mutableSetOf(api.name)
        val failure = loadSite(api, heroEpoch) ?: return@ioSafe

        while (findWorking && tried.size < MAX_HOME_ATTEMPTS && context?.isNetworkAvailable() == true) {
            // Looked up every time, as plugins may still be loading
            val sites = context?.filterProviderByPreferredMedia().orEmpty()
            val name = SourceOrder.byPriority(sites.map { it.name }).firstOrNull { it !in tried }
            val next = sites.firstOrNull { it.name == name } ?: break
            tried += next.name
            isCurrentlyLoadingName = next.name
            if (loadSite(next, heroEpoch) == null) return@ioSafe
        }

        // Nothing works, so show what is wrong with the site that was asked for
        if (!currentCoroutineContext().isActive) return@ioSafe
        repo = APIRepository(api)
        _apiName.postValue(api.name)
        _page.postValue(failure)
        synchronized(heroLock) {
            if (heroEpoch == heroLock.epoch && !heroLock.isLocked) _preview.postValue(failure)
        }
        isCurrentlyLoadingName = null
    }

    /** @return why it did not load, null if it did or if something else is loading now */
    private suspend fun loadSite(api: MainAPI, heroEpoch: Int): Resource.Failure? {
        repo = //if (api != null) {
            APIRepository(api)
        //} else {
        //    autoloadRepo()
        //}

        _apiName.postValue(repo?.name)
        _randomItems.postValue(listOf())

        if (repo?.hasMainPage != true) {
            _page.postValue(Resource.Success(emptyMap()))
            disableHero(heroEpoch, "No homepage")
            return null
        }


        if (_page.value !is Resource.Success) _page.postValue(Resource.Loading())
        if (_preview.value !is Resource.Success) _preview.postValue(Resource.Loading())
        // cancel the current preview expand as that is no longer relevant
        addJob?.cancel()

        val data = repo?.getMainPage(1, null)
        // Another site was picked while this one was loading
        if (!currentCoroutineContext().isActive) return null

        if (api.name == CustomHome.NAME && data is Resource.Success && data.value.all { it == null })
            return Resource.Failure(false, CustomHome.sites.joinToString { siteTitle(it) })

        when (data) {
            is Resource.Success -> {
                try {
                    generation++
                    expandable.clear()
                    data.value.forEach { home ->
                        home?.items?.forEach { list ->
                            val filteredList =
                                context?.filterHomePageListByFilmQuality(list) ?: list
                            expandable[list.name] =
                                ExpandableHomepageList(
                                    filteredList.copy(
                                        list = CopyOnWriteArrayList(
                                            filteredList.list
                                        )
                                    ), 1, home.hasNext, generation = generation
                                )
                        }
                    }

                    val items = data.value.mapNotNull { it?.items }.flatten()


                    val currentList =
                        items.shuffled().filter { it.list.isNotEmpty() }
                            .flatMap { it.list }
                            .distinctBy { it.url }.toList()
                    val shuffled = currentList.shuffled()
                    val randomItems = if (shuffled.isNotEmpty())
                        context?.filterSearchResultByFilmQuality(shuffled) ?: shuffled
                    else shuffled
                    currentCoroutineContext().ensureActive()
                    if (PlusSettings.randomOnHome && PluginSearchSettings[api.name].randomOnHome) {
                        prepareAndPublishHero(heroEpoch, randomItems, final = true)
                    } else {
                        disableHero(heroEpoch, "No homepage responses")
                    }
                    synchronized(heroLock) {
                        if (heroEpoch == heroLock.epoch && randomItems.isNotEmpty()) {
                            currentShuffledList = heroLock.order(randomItems) { it.url }
                            _randomItems.postValue(currentShuffledList)
                        }
                    }
                    context?.let { ctx ->
                        val allLists = synchronized(expandable) {
                            expandable.values.map { it.list }.filter { it.list.isNotEmpty() }
                        }
                        // Always preload first 3 covers of the top visible categories BEFORE posting so Home never flashes black
                        HomeStart.prepareHomeLists(
                            ctx,
                            allLists.take(FIRST_ROWS),
                            millis = if (_isCovered.value == true) REFRESH_COVERS_MS else 1_400L,
                            cardsPerRow = 3
                        )
                        // Immediately warm the first 3 covers of ALL remaining categories in background
                        if (allLists.size > FIRST_ROWS) {
                            HomeStart.prepareAllCategoriesAsync(ctx, allLists.drop(FIRST_ROWS), cardsPerRow = 3)
                        }
                    }
                    hydratedFromSnapshot = false
                    postPage()
                    context?.filesDir?.let { dir ->
                        val lists = synchronized(expandable) {
                            expandable.values.map { it.list }.filter { it.list.isNotEmpty() }
                        }
                        if (lists.isNotEmpty()) HomeDiskSnapshot.save(dir, api.name, lists)
                    }
                    _isCovered.postValue(false)
                } catch (e: Exception) {
                    _randomItems.postValue(emptyList())
                    logError(e)
                }
            }

            is Resource.Failure -> return data

            else -> Unit
        }
        isCurrentlyLoadingName = null
        return null
    }

    fun click(callback: SearchClickCallback) {
        if (callback.action != SEARCH_ACTION_FOCUSED) {
            SearchHelper.handleSearchClickCallback(callback)
        }
    }

    private val _popup = MutableLiveData<Pair<ExpandableHomepageList, (() -> Unit)?>?>(null)
    val popup: LiveData<Pair<ExpandableHomepageList, (() -> Unit)?>?> = _popup

    fun popup(list: ExpandableHomepageList?, deleteCallback: (() -> Unit)? = null) {
        if (list == null)
            _popup.postValue(null)
        else
            _popup.postValue(list to deleteCallback)
    }

    private fun bookmarksUpdated(unused: Boolean) {
        reloadStored()
    }

    private fun afterPluginsLoaded(forceReload: Boolean) {
        // The own homepage only changes when somebody wants that
        val isOwnHome = repo?.name == CustomHome.NAME ||
            (isLayout(PHONE) && CustomHome.rows.isNotEmpty())
        loadAndCancel(
            DataStoreHelper.currentHomePage, forceReload && !isOwnHome,
            fromPlugins = true
        )
    }

    private fun afterMainPluginsLoaded(unused: Boolean = false) {
        loadAndCancel(DataStoreHelper.currentHomePage, false)
    }

    private fun reloadHome(unused: Boolean = false) {
        loadAndCancel(DataStoreHelper.currentHomePage, true)
    }

    private fun reloadAccount(unused: Boolean = false) {
        _currentAccount.postValue(
            getCurrentAccount()
        )
    }

    @Volatile
    private var hydratedFromSnapshot = false

    private fun hydrateInitialSnapshot() = ioSafe {
        if (_page.value is Resource.Success) return@ioSafe
        val appCtx = context ?: return@ioSafe
        val isOwn = isLayout(PHONE) && CustomHome.rows.isNotEmpty()
        if (isOwn) {
            val names = CustomHome.rows.map { it.label }
            val startRows = NextVideos.loadStart(names)
            val seeded = LinkedHashMap<String, ExpandableHomepageList>()
            for (name in names) {
                val row = startRows[name]
                seeded[name] = if (row != null && row.videos.isNotEmpty()) {
                    ExpandableHomepageList(
                        HomePageList(name, CopyOnWriteArrayList(row.videos)),
                        row.page,
                        row.hasNext,
                        generation = generation
                    )
                } else {
                    ExpandableHomepageList(
                        HomePageList(name, emptyList()),
                        1,
                        false,
                        isLoading = true,
                        generation = generation
                    )
                }
            }
            if (seeded.isNotEmpty() && _page.value !is Resource.Success) {
                synchronized(expandable) {
                    if (expandable.isEmpty()) expandable.putAll(seeded)
                }
                hydratedFromSnapshot = true
                _apiName.postValue(CustomHome.NAME)
                postPage()
            }
            return@ioSafe
        }
        val snapshot = HomeDiskSnapshot.load(appCtx.filesDir) ?: return@ioSafe
        val seeded = LinkedHashMap<String, ExpandableHomepageList>()
        for (row in snapshot.rows) {
            seeded[row.name] = ExpandableHomepageList(
                HomePageList(row.name, CopyOnWriteArrayList(row.videos), isHorizontalImages = row.isHorizontalImages),
                1,
                true,
                generation = generation
            )
        }
        if (seeded.isNotEmpty() && _page.value !is Resource.Success) {
            synchronized(expandable) {
                if (expandable.isEmpty()) expandable.putAll(seeded)
            }
            hydratedFromSnapshot = true
            _apiName.postValue(snapshot.apiName)
            postPage()
        }
    }

    init {
        MainActivity.bookmarksUpdatedEvent += ::bookmarksUpdated
        MainActivity.afterPluginsLoadedEvent += ::afterPluginsLoaded
        MainActivity.mainPluginsLoadedEvent += ::afterMainPluginsLoaded
        MainActivity.reloadHomeEvent += ::reloadHome
        MainActivity.reloadAccountEvent += ::reloadAccount
        hydrateInitialSnapshot()
    }

    override fun onCleared() {
        MainActivity.bookmarksUpdatedEvent -= ::bookmarksUpdated
        MainActivity.afterPluginsLoadedEvent -= ::afterPluginsLoaded
        MainActivity.mainPluginsLoadedEvent -= ::afterMainPluginsLoaded
        MainActivity.reloadHomeEvent -= ::reloadHome
        MainActivity.reloadAccountEvent -= ::reloadAccount
        super.onCleared()
    }

    fun queryTextSubmit(query: String) {
        QuickSearchFragment.pushSearch(
            query,
            repo?.name?.let {
                if (it == CustomHome.NAME) CustomHome.sites.toTypedArray() else arrayOf(it)
            })
    }

    fun queryTextChange(newText: String) {
        // do nothing
    }

    fun loadStoredData() {
        val list = EnumSet.noneOf(WatchType::class.java)
        DataStoreHelper.homeBookmarkedList.map { WatchType.fromInternalId(it) }.let {
            list.addAll(it)
        }
        loadStoredData(list)
    }

    fun reloadStored() {
        loadResumeWatching()
        loadStoredData()
    }

    fun playHero(item: com.lagradost.cloudstream3.LoadResponse): Boolean {
        val card = com.lagradost.cloudstream3.ui.search.SearchHelper.card(item.url, item.apiName, item.name, item.posterUrl)
        card.type = item.type
        card.posterHeaders = item.posterHeaders
        return com.lagradost.cloudstream3.ui.search.SearchHelper.playOnTap(card, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.HOME)
    }

    fun click(load: LoadClickCallback) {
        if (load.action == com.lagradost.cloudstream3.ui.result.START_ACTION_RESUME_LATEST) {
            if (playHero(load.response)) return
            // Keep the hero's Play button as playback even when Play on tap is off.
        }
        loadResult(load.response.url, load.response.apiName, load.response.name, load.action)
    }

    // only save the key if it is from UI, as we don't want internal functions changing the setting
    fun loadAndCancel(
        name: String?,
        forceReload: Boolean = true,
        fromUI: Boolean = false,
        fromPlugins: Boolean = false
    ) =
        ioSafe {
            // Phones only have the own homepage, as soon as there is one
            val preferredApiName =
                if (isLayout(PHONE) && CustomHome.rows.isNotEmpty()) CustomHome.NAME else name
            //println("trying to load $preferredApiName")
            // Since plugins are loaded in stages this function can get called multiple times.
            // The issue with this is that the homepage may be fetched multiple times while the first request is loading
            // api?.let { expandable[it.name]?.list?.list?.isNotEmpty() } == true
            val currentPage = page.value

            // if we don't need to reload and we have a valid homepage or currently loading the same thing then return
            val currentLoading = isCurrentlyLoadingName
            // The plugins of some rows were installed only now
            if (!forceReload && preferredApiName == CustomHome.NAME && onGoingLoad?.isActive != true) {
                val api = repo?.api?.takeIf { it.name == CustomHome.NAME }
                val new = synchronized(absent) { absent.toList() }
                    .filter { getApiFromNameNull(CustomHome.siteOf(it)) != null }.toSet()
                if (api != null && new.isNotEmpty()) {
                    onGoingLoad = loadRows(api, false, new)
                    return@ioSafe
                }
            }
            val isRealSuccess = !hydratedFromSnapshot &&
                currentPage is Resource.Success &&
                currentPage.value.values.any { it.list.list.isNotEmpty() && !it.isLoading }
            if (!forceReload && (isRealSuccess || (currentLoading != null && currentLoading == preferredApiName))) {
                return@ioSafe
            }
            // Plugins load in stages, do not start over every time
            if (!forceReload && requestedName == preferredApiName && onGoingLoad?.isActive == true) {
                return@ioSafe
            }
            requestedName = preferredApiName
            val resetHero = (forceReload && !fromPlugins) || fromUI

            val api = getApiFromNameNull(preferredApiName)
            if (preferredApiName == noneApi.name) {
                // just set to random
                if (fromUI) DataStoreHelper.currentHomePage = noneApi.name
                loadAndCancel(noneApi, resetHero = resetHero)
            } else if (preferredApiName == CustomHome.NAME) {
                if (fromUI) DataStoreHelper.currentHomePage = CustomHome.NAME
                // Every row waits for its own plugin
                loadAndCancel(CustomHome.createApi(), findWorking = !fromUI, resetHero = resetHero)
            } else if (preferredApiName == randomApi.name) {
                // randomize the api, if none exist like if not loaded or not installed
                // then use nothing
                val validAPIs = context?.filterProviderByPreferredMedia()
                if (validAPIs.isNullOrEmpty()) {
                    loadAndCancel(noneApi, resetHero = resetHero)
                } else {
                    val apiRandom = validAPIs.random()
                    loadAndCancel(apiRandom, resetHero = resetHero)
                    if (fromUI) DataStoreHelper.currentHomePage = apiRandom.name
                }
            } else if (api == null) {
                // API is not found aka not loaded or removed, post the loading
                // progress if waiting for plugins, otherwise nothing
                if (PluginManager.loadedOnlinePlugins || PluginManager.isSafeMode()) {
                    // The plugin was removed or has a new name, an empty homepage helps nobody.
                    // Not saved, as the plugin may come back.
                    val available = context?.filterProviderByPreferredMedia().orEmpty()
                    val name = SourceOrder.byPriority(available.map { it.name }).firstOrNull()
                    loadAndCancel(
                        available.firstOrNull { it.name == name } ?: noneApi, findWorking = true, resetHero = resetHero)
                } else {
                    if (_page.value !is Resource.Success) {
                        _page.postValue(Resource.Loading())
                    }
                    if (preferredApiName != null)
                        _apiName.postValue(preferredApiName)
                }
            } else {
                // if the api is found, then set it to it and save key
                if (fromUI) DataStoreHelper.currentHomePage = api.name
                // Picked by hand means that this site is wanted and no other
                loadAndCancel(api, findWorking = !fromUI, resetHero = resetHero)
            }
            reloadAccount()
        }
}