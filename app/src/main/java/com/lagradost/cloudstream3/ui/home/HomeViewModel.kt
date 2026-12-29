package com.lagradost.cloudstream3.ui.home

import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.apis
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
import com.lagradost.cloudstream3.utils.Covers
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.EnumSet
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.withTimeoutOrNull

/** Sites that do not answer take a while, so do not go through all of them */
private const val MAX_HOME_ATTEMPTS = 6

/** Rows that load before all others, more are not on screen */
private const val FIRST_ROWS = 3
private const val FIRST_ROWS_MS = 2_500L

/** The first videos of every row are there before all others */
const val START_VIDEOS = 4
private const val START_MS = 700L

/** Pages of a site that are read until a row has its first videos */
private const val START_PAGES = 4
private const val RETRY_MS = 8_000L
private const val POSTERS_MS = 900L
private const val CHANGE_MS = 2_500L

/** When everything is loaded again all rows on screen change in the same moment, at the latest
 * after this */
private const val REFRESH_MS = 1_000L
private const val REFRESH_COVERS_MS = 800L

/** The same if nothing is on screen until then. Only the first rows are waited for. */
private const val COVERED_REFRESH_MS = 2_000L
private const val COVERED_MS = 4_000L

/** Rows of slow sites change together too */
private const val LATE_MS = 300L
private const val NEXT_MS = 1_500L

/** What the next reload begins with is looked for on so many more pages of a row */
private const val NEXT_PAGES = 3
private const val NEXT_COVER_ROWS = 6
private const val NEXT_COVERS_MS = 5_000L

