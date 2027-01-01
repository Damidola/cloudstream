package com.lagradost.cloudstream3.ui.search

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.pluginDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean


data class ExpandableSearchList(
    var list: List<SearchResponse>, var currentPage: Int, var hasNext: Boolean,
    val perPage: Int = list.size / currentPage.coerceAtLeast(1),
)

const val SEARCH_HISTORY_KEY = "search_history"

/** So many cards of each site are shown until all of them have answered */
const val FIRST_CARDS = 4

/** Limit for sites that never say that they have no more pages */
private const val MAX_START_PAGES = 10
private const val MORE_CARDS = 18
internal const val SEARCH_TIMEOUT_SECONDS = 15

/** How many results of one page that are opened to find their length and genres */
private const val META_PER_PAGE = 24

/** The same for all sites together, a video on screen is always opened */
private const val META_PER_SEARCH = 120

/** With more sites than this the slow ones are not waited for */
internal const val MANY_SITES = 8
internal const val MANY_SITES_TIMEOUT = 15

/** A slow site does not keep the next one in the queue waiting for longer than this */
private const val SLOW_SITE_MS = 1_500L

/** Whoever wants only one at a time really means it, but a broken one must not stop all others */
private const val ONLY_SITE_MS = 8_000L

/** Those that did not answer get more time once all others are done */
internal const val AGAIN_TIMEOUT = 15

/** Drawing every single answer of many sites makes everything lag */
private const val FIRST_PUBLISH_DELAY_MS = 30L
private const val PUBLISH_DELAY_MS = 150L

/** New cards wait so long for their covers */
private const val COVERS_MS = 600L

/** So many sites load more at the same time after scrolling to the end */
private const val EXPAND_PARALLEL = 4
private const val MAX_FINISH_FAILURES = 2

class SearchViewModel : ViewModel() {
    companion object {
        private const val CACHE_MAX_ENTRIES = 5
        private const val CACHE_TTL_MS = 8L * 60_000L

        private data class CacheKey(
            val query: String,
            val providers: Set<String>,
            val ignoreSettings: Boolean,
            val isQuickSearch: Boolean,
        )

        private data class CachedSearch(
            val results: Map<String, ExpandableSearchList>,
            val searchedSites: Set<String>,
            val savedAt: Long,
        )

        private val searchCacheLock = Any()
        private val searchCache = object : LinkedHashMap<CacheKey, CachedSearch>(CACHE_MAX_ENTRIES + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CachedSearch>?): Boolean =
                size > CACHE_MAX_ENTRIES
        }

        fun clearCache() {
            synchronized(searchCacheLock) { searchCache.clear() }
        }

        fun cacheCount(): Int = synchronized(searchCacheLock) { searchCache.size }
    }
    private val _searchResponse: MutableLiveData<Resource<ExpandableSearchList>> =
        MutableLiveData()
    val searchResponse: LiveData<Resource<ExpandableSearchList>> get() = _searchResponse

    private val _currentSearch: MutableLiveData<Map<String, ExpandableSearchList>> =
        MutableLiveData()
    val currentSearch: LiveData<Map<String, ExpandableSearchList>> get() = _currentSearch

    private val _currentHistory: MutableLiveData<List<SearchHistoryItem>> = MutableLiveData()
    val currentHistory: LiveData<List<SearchHistoryItem>> get() = _currentHistory

    private val _searchSuggestions: MutableLiveData<List<String>> = MutableLiveData()
    val searchSuggestions: LiveData<List<String>> get() = _searchSuggestions

    private var suggestionJob: Job? = null

    private var repos = apis.withLock { apis.filterNot { PluginExtras.isShortsSource(it) }.map { APIRepository(it) } }

    fun clearSearch() {
        // Answers that are still on their way belong to nothing
        currentSearchIndex++
        onGoingSearch?.cancel()
        siteJobs.values.forEach { it.cancel() }
        siteJobs.clear()
        metaJobs.cancelChildren()
        lastQuery = null
        isLoading = false
        searchedSites = emptySet()
        expandableSearches.clear()
        previous = emptyMap()
        _searchResponse.postValue(Resource.Success(ExpandableSearchList(emptyList(), 0, false)))
        _currentSearch.postValue(emptyMap())
    }

    var lastQuery: String? = null

    /** Save which providers can searched again and which search result page they are on.
     * Maps provider name to search list.
     * @see [HomeViewModel.expandable] */
    private val expandableSearches: MutableMap<String, ExpandableSearchList> =
        Collections.synchronizedMap(linkedMapOf())

    /** Several sites answer at the same time, so observers get a copy that never changes */
    private fun snapshot(): Map<String, ExpandableSearchList> = synchronized(expandableSearches) {
        expandableSearches.mapValues { (_, value) ->
            value.copy(list = HiddenVideos.filter(value.list))
        }
    }

    /** After a video was hidden — immediately remove from visible Search results */
    fun showAgain() {
        val isMain = try {
            android.os.Looper.getMainLooper() != null &&
                android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        } catch (_: Throwable) {
            false
        }
        if (previous.isNotEmpty()) {
            previous = previous.mapValues { (_, value) ->
                value.copy(list = HiddenVideos.filter(value.list))
            }
        }
        if (lastQuery != null && (expandableSearches.isNotEmpty() || previous.isNotEmpty())) {
            val next = previous.filterKeys { it in searchedSites } + snapshot()
            if (isMain) _currentSearch.value = next else _currentSearch.postValue(next)
        }
        val currentSingle = _searchResponse.value
        if (currentSingle is Resource.Success) {
            val filtered = HiddenVideos.filter(currentSingle.value.list)
            if (filtered.size != currentSingle.value.list.size) {
                val updated = Resource.Success(currentSingle.value.copy(list = filtered))
                if (isMain) _searchResponse.value = updated else _searchResponse.postValue(updated)
            }
        }
    }

    private val isPublishPlanned = AtomicBoolean(false)

    /** Shows what was found, together with everything else that is found a moment later */
    private fun publish() {
        if (!isPublishPlanned.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.Default) {
            delay(if (_currentSearch.value.isNullOrEmpty()) FIRST_PUBLISH_DELAY_MS else PUBLISH_DELAY_MS)
            show(currentSearchIndex) { isPublishPlanned.set(false) }
        }
    }

    /** Width and height of the covers on screen */
    @Volatile
    var coverSize: Pair<Int, Int>? = null
    private val showing = Mutex()

    /** What was found the last time with the same words, until its site has answered again */
    @Volatile
    private var previous: Map<String, ExpandableSearchList> = emptyMap()

    /** The cards of a site come together with their covers */
    private suspend fun show(index: Int, onStart: () -> Unit = {}) = showing.withLock {
        onStart()
        if (index != currentSearchIndex) return@withLock
        val new = snapshot()
        val shown = _currentSearch.value.orEmpty()
        val context = context
        if (context != null) {
            val app = context.applicationContext ?: context
            val leadingCount = maxOf(FIRST_CARDS, 6)
            val coversToWarm = new.filter { (name, data) ->
                val prev = shown[name]?.list
                prev.isNullOrEmpty() ||
                    prev.take(leadingCount).map { it.url } != data.list.take(leadingCount).map { it.url }
            }.flatMap { (_, data) ->
                val leading = data.list.take(leadingCount)
                val isWide = leading.isNotEmpty() && leading.all { it.type == com.lagradost.cloudstream3.TvType.NSFW }
                val rowSize = com.lagradost.cloudstream3.ui.home.ParentItemAdapter.cardSize(
                    app,
                    app.getSpanCount(isWide),
                    isWide
                )
                leading.mapNotNull { Covers.of(it, rowSize) }
            }.distinctBy { it.key }
            if (coversToWarm.isNotEmpty()) {
                Covers.prepareAll(app, coversToWarm, 1_800L)
            }
        }
        if (index == currentSearchIndex)
            _currentSearch.postValue(previous.filterKeys { it in searchedSites } + new)
    }

    var filters = SearchFilters()
        private set

    /** Only show this site, null for all */
    var selectedSite: String? = null

    /** If there are sites that have not answered yet */
    @Volatile
    var isLoading = false
        private set

    @Volatile
    private var searchStartedAt = 0L

    /** Elapsed time of the last completed search in ms */
    @Volatile
    var lastSearchDurationMs = 0L
        private set

    /** Sites that show everything although others have not answered yet */
    private val opened: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Only the first cards of this site are shown for now */
    fun isShort(name: String) = isLoading && searchedSites.size > 1 && name !in opened

    /** @return If there are cards that were not shown before */
    fun openSite(name: String): Boolean {
        if (!isShort(name)) return false
        opened += name
        return (expandableSearches[name]?.list?.size ?: 0) > firstCards
    }

    /** How many sites there are, only known when all plugins are loaded */
    var installedSites: Int? = null

    /** Where to scroll after the search was restored */
    var restoredPosition: Int? = null
    private var hasRestored = false

    /** Nothing from before the app was closed will come anymore */
    val isRestored get() = hasRestored

    /** Sites that had not answered when the app was closed */
    private var pendingSites: Set<String> = emptySet()

    fun save(context: Context, position: Int) {
        // Do not overwrite it with nothing before it has been read
        if (!hasRestored || PlusSettings.incognito) return
        val query = lastQuery
        val currentFilters = filters
        val currentSite = selectedSite
        val sites = searchedSites
        val loading = isLoading
        val installed = installedSites
        val times = SiteSpeed.lastTimes
        // Move map snapshotting and JSON building off the main thread so tab switching never stalls
        ioSafe {
            val results = snapshot()
            val search = SavedSearch(
                query = query,
                filters = currentFilters,
                selectedSite = currentSite,
                sites = sites,
                // Those with only their first cards would go on with the second page
                pending = (if (loading) sites - results.keys else emptySet()) +
                        synchronized(preliminary) { preliminary.toSet() },
                results = if (query == null) emptyMap() else results,
                position = position,
                installed = installed,
                totals = query?.let { SearchTotals.toJson(it) } ?: JSONObject(),
                times = times
            )
            SavedSearch.save(context, search)
        }
    }

    /** Continues with the search from before the app was closed */
    fun restore(context: Context) {
        if (hasRestored) return
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { SavedSearch.load(context) }
            if (hasRestored) return@launch
            hasRestored = true
            // Something else was searched in the meantime
            if (saved == null || currentSearchIndex != 0) return@launch
            filters = saved.filters
            val query = saved.query ?: return@launch
            lastQuery = query
            selectedSite = saved.selectedSite
            searchedSites = saved.sites
            pendingSites = saved.pending
            restoredPosition = saved.position
            installedSites = saved.installed
            safe { SearchTotals.restore(saved.totals) }
            SiteSpeed.lastTimes = saved.times
            expandableSearches.putAll(saved.results)
            preliminary += saved.pending.filter { it in saved.results }
            val restored = snapshot()
            _currentSearch.value = restored
            // Eagerly preload the first covers of EVERY plugin in Search into Coil RAM cache
            // with exact grid/row card size parity so covers never stay black when opening Search.
            val app = context.applicationContext ?: context
            viewModelScope.launch(Dispatchers.IO) {
                val size = coverSize
                val covers = restored.values.flatMap { data ->
                    val list = data.list.take(FIRST_CARDS)
                    val isWide = list.isNotEmpty() && list.all { it.type == com.lagradost.cloudstream3.TvType.NSFW }
                    val rowSize = size ?: com.lagradost.cloudstream3.ui.home.ParentItemAdapter.cardSize(
                        app,
                        app.getSpanCount(isWide),
                        isWide
                    )
                    list.mapNotNull { Covers.of(it, rowSize) }
                }.distinctBy { it.key }
                for (batch in covers.chunked(6)) {
                    Covers.prepareAll(app, batch, COVERS_MS)
                }
            }
            searchPending()
        }
    }

    /** Plugins are loaded one by one after the start */
    private fun searchPending() {
        val names = pendingSites.filter { name -> repos.any { it.name == name } }
        pendingSites = pendingSites - names.toSet()
        names.forEach { searchAgain(it) }
    }

    /** Changes which sites are searched, without losing what the others have found */
    fun setSites(active: Set<String>) {
        if (lastQuery == null) return
        val new = active.ifEmpty { repos.map { it.name }.toSet() }
        val removed = searchedSites - new
        val added = new - searchedSites
        searchedSites = new
        for (name in removed) {
            siteJobs.remove(name)?.cancel()
            expandableSearches.remove(name)
        }
        if (selectedSite in removed) selectedSite = null
        _currentSearch.postValue(snapshot())
        SourceOrder.byPriority(added.toList()).forEach { searchAgain(it) }
    }

    /** Open the results in the background to find their length and genres */
    var findMeta = false

    private val _metaUpdated = MutableLiveData<Unit>()
    val metaUpdated: LiveData<Unit> get() = _metaUpdated

    private val metaJobs = SupervisorJob()
    private val metaLimit = Semaphore(4)

    /** How often the videos of a site did not open in a row */
    private val metaFailures = ConcurrentHashMap<String, Int>()

    /** Reading the pages of all sites at once needs more memory than most phones have */
    @Volatile
    private var siteLimit = Semaphore(PlusSettings.searchParallel)

    private suspend fun waitForTurn(
        isUrgent: Boolean, block: suspend () -> Unit
    ): Unit = coroutineScope {
        if (isUrgent) return@coroutineScope block()
        val limit = siteLimit
        limit.acquire()
        val isHeld = AtomicBoolean(true)
        fun release() {
            if (isHeld.compareAndSet(true, false)) limit.release()
        }

        val timer = launch {
            delay(if (PlusSettings.searchParallelRaw == 1) ONLY_SITE_MS else SLOW_SITE_MS)
            release()
        }
        try {
            block()
        } finally {
            timer.cancel()
            release()
        }
    }

    /** Sites that are searched again as their settings or filters changed */
    private val siteJobs = ConcurrentHashMap<String, Job>()

    /** All sites that are part of the current search, even if they have not answered yet */
    @Volatile
    var searchedSites: Set<String> = emptySet()
        private set

    val siteCount: Int get() = searchedSites.size

    /** What went wrong at sites that gave no answer, blank if it took too long */
    private val problems = ConcurrentHashMap<String, String>()

    fun problemOf(name: String): String? = problems[name]

    /** Sites without any video and what went wrong, null if they just have none */
    fun sitesWithout(): List<Pair<String, String?>> = searchedSites
        .filter { expandableSearches[it]?.list.isNullOrEmpty() }
        .map { it to problems[it] }.sortedBy { siteTitle(it.first).lowercase() }

    private fun filtersFor(name: String) = filters.withDefaultsOf(PluginSearchSettings[name])

    private suspend fun APIRepository.searchWithFilters(
        query: String,
        page: Int
    ): Resource<SearchResponseList> {
        val site = api as? SiteFilterProvider ?: return search(query, page)
        return safeApiCall {
            withContext(pluginDispatcher) {
                withTimeout(60_000L) { site.searchFiltered(query, page, filtersFor(name)) }
            }
        }
    }

    /** Searches from the first page, with the amount of videos and the time set for the plugin.
     * What was found is kept even if it runs out of time. */
    private suspend fun searchFromStart(
        repo: APIRepository, query: String, index: Int, isOnlyFirst: Boolean = false,
        isPatient: Boolean = false,
        /** Somebody waits for it, so it does not wait for other sites */
        isUrgent: Boolean = false
    ) {
        val settings = PluginSearchSettings[repo.name]
        val usedFilters = filtersFor(repo.name)
        fun isOutdated() = index != currentSearchIndex || repo.name !in searchedSites ||
                (repo.api is SiteFilterProvider && !usedFilters.sameForSite(filtersFor(repo.name)))

        val search: suspend () -> Unit = search@{
            for (page in 1..MAX_START_PAGES) {
                val result = if (page > 1) repo.searchWithFilters(query, page)
                else searchWithFirstCards(repo, query, isOnlyFirst, ::isOutdated)
                    ?: return@search
                // safeApiCall also catches the cancellation, that is not an answer from the site
                if (!currentCoroutineContext().isActive || isOutdated()) return@search
                if (result !is Resource.Success) {
                    val err = (result as? Resource.Failure)?.errorString
                        ?.lineSequence()?.firstOrNull().orEmpty()
                    val isHardFail = err.contains("403") || err.contains("500") ||
                        err.contains("502") || err.contains("503") ||
                        err.contains("UnknownHostException", ignoreCase = true) ||
                        err.contains("ConnectException", ignoreCase = true) ||
                        err.contains("SSLException", ignoreCase = true)
                    if (page > 1) expandableSearches[repo.name]?.hasNext = false
                    else problems[repo.name] = err
                    if (isHardFail) {
                        startedAt.remove(repo.name)
                        publish()
                    }
                    return@search
                }
                problems -= repo.name
                val before = expandableSearches[repo.name]?.list.orEmpty()
                val old = when {
                    page > 1 -> before
                    // What is on screen stays where it is
                    preliminary.remove(repo.name) -> before.mapNotNull { card ->
                        result.value.items.find { it.url == card.url }?.also { found ->
                            if (found.posterUrl.isNullOrBlank() && !card.posterUrl.isNullOrBlank()) {
                                found.posterUrl = card.posterUrl
                                found.posterHeaders = card.posterHeaders
                            }
                        }
                    }

                    else -> emptyList()
                }
                val list = (old + result.value.items).distinctBy { it.url }
                expandableSearches[repo.name] =
                    ExpandableSearchList(list, page, result.value.hasNext)
                noteSpeed(repo.name)
                findMeta(repo, result.value.items)
                publish()
                if (isOnlyFirst || list.size >= settings.minResults || !result.value.hasNext ||
                    page > 1 && list.size == old.size
                ) return@search
            }
        }

        // Scrolling must not load the same pages at the same time
        lock.add(repo.name)
        val timeout = if (isPatient) AGAIN_TIMEOUT else SEARCH_TIMEOUT_SECONDS
        try {
            waitForTurn(isUrgent) {
                if (isOutdated()) return@waitForTurn
                if (isOnlyFirst) startedAt[repo.name] = System.currentTimeMillis()
                if (timeout > 0) {
                    val isDone = withTimeoutOrNull(timeout * 1000L) {
                        search()
                        true
                    }
                    if (isDone == null && !isOutdated() && repo.name !in expandableSearches)
                        problems[repo.name] = ""
                } else search()
                // Neither an error nor silence is an answer
                if (currentCoroutineContext().isActive && !isOutdated() &&
                    repo.name !in expandableSearches && startedAt.remove(repo.name) != null
                ) SiteSpeed.answered(repo.name, SiteSpeed.NO_ANSWER_MS.toLong())
            }
        } finally {
            lock -= repo.name
        }
    }

    /** When a site was asked, until it has answered */
    private val startedAt = ConcurrentHashMap<String, Long>()

    private fun noteSpeed(name: String) {
        val started = startedAt.remove(name) ?: return
        SiteSpeed.shown(name, System.currentTimeMillis() - started)
    }

    /** Called while the words are typed */
    fun connect(active: Set<String>) = ioSafe {
        SiteSpeed.connect(
            repos.filter { active.isEmpty() || it.name in active }.map { it.api.mainUrl }
        )
    }

    /** How many cards of a site are on screen, more are only loaded when somebody wants them */
    @Volatile
    var firstCards = FIRST_CARDS

    /** Everything that is found has to be compared then */
    private fun needsAll(name: String) = filters.hidesItems || filtersFor(name).dependsOnMeta

    /** Sites with only the first cards until their real answer is there */
    private val preliminary: MutableSet<String> = Collections.synchronizedSet(HashSet())

    private suspend fun searchWithFirstCards(
        repo: APIRepository, query: String, isOnlyFirst: Boolean, isOutdated: () -> Boolean
    ): Resource<SearchResponseList>? = coroutineScope {
        // Checking everything that many sites have found is what makes the phone slow
        val canStop = isOnlyFirst && searchedSites.size > 1
        // The row was moved, so it gets some more cards before all of them are checked
        val isMore = !isOnlyFirst && repo.name in preliminary
        val wanted = if (isMore) MORE_CARDS else firstCards
        val isEnough = AtomicBoolean(false)
        val search = async(start = CoroutineStart.LAZY) { repo.searchWithFilters(query, 1) }
        // Has to wait for them before the search begins
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            if (repo.api is SiteFilterProvider) return@launch
            val cards = PluginExtras.firstCards(repo.api, query, wanted)
            if (cards.isEmpty() || isOutdated()) return@launch
            val shown = expandableSearches[repo.name]
            if (shown != null) {
                val list = (shown.list + cards).distinctBy { it.url }
                if (!isMore || repo.name !in preliminary || list.size == shown.list.size)
                    return@launch
                expandableSearches[repo.name] =
                    ExpandableSearchList(list, 1, true, perPage = shown.perPage)
                return@launch publish()
            }
            preliminary += repo.name
            expandableSearches[repo.name] = ExpandableSearchList(
                cards, 1, true,
                perPage = maxOf(cards.size, PluginExtras.listedCount(repo.api, query) ?: 0)
            )
            noteSpeed(repo.name)
            publish()
            if (canStop && cards.size >= FIRST_CARDS && !needsAll(repo.name)) {
                isEnough.set(true)
                search.cancel()
            }
        }
        try {
            search.await()
        } catch (e: CancellationException) {
            if (!isEnough.get() || !currentCoroutineContext().isActive) throw e
            null
        } finally {
            withContext(NonCancellable) { first.cancelAndJoin() }
        }
    }

    private val finishFailures = ConcurrentHashMap<String, Int>()

    /** Loads the rest of the first page of a site that only has its first cards
     * @return False if there is no more */
    private suspend fun finishFirst(repo: APIRepository, query: String, index: Int): Boolean {
        val name = repo.name
        searchFromStart(repo, query, index, isPatient = true, isUrgent = true)
        if (name !in preliminary) return true
        // It was cancelled or belongs to an old search
        if (!currentCoroutineContext().isActive || index != currentSearchIndex) return false
        if (finishFailures.merge(name, 1) { old, one -> old + one } != MAX_FINISH_FAILURES)
            return false
        // Would be tried again and again otherwise
        finishFailures -= name
        preliminary -= name
        expandableSearches[name]?.hasNext = false
        publish()
        return false
    }

    private fun page(name: String): HomeViewModel.ExpandableHomepageList? {
        val item = expandableSearches[name] ?: return null
        return HomeViewModel.ExpandableHomepageList(
            HomePageList(name, SearchFilterEngine.apply(HiddenVideos.filter(item.list), filtersFor(name))),
            item.currentPage,
            item.hasNext
        )
    }

    /** Searches a single site again, use after changing its settings */
    fun searchAgain(name: String, isPatient: Boolean = false) {
        val query = lastQuery ?: return
        if (name !in searchedSites) return
        val repo = repos.find { it.name == name } ?: return
        val index = currentSearchIndex
        siteJobs.remove(name)?.cancel()
        siteJobs[name] = viewModelScope.launch(Dispatchers.IO) {
            searchFromStart(repo, query, index, isPatient = isPatient)
            // Also if there is nothing new
            if (index == currentSearchIndex) publish()
        }
    }

    /** Sites that filter by themselves are searched again, for the rest the UI does the filtering. */
    fun setFilters(new: SearchFilters) {
        val old = filters
        filters = new
        // Now the length and genres matter for videos that are not on screen too
        if (new.dependsOnMeta && !old.dependsOnMeta) {
            for ((name, data) in snapshot()) {
                findMeta(repos.find { it.name == name } ?: continue, data.list)
            }
        }
        // The first cards are not enough to find the longest video
        val short = synchronized(preliminary) { preliminary.toList() }.filter { needsAll(it) }
        if (short.isNotEmpty()) viewModelScope.launch(Dispatchers.IO) { expandAll(short) }
        if (new.sameForSite(old)) return
        repos.filter { it.api is SiteFilterProvider }.forEach { searchAgain(it.name) }
    }

    /** The search result of most plugins has neither length nor genres, only the page of the
     * video has. To not hammer the site this only opens a few pages at a time. */
    private fun findMeta(repo: APIRepository, items: List<SearchResponse>) {
        if (!canFindMeta(repo)) return
        // Otherwise only those on screen are opened, see requestMeta. All at once make it lag.
        if (!filtersFor(repo.name).dependsOnMeta) return
        val sites = searchedSites.size.coerceAtLeast(1)
        val budget = if (filters.dependsOnMeta) META_PER_SEARCH * 2 else META_PER_SEARCH
        val onlyLength = !filtersFor(repo.name).needsPage
        val missing = items.filter { needsMeta(it) && !(onlyLength && SearchMetaStore[it] != null) }
            .take((budget / sites).coerceIn(3, META_PER_PAGE))
        if (missing.isEmpty()) return

        viewModelScope.launch(metaJobs + Dispatchers.IO) {
            // The search itself is more important
            if (sites > 1) while (isLoading) delay(500)
            for (chunk in missing.chunked(2)) {
                chunk.amap { loadMeta(repo, it) }
                _metaUpdated.postValue(Unit)
                if (isMetaBroken(repo.name)) break
            }
        }
    }

    private fun canFindMeta(repo: APIRepository) = findMeta && repo.api !is SiteFilterProvider &&
            PluginSearchSettings[repo.name].findMeta && !isMetaBroken(repo.name)

    private fun needsMeta(item: SearchResponse) =
        item.type != TvType.Live && item.type != TvType.Torrent && SearchMetaStore[item]?.fromList != false

    /** The site is down, blocks us or wants a captcha */
    private fun isMetaBroken(name: String) = (metaFailures[name] ?: 0) >= 4

    private suspend fun loadMeta(repo: APIRepository, item: SearchResponse) {
        // Something else may have opened it while this one was waiting
        val result = metaLimit.withPermit {
            if (!needsMeta(item) || isMetaBroken(repo.name)) return
            withTimeoutOrNull(20_000L) { repo.load(item.url, isQuick = true) }
        }
        if (!currentCoroutineContext().isActive) return
        if (result is Resource.Success) {
            metaFailures.remove(repo.name)
            val page = result.value
            SearchMetaStore.put(
                item, SearchMeta(
                    durationSeconds = page.duration?.takeIf { it > 0 }?.times(60),
                    tags = page.tags.orEmpty(),
                    year = page.year,
                    rating = page.score?.toDouble(10)
                )
            )
        } else synchronized(metaFailures) {
            metaFailures[repo.name] = (metaFailures[repo.name] ?: 0) + 1
        }
    }

    /** Nothing else is done while the list moves, only used on the main thread */
    var isScrolling = false

    /** For cards on screen, those that are only scrolled past are not opened.
     * Must be called on the main thread. */
    fun requestMeta(item: SearchResponse) {
        val repo = repos.find { it.name == item.apiName } ?: return
        if (!canFindMeta(repo) || !needsMeta(item)) return
        // The list has told how long it is, and nothing else is shown on a card
        if (SearchMetaStore[item]?.durationSeconds != null &&
            !filtersFor(repo.name).dependsOnMeta
        ) return
        viewModelScope.launch(metaJobs + Dispatchers.Main) {
            delay(600)
            if (searchedSites.size > 1) while (isLoading) delay(500)
            // Reading a page takes the time that is needed to move the list
            while (isScrolling || MissingLengths.isPaused) delay(300)
            if (!SearchMetaStore.isShown(item) || !needsMeta(item)) return@launch
            withContext(Dispatchers.IO) { loadMeta(repo, item) }
            _metaUpdated.postValue(Unit)
        }
    }

    /** Nobody sees the cards any longer, so other pages get everything */
    fun stopMeta() = metaJobs.cancelChildren()

    override fun onCleared() {
        metaJobs.cancel()
        super.onCleared()
    }

    @Volatile
    private var expandLimit = Semaphore(EXPAND_PARALLEL)

    /** Loads the next page of all [names] that have one */
    suspend fun expandAll(names: Collection<String>) {
        val index = currentSearchIndex
        val limit = expandLimit
        val current = snapshot()
        // Drawing everything again after each of them would lag
        names.filter { current[it]?.hasNext == true }.amap { name ->
            limit.withPermit { if (index == currentSearchIndex) expandAndReturn(name) }
        }
    }

    private var currentSearchIndex = 0
    private var onGoingSearch: Job? = null

    fun reloadRepos() {
        repos = apis.withLock { apis.filterNot { PluginExtras.isShortsSource(it) }.map { APIRepository(it) } }
        searchPending()
    }

    private fun cacheKeyOf(
        query: String,
        providersActive: Set<String>,
        ignoreSettings: Boolean,
        isQuickSearch: Boolean,
    ) = CacheKey(query.trim().lowercase(), providersActive.toSet(), ignoreSettings, isQuickSearch)

    private fun saveToCache(
        query: String,
        providersActive: Set<String>,
        ignoreSettings: Boolean,
        isQuickSearch: Boolean,
        results: Map<String, ExpandableSearchList>,
    ) {
        if (results.isEmpty()) return
        val key = cacheKeyOf(query, providersActive, ignoreSettings, isQuickSearch)
        val copy = results.mapValues { (_, v) ->
            ExpandableSearchList(v.list.toList(), v.currentPage, v.hasNext)
        }
        synchronized(searchCacheLock) {
            searchCache[key] = CachedSearch(copy, searchedSites.toSet(), System.currentTimeMillis())
        }
    }

    fun searchAndCancel(
        query: String,
        providersActive: Set<String> = setOf(),
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) {
        currentSearchIndex++
        onGoingSearch?.cancel()
        siteJobs.values.forEach { it.cancel() }
        siteJobs.clear()
        metaJobs.cancelChildren()
        metaFailures.clear()
        siteLimit = Semaphore(PlusSettings.searchParallel)
        // Those of the old search do not hold this one up
        expandLimit = Semaphore(EXPAND_PARALLEL)
        finishFailures.clear()

        // Instant return from LRU cache (last 5 searches, 8-min TTL) unless explicitly re-running the currently open query
        val trimmed = query.trim()
        val isForceRefresh = trimmed.equals(lastQuery?.trim(), ignoreCase = true) && expandableSearches.isNotEmpty()
        if (!isForceRefresh && trimmed.length > 1) {
            val key = cacheKeyOf(trimmed, providersActive, ignoreSettings, isQuickSearch)
            val cached = synchronized(searchCacheLock) {
                searchCache[key]?.takeIf { System.currentTimeMillis() - it.savedAt <= CACHE_TTL_MS }
            }
            if (cached != null) {
                isLoading = false
                previous = emptyMap()
                lastQuery = query
                searchedSites = cached.searchedSites
                expandableSearches.clear()
                cached.results.forEach { (k, v) ->
                    expandableSearches[k] = ExpandableSearchList(v.list.toList(), v.currentPage, v.hasNext)
                }
                val all = snapshot()
                _currentSearch.postValue(all)
                _searchResponse.postValue(Resource.Success(bundleSearch(all)))
                return
            }
        }
        onGoingSearch = search(query, providersActive, ignoreSettings, isQuickSearch)
    }

    fun updateHistory() = ioSafe {
        val pinned = PlusSettings.pinnedSearchHistory
        val items = getKeys("$currentAccount/$SEARCH_HISTORY_KEY")?.mapNotNull {
            getKey<SearchHistoryItem>(it)
        }?.sortedWith(
            compareByDescending<SearchHistoryItem> { it.searchText in pinned }
                .thenByDescending { it.searchedAt }
        ) ?: emptyList()
        _currentHistory.postValue(items)
    }

    /**
     * Fetches search suggestions with debouncing.
     * Waits 300ms before making the API call to avoid too many requests.
     * 
     * @param query The search query to get suggestions for
     */
    fun fetchSuggestions(query: String) {
        suggestionJob?.cancel()
        
        if (query.isBlank() || query.length < 2) {
            _searchSuggestions.postValue(emptyList())
            return
        }
        
        suggestionJob = ioSafe {
            delay(300) // Debounce
            val suggestions = SearchSuggestionApi.getSuggestions(query)
            _searchSuggestions.postValue(suggestions)
        }
    }

    /**
     * Clears the current search suggestions.
     */
    fun clearSuggestions() {
        suggestionJob?.cancel()
        _searchSuggestions.postValue(emptyList())
    }

    private val lock: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    // ExpandableHomepageList because the home adapter is reused in the search fragment
    suspend fun expandAndReturn(name: String): HomeViewModel.ExpandableHomepageList? {
        MissingLengths.pause(true)
        try {
            return expand(name)
        } finally {
            MissingLengths.pause(false)
        }
    }

    private suspend fun expand(name: String): HomeViewModel.ExpandableHomepageList? {
        // In this order, so that an answer never belongs to the wrong search
        val index = currentSearchIndex
        val query = lastQuery ?: return null
        val repo = repos.find { it.name == name } ?: return null
        val usedFilters = filters

        if (name in preliminary) {
            if (name in lock) return null
            return if (finishFirst(repo, query, index)) page(name) else null
        }
        if (!lock.add(name)) return null

        try {
            val current = expandableSearches[name] ?: return null
            debugAssert({ !current.hasNext }) {
                "Expand called when not needed"
            }

            val nextPage = current.currentPage + 1
            val next = repo.searchWithFilters(query, nextPage)
            // The page belongs to an old search
            if (index != currentSearchIndex || !filters.sameForSite(usedFilters)) return null
            if (next is Resource.Success) {
                val nextValue = next.value
                findMeta(repo, nextValue.items)
                expandableSearches[name]?.apply {
                    this.hasNext = nextValue.hasNext
                    this.currentPage = nextPage

                    debugWarning({ nextValue.items.any { outer -> this.list.any { it.url == outer.url } } }) {
                        "Expanded search contained an item that was previously already in the list.\nQuery = $query, ${nextValue.items} = ${this.list}"
                    }

                    // just to be sure we are not adding the same shit for some reason
                    // Avoids weird behavior in the recyclerview by recreating the list
                    this.list = (this.list + nextValue.items).distinctBy { it.url }
                } ?: debugWarning {
                    "Expanded an item not in search load named $name, current list is ${expandableSearches.keys}"
                }
            } else {
                current.hasNext = false
            }

            // Removed while the page was loading
            if (name !in expandableSearches) return null

            val all = snapshot()
            _searchResponse.postValue(Resource.Success(bundleSearch(all)))
            _currentSearch.postValue(all)
        } finally {
            lock -= name
        }

        return page(name)
    }

    private fun bundleSearch(lists: Map<String, ExpandableSearchList>): ExpandableSearchList {
        if (lists.size == 1) {
            return lists.values.first()
        }

        val list = ArrayList<SearchResponse>()
        val nestedList =
            lists.map { it.value.list }

        // I do it this way to move the relevant search results to the top
        var index = 0
        while (true) {
            var added = 0
            for (sublist in nestedList) {
                if (sublist.size > index) {
                    list.add(sublist[index])
                    added++
                }
            }
            if (added == 0) break
            index++
        }

        return ExpandableSearchList(list, 1, false)
    }

    private fun search(
        query: String,
        providersActive: Set<String>,
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) =
        viewModelScope.launchSafe {
            val currentIndex = currentSearchIndex
            if (query.length <= 1) {
                clearSearch()
                return@launchSafe
            }

            // Everything would be gone for a moment otherwise
            previous = if (query == lastQuery) snapshot() else emptyMap()
            isLoading = true
            searchStartedAt = android.os.SystemClock.elapsedRealtime()
            lastSearchDurationMs = 0L
            opened.clear()
            pendingSites = emptySet()
            expandableSearches.clear()
            preliminary.clear()
            problems.clear()
            _searchResponse.postValue(Resource.Loading())
            if (previous.isEmpty()) _currentSearch.postValue(emptyMap())

            lastQuery = query
            SearchTotals.begin(query)
            SiteSpeed.begin()

            withContext(Dispatchers.IO) { // This interrupts UI otherwise
                if (!isQuickSearch && !PlusSettings.incognito) {
                    val key = query.hashCode().toString()
                    setKey(
                        "$currentAccount/$SEARCH_HISTORY_KEY",
                        key,
                        SearchHistoryItem(
                            searchedAt = System.currentTimeMillis(),
                            searchText = query,
                            type = emptyList(), // TODO implement tv type
                            key = key,
                        )
                    )
                }
                val allowed = repos.filter { a ->
                    (ignoreSettings || (providersActive.isEmpty() || providersActive.contains(a.name))) && (!isQuickSearch || a.hasQuickSearch)
                }
                searchedSites = allowed.map { it.name }.toSet()
                // Those with the highest priority get to start first
                val priorityIndex = SourceOrder.byPriority(allowed.map { it.name })
                    .withIndex().associate { it.value to it.index }
                val active = allowed.sortedWith(
                    compareBy({ SiteSpeed.groupOf(it.name) }, { priorityIndex[it.name] ?: Int.MAX_VALUE })
                )
                val runActive: suspend () -> Unit = {
                    active.amap { a -> // Parallel
                        if (!isQuickSearch) {
                            searchFromStart(a, query, currentIndex, isOnlyFirst = true)
                            return@amap
                        }
                        val search = a.quickSearch(query)
                        if (currentSearchIndex != currentIndex) return@amap
                        if (search is Resource.Success) {
                            val searchValue = search.value
                            expandableSearches[a.name] =
                                ExpandableSearchList(searchValue.items, 1, searchValue.hasNext)
                        }

                        _currentSearch.postValue(snapshot())
                    }
                }
                if (active.size > 1) {
                    withTimeoutOrNull(MANY_SITES_TIMEOUT * 1_000L) { runActive() }
                } else {
                    runActive()
                }

                if (currentSearchIndex != currentIndex) return@withContext // this should prevent rewrite of existing data bug

                SiteSpeed.save()
                if (!isQuickSearch) SearchConcurrency.recordSearch(SiteSpeed.lastTimes.values, active.size)
                if (!isQuickSearch) for (site in active) {
                    if (site.name in expandableSearches)
                        ioSafe { SearchTotals.count(site.api, query) }
                }

                if (searchStartedAt > 0L) {
                    lastSearchDurationMs = (android.os.SystemClock.elapsedRealtime() - searchStartedAt).coerceAtLeast(0L)
                }
                isLoading = false
                previous = emptyMap()
                show(currentIndex)
                if (currentSearchIndex != currentIndex) return@withContext
                val all = snapshot()
                val list = bundleSearch(all)

                _searchResponse.postValue(Resource.Success(list))
                saveToCache(query, providersActive, ignoreSettings, isQuickSearch, all)
                if (!isQuickSearch) {
                    val names = active.map { it.name }
                    // For multi-site ("all sites") searches, stop cleanly at the 15s cap instead of
                    // launching slow retry passes that keep spinning on dead sites.
                    if (active.size <= MANY_SITES) {
                        names.filter { it !in expandableSearches }
                            .forEach { searchAgain(it, isPatient = true) }
                    }
                    // Filters that were changed in the meantime
                    expandAll(names.filter { it in preliminary && needsAll(it) })
                    loadWanted(active.map { it.name }, currentIndex)
                    if (currentSearchIndex == currentIndex) {
                        saveToCache(query, providersActive, ignoreSettings, isQuickSearch, snapshot())
                    }
                }
            }
        }

    /** After all sites return their fast initial 4 cards, background-fetch 14 more (18 total) per plugin */
    private suspend fun loadWanted(names: List<String>, index: Int) {
        for (group in names.chunked(EXPAND_PARALLEL)) group.amap { name ->
            if (index != currentSearchIndex) return@amap
            if (name in preliminary) {
                expandAndReturn(name)
            }
            for (page in 2..MAX_START_PAGES) {
                if (index != currentSearchIndex) break
                val current = expandableSearches[name] ?: break
                val filteredSize = SearchFilterEngine.apply(
                    HiddenVideos.filter(current.list), filtersFor(name)
                ).size
                if (!current.hasNext || filteredSize >= MORE_CARDS) break
                val before = current.list.size
                expandAndReturn(name) ?: break
                if ((expandableSearches[name]?.list?.size ?: 0) <= before) break
            }
        }
    }
}