/** Every row has at least this many without scrolling */
const val READY_VIDEOS = START_VIDEOS + 10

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
        return APIRepository(apis.withLock { apis.first { it.hasMainPage } })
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

    /** Everything new, and all of it in the same moment. Called on the main thread. */
    fun reloadCovered(name: String?) {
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

    private fun loadAndCancel(api: MainAPI, findWorking: Boolean = false) {
        //println("loaded ${api.name}")
        onGoingLoad?.cancel()
        isCurrentlyLoadingName = api.name
        onGoingLoad = if (api.name == CustomHome.NAME) loadRows(api, findWorking)
        else load(api, findWorking)
    }

    data class ExpandableHomepageList(
        var list: HomePageList,
        var currentPage: Int,
        var hasNext: Boolean,
        /** There is only the place for the videos */
        val isLoading: Boolean = false,
        /** Changes when everything was loaded again, then the row starts at its beginning */
        val generation: Int = 0,
        /** Only the first videos are to be shown yet */
        val isStart: Boolean = false,
    )

    private var generation = 0

    /** Names of the rows that somebody is looking at, they change before all others */
    @Volatile
    var onScreen: Set<String> = emptySet()

    private val expandable: MutableMap<String, ExpandableHomepageList> =
        Collections.synchronizedMap(LinkedHashMap())
    private val _page =
        MutableLiveData<Resource<Map<String, ExpandableHomepageList>>>(Resource.Loading())
    val page: LiveData<Resource<Map<String, ExpandableHomepageList>>> = _page

    /** Shows the rows without the videos that are hidden */
    private fun postPage() {
        val rows = synchronized(expandable) { LinkedHashMap(expandable) }
        for (row in rows.values) row.list.list = HiddenVideos.filter(row.list.list)
        _page.postValue(Resource.Success(rows))
    }

    /** Something else may have to be hidden now */
    fun hideAgain() {
        if (_page.value !is Resource.Success) return
        ioSafe {
            val isChanged = synchronized(expandable) { expandable.values.toList() }
                .any { HiddenVideos.filter(it.list.list).size != it.list.list.size }
            if (isChanged) postPage()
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
                                this.list.list += newList.list.filter { it.url !in known }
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
    private suspend fun updatePreviewResponses(
        current: MutableList<LoadResponse>,
        alreadyAdded: MutableSet<String>,
        shuffledList: List<SearchResponse>,
        size: Int
    ): Int {
        var count = 0

        val addItems = arrayListOf<SearchResponse>()
        for (searchResponse in shuffledList) {
            if (!alreadyAdded.contains(searchResponse.url)) {
                addItems.add(searchResponse)
                previewResponsesAdded.add(searchResponse.url)
                if (++count >= size) {
                    break
                }
            }
        }

        val add = addItems.amap { searchResponse ->
            // The custom homepage has videos of many sites
            val site = getApiFromNameNull(searchResponse.apiName)?.let { APIRepository(it) } ?: repo
            site?.load(searchResponse.url)
        }.mapNotNull { if (it != null && it is Resource.Success) it.value else null }
        current.addAll(add)
        return add.size
    }

    private var addJob: Job? = null
    fun loadMoreHomeScrollResponses() {
        addJob = ioSafe {
            updatePreviewResponses(previewResponses, previewResponsesAdded, currentShuffledList, 1)
            _preview.postValue(Resource.Success((previewResponsesAdded.size < currentShuffledList.size) to previewResponses))
        }
    }

    /** Rows of the own homepage that do not have a plugin yet */
    private val absent: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Every row of the own homepage has its place from the beginning and is filled as soon as its
     * site has answered, so nothing moves and no row waits for the others.
     * @param labels Only load these */
    private fun loadRows(
        api: MainAPI, findWorking: Boolean, labels: Set<String>? = null
    ): Job = ioSafe {
        val begin = SystemClock.uptimeMillis()
        val repo = APIRepository(api)
        this@HomeViewModel.repo = repo
        addJob?.cancel()
        val names = api.mainPage.map { it.name }
        val wanted = names.filter { labels == null || it in labels }
        if (labels == null) {
            generation++
            lock.clear()
            SeenVideos.save()
            HiddenVideos.applyRefused()
        }
        val loadId = generation
        val rows = synchronized(expandable) { expandable.mapValues { it.value.list.list.toList() } }
        val isEmpty = rows.values.all { it.isEmpty() }
        val isRefresh = labels == null && !isEmpty
        val isCovered = isRefresh && _isCovered.value == true
        // It begins at the top then
        val shownNow = if (isCovered) names.take(FIRST_ROWS).toSet() else onScreen
        val (visible, hidden) = shownNow.ifEmpty { names.take(HomeStart.ROWS).toSet() }
            // New ones would be empty
            .let { shown -> wanted.partition { it in shown || it !in rows } }

        suspend fun loadHome(name: String) =
            (repo.getMainPage(1, names.indexOf(name)) as? Resource.Success)?.value?.firstOrNull()

        // All sites are asked at once, before anything else is done
        val homes = if (!isRefresh) emptyMap() else (if (isCovered) visible else visible + hidden).associateWith { async { loadHome(it) } }
        val next = if (labels != null) emptyMap()
        else if (isRefresh || NextVideos.hasNewRows(names)) {
            fun rest() = (begin + REFRESH_COVERS_MS - SystemClock.uptimeMillis()).coerceAtLeast(100)
            CustomHome.awaitPreloads(names, rest())
            val videos = NextVideos.take(rows, names)
                // Without anything random only the new rows need something
                .filterKeys { CustomHome.isRandom || rows[it].isNullOrEmpty() }
            context?.let {
                HomeStart.prepare(
                    it, visible.mapNotNull(videos::get), hidden.mapNotNull(videos::get), rest()
                )
            }
            if (isEmpty) (HomeStart.take() ?: NextVideos.loadStart()) + videos else videos
        } else {
            // Something new at once, from what was loaded before but was not on screen
            (HomeStart.take() ?: NextVideos.loadStart()).also { videos ->
                // The covers are there in the same moment
                context?.let { HomeStart.warm(it, names, videos) }
            }
        }
        synchronized(expandable) {
            val old = LinkedHashMap(expandable)
            expandable.clear()
            for (name in names) {
                // What was there stays until there is something new, then the row starts again
                val row = old[name]?.takeIf { it.list.list.isNotEmpty() }?.copy(isStart = false)
                // The name and the cover change together, until then the old ones stay
                val context = context
                val ready = HiddenVideos.filter(next[name].orEmpty()).filter {
                    row == null || context == null || HomeStart.isReady(context, it)
                }.take(START_VIDEOS)
                // They never change by themselves, what the site answers is only added after them
                if (ready.size >= START_VIDEOS || row == null && !isRefresh && ready.isNotEmpty())
                    expandable[name] = ExpandableHomepageList(
                        HomePageList(name, CopyOnWriteArrayList(ready)), 1, false,
                        generation = loadId
                    )
                else if (row != null) expandable[name] = row
                else if (name in wanted) expandable[name] = ExpandableHomepageList(
                    HomePageList(name, emptyList()), 1, false,
                    isLoading = true, generation = loadId
                )
            }
        }
        _apiName.postValue(api.name)
        NextVideos.current = {
            synchronized(expandable) { expandable.mapValues { it.value.list.list.toList() } }
        }
        val hasPreview = PlusSettings.randomOnHome && PluginSearchSettings[api.name].randomOnHome
        if (!hasPreview) _preview.postValue(Resource.Failure(false, "Turned off"))
        else if (labels == null) _preview.postValue(Resource.Loading())
        if (!isRefresh) postPage()

        val isPlanned = AtomicBoolean(false)
        // Until then every row waits for the others
        val isOpen = AtomicBoolean(!isRefresh)
        coroutineScope {
            fun plan() {
                if (!isOpen.get() || !isPlanned.compareAndSet(false, true)) return
                // Those that answer at the same time are drawn together
                launch {
                    delay(if (isRefresh) LATE_MS else 80)
                    isPlanned.set(false)
                    postPage()
                }
            }

            suspend fun load(name: String) {
                val start = System.currentTimeMillis()
                var home = homes[name]?.await() ?: loadHome(name)
                currentCoroutineContext().ensureActive()
                if (home == null && System.currentTimeMillis() - start < RETRY_MS &&
                    getApiFromNameNull(CustomHome.siteOf(name)) != null
                ) {
                    // Mostly just an error of the connection
                    delay(1_000)
                    home = loadHome(name)
                    currentCoroutineContext().ensureActive()
                }
                val list = home?.items?.firstOrNull()
                if (list == null) {
                    if (getApiFromNameNull(CustomHome.siteOf(name)) == null) absent += name
                    if (expandable[name]?.isLoading == true) expandable.remove(name)
                } else {
                    absent -= name
                    fun allowed(list: HomePageList) = HiddenVideos.filter(
                        (context?.filterHomePageListByFilmQuality(list) ?: list).list
                    )
                    var page = 1
                    var hasNext = home?.hasNext == true
                    var videos = allowed(list)
                    // The row begins with as many as fit on the screen, not with one after the other
                    while (videos.size < START_VIDEOS && hasNext && page < START_PAGES) {
                        val more = (repo.getMainPage(page + 1, names.indexOf(name))
                                as? Resource.Success)?.value?.firstOrNull() ?: break
                        currentCoroutineContext().ensureActive()
                        page++
                        hasNext = more.hasNext
                        videos = (videos + more.items.flatMap(::allowed)).distinctBy { it.url }
                    }
                    // The row already has its first videos, the others are added after them
                    val ready = expandable[name]?.takeIf { it.generation == loadId && !it.isLoading }
                        ?.list?.list.orEmpty().toList()
                    // The videos and their pictures come together
                    if (ready.isEmpty()) context?.let { context ->
                        // Something else is in this place until then, so there is time
                        val hasOld = expandable[name]?.isLoading == false
                        Covers.prepareAll(
                            context,
                            videos.take(START_VIDEOS).mapNotNull(HomeStart::coverOf),
                            if (hasOld) CHANGE_MS else POSTERS_MS
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    val all = (ready + videos).distinctBy { it.url }
                    expandable[name] = ExpandableHomepageList(
                        list.copy(list = CopyOnWriteArrayList(all)), page, hasNext,
                        generation = loadId, isStart = ready.isEmpty() && all.size > START_VIDEOS
                    )
                }
                plan()
                if (list == null) return
                launch {
                    delay(START_MS)
                    val row = expandable[name] ?: return@launch
                    // For the next time
                    val isReady = !CustomHome.isRandom || NextVideos.preload(name, row.list.list)
                    if (row.isStart) {
                        expandable[name] = row.copy(isStart = false)
                        plan()
                    }
                    // Not a part of this job, as a slow site must not stop what comes after it
                    if (row.hasNext && (row.list.list.size < READY_VIDEOS || !isReady))
                        viewModelScope.launchSafe(Dispatchers.IO) {
                            val more = expandAndReturn(name)?.list?.list ?: return@launchSafe
                            if (CustomHome.isRandom) NextVideos.preload(name, more)
                        }
                }
            }

            if (isRefresh) {
                val jobs = (if (isCovered) visible else wanted).associateWith { launch { load(it) } }
                val late = jobs.filterKeys { it in visible && expandable[it]?.generation != loadId }
                    .values
                fun rest(millis: Long) = begin + millis - SystemClock.uptimeMillis()
                withTimeoutOrNull(rest(if (isCovered) COVERED_REFRESH_MS else REFRESH_MS)) {
                    late.joinAll()
                }
                isOpen.set(true)
                postPage()
                _isCovered.postValue(false)
                // They are below the screen
                if (isCovered) for (name in hidden) launch { load(name) }
                return@coroutineScope
            }

            // What is on screen comes first
            val first = wanted.take(FIRST_ROWS).map { launch { load(it) } }
            withTimeoutOrNull(FIRST_ROWS_MS) { first.joinAll() }
            for (name in wanted.drop(FIRST_ROWS)) {
                launch { load(name) }
                delay(60)
            }
        }
        CustomHome.saveFiles()
        // What the next start begins with, together with its covers. There may be no time for it
        // when the app is closed.
        viewModelScope.launch(Dispatchers.IO) {
            delay(NEXT_MS)
            prepareNext(names, loadId)
            if (loadId == generation) SiteCategories.loadAhead(
                context?.filterProviderByPreferredMedia().orEmpty()
            )
        }

        val videos = synchronized(expandable) { expandable.values.toList() }
            .flatMap { it.list.list }.distinctBy { it.url }.shuffled()
        if (videos.isEmpty()) {
            // Another site has to help out
            load(api, findWorking).join()
            return@ioSafe
        }
        val random = context?.filterSearchResultByFilmQuality(videos) ?: videos
        currentShuffledList = random
        _randomItems.postValue(random)
        if (hasPreview) {
            previewResponses.clear()
            previewResponsesAdded.clear()
            updatePreviewResponses(previewResponses, previewResponsesAdded, random, 3)
            _preview.postValue(
                if (previewResponses.isEmpty()) Resource.Failure(false, "No homepage responses")
                else Resource.Success(
                    (previewResponsesAdded.size < currentShuffledList.size) to previewResponses
                )
            )
        }
        isCurrentlyLoadingName = null
    }

    /** Everything for the next reload is on the phone before anybody asks for it */
    private suspend fun prepareNext(names: List<String>, loadId: Int) {
        fun next(name: String): List<SearchResponse> {
            val videos = expandable[name]?.list?.list.orEmpty().toList()
            return NextVideos.peek(name, videos)
        }
        if (loadId != generation) return
        NextVideos.save()
        if (CustomHome.isRandom) for (name in names) {
            for (page in 1..NEXT_PAGES) {
                if (loadId != generation) return
                if (next(name).size >= START_VIDEOS || expandAndReturn(name) == null) break
            }
        }
        if (loadId != generation) return
        NextVideos.save()
        val videos = names.take(NEXT_COVER_ROWS).map { next(it).take(START_VIDEOS) }
        context?.let {
            HomeStart.prepare(
                it, videos.take(FIRST_ROWS), videos.drop(FIRST_ROWS), NEXT_COVERS_MS
            )
        }
    }

    private fun load(api: MainAPI, findWorking: Boolean): Job = ioSafe {
        val tried = mutableSetOf(api.name)
        val failure = loadSite(api) ?: return@ioSafe

        while (findWorking && tried.size < MAX_HOME_ATTEMPTS && context?.isNetworkAvailable() == true) {
            // Looked up every time, as plugins may still be loading
            val sites = context?.filterProviderByPreferredMedia().orEmpty()
            val name = SourceOrder.byPriority(sites.map { it.name }).firstOrNull { it !in tried }
            val next = sites.firstOrNull { it.name == name } ?: break
            tried += next.name
            isCurrentlyLoadingName = next.name
            if (loadSite(next) == null) return@ioSafe
        }

        // Nothing works, so show what is wrong with the site that was asked for
        if (!currentCoroutineContext().isActive) return@ioSafe
        repo = APIRepository(api)
        _apiName.postValue(api.name)
        _page.postValue(failure)
        _preview.postValue(failure)
        isCurrentlyLoadingName = null
    }

    /** @return why it did not load, null if it did or if something else is loading now */
    private suspend fun loadSite(api: MainAPI): Resource.Failure? {
        repo = //if (api != null) {
            APIRepository(api)
        //} else {
        //    autoloadRepo()
        //}

        _apiName.postValue(repo?.name)
        _randomItems.postValue(listOf())

        if (repo?.hasMainPage != true) {
            _page.postValue(Resource.Success(emptyMap()))
            _preview.postValue(Resource.Failure(false, "No homepage"))
            return null
        }


        _page.postValue(Resource.Loading())
        _preview.postValue(Resource.Loading())
        // cancel the current preview expand as that is no longer relevant
        addJob?.cancel()

        val data = repo?.getMainPage(1, null)
        // Another site was picked while this one was loading
        if (!currentCoroutineContext().isActive) return null

        if (api.name == CustomHome.NAME && data is Resource.Success && data.value.all { it == null })
            return Resource.Failure(false, CustomHome.sites.joinToString())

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


                    previewResponses.clear()
                    previewResponsesAdded.clear()

                    //val home = data.value
                    if (items.isNotEmpty()) {
                        val currentList =
                            items.shuffled().filter { it.list.isNotEmpty() }
                                .flatMap { it.list }
                                .distinctBy { it.url }.toList()

                        if (currentList.isNotEmpty()) {
                            val randomItems =
                                context?.filterSearchResultByFilmQuality(currentList.shuffled())
                                    ?: currentList.shuffled()

                            if (PlusSettings.randomOnHome && PluginSearchSettings[api.name].randomOnHome) {
                                updatePreviewResponses(
                                    previewResponses,
                                    previewResponsesAdded,
                                    randomItems,
                                    3
                                )
                            }

                            _randomItems.postValue(randomItems)
                            currentShuffledList = randomItems
                        }
                    }
                    if (previewResponses.isEmpty()) {
                        _preview.postValue(
                            Resource.Failure(
                                false,
                                "No homepage responses"
                            )
                        )
                    } else {
                        _preview.postValue(Resource.Success((previewResponsesAdded.size < currentShuffledList.size) to previewResponses))
                    }
                    postPage()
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
        loadAndCancel(DataStoreHelper.currentHomePage, forceReload)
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

    init {
        MainActivity.bookmarksUpdatedEvent += ::bookmarksUpdated
        MainActivity.afterPluginsLoadedEvent += ::afterPluginsLoaded
        MainActivity.mainPluginsLoadedEvent += ::afterMainPluginsLoaded
        MainActivity.reloadHomeEvent += ::reloadHome
        MainActivity.reloadAccountEvent += ::reloadAccount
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

    fun click(load: LoadClickCallback) {
        loadResult(load.response.url, load.response.apiName, load.response.name, load.action)
    }

    // only save the key if it is from UI, as we don't want internal functions changing the setting
    fun loadAndCancel(
        name: String?,
        forceReload: Boolean = true,
        fromUI: Boolean = false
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
            if (!forceReload && (currentPage is Resource.Success && currentPage.value.isNotEmpty() || (currentLoading != null && currentLoading == preferredApiName))) {
                return@ioSafe
            }
            // Plugins load in stages, do not start over every time
            if (!forceReload && requestedName == preferredApiName && onGoingLoad?.isActive == true) {
                return@ioSafe
            }
            requestedName = preferredApiName

            val api = getApiFromNameNull(preferredApiName)
            if (preferredApiName == noneApi.name) {
                // just set to random
                if (fromUI) DataStoreHelper.currentHomePage = noneApi.name
                loadAndCancel(noneApi)
            } else if (preferredApiName == CustomHome.NAME) {
                if (fromUI) DataStoreHelper.currentHomePage = CustomHome.NAME
                // Every row waits for its own plugin
                loadAndCancel(CustomHome.createApi(), findWorking = !fromUI)
            } else if (preferredApiName == randomApi.name) {
                // randomize the api, if none exist like if not loaded or not installed
                // then use nothing
                val validAPIs = context?.filterProviderByPreferredMedia()
                if (validAPIs.isNullOrEmpty()) {
                    loadAndCancel(noneApi)
                } else {
                    val apiRandom = validAPIs.random()
                    loadAndCancel(apiRandom)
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
                        available.firstOrNull { it.name == name } ?: noneApi, findWorking = true
                    )
                } else {
                    _page.postValue(Resource.Loading())
                    if (preferredApiName != null)
                        _apiName.postValue(preferredApiName)
                }
            } else {
                // if the api is found, then set it to it and save key
                if (fromUI) DataStoreHelper.currentHomePage = api.name
                // Picked by hand means that this site is wanted and no other
                loadAndCancel(api, findWorking = !fromUI)
            }
            reloadAccount()
        }
}