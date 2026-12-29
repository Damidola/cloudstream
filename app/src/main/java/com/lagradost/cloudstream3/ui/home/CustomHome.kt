package com.lagradost.cloudstream3.ui.home

import androidx.core.content.edit
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.safeAsync
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.ui.search.length
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** @param category Name of the row on the homepage of the site, empty if it has no names
 * @param link Only for those of [SiteCategories], as the plugin does not know them */
data class CustomHomeRow(val site: String, val category: String, val link: String = "") {
    val label: String get() = if (category.isBlank()) site else "$site · $category"
}

/** A homepage made of rows from several sites */
object CustomHome {
    /** Used like the name of a site, must never be shown */
    const val NAME = "CustomHome"
    private const val KEY = "plus_custom_home"
    private const val LENGTHS_KEY = "plus_custom_home_lengths"
    const val ALL_ROWS = ""

    /** So many pages in a row may have nothing of the right length */
    private const val LENGTH_PAGES = 4
    private const val ANNOUNCE_MS = 1_000L
    private const val RANDOM_KEY = "plus_custom_home_random"
    private const val TOTALS_KEY = "plus_custom_home_totals_4"
    private const val TOTALS_AGE_MS = 4L * 24 * 60 * 60 * 1000

    /** One dead site must not stop all others from being shown */
    private const val ROW_TIMEOUT_MS = 35_000L
    private const val RANDOM_TIMEOUT_MS = 12_000L

    /** The first page is loaded as well if the random one takes longer than this */
    private const val PATIENCE_MS = 1_200L
    private const val TOTALS_DELAY_MS = 8_000L
    private const val FILES_KEY = "plus_custom_home_files"

    /** Random rows start on one of the first pages */
    private const val RANDOM_PAGES = 20
    private const val PARALLEL = 8

    /** So many videos at the beginning of a random row were not on screen before, another page is
     * loaded if there are less. All others come after these are on screen. */
    private const val MIN_NEW = START_VIDEOS
    private const val EXTRA_PAGES = 2
    private const val EXTRA_TIMEOUT_MS = 2_500L
    private const val PRELOAD_COVERS_MS = 6_000L

    /** Plugins that know it only check as many videos as are shown at first, see PlainPage there */
    private const val FIRST_CARDS = "first-cards"

    private val randomPages = RandomPages(RANDOM_PAGES)

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    var rows: List<CustomHomeRow>
        get() = safe { preferences?.getString(KEY, null)?.let { fromJson(it) } }.orEmpty()
        set(value) {
            preferences?.edit { putString(KEY, toJson(value)) }
        }

    /** Show something else every time */
    var isRandom: Boolean
        get() = preferences?.getBoolean(RANDOM_KEY, true) ?: true
        set(value) {
            preferences?.edit { putBoolean(RANDOM_KEY, value) }
        }

    /** Shortest and longest video in seconds, null if there is no limit */
    data class LengthLimit(val min: Int?, val max: Int?) {
        val isEmpty get() = min == null && max == null

        /** Many sites only tell the length on the page of the video, those are never left out */
        fun fits(seconds: Int?): Boolean = seconds == null ||
                (min == null || seconds >= min) && (max == null || seconds <= max)
    }

    fun lengthsToJson(lengths: Map<String, LengthLimit>): String = JSONObject().apply {
        for ((label, limit) in lengths) if (!limit.isEmpty)
            put(label, JSONObject().put("minSeconds", limit.min).put("maxSeconds", limit.max))
    }.toString()

    fun lengthsFromJson(text: String): Map<String, LengthLimit> {
        val json = JSONObject(text)
        return json.keys().asSequence().associateWith { label ->
            val limit = json.getJSONObject(label)
            fun read(end: String) = limit.length(end)
                // Older versions saved minutes
                ?: (limit.optInt(end) * 60).takeIf { it > 0 }
            LengthLimit(read("min"), read("max"))
        }
    }

    @Volatile
    private var lengthCache: Map<String, LengthLimit>? = null

    /** The limits of single rows by their label, and with [ALL_ROWS] the one for all others */
    var lengths: Map<String, LengthLimit>
        get() = lengthCache
            ?: safe { preferences?.getString(LENGTHS_KEY, null)?.let { lengthsFromJson(it) } }
                .orEmpty().also { lengthCache = it }
        set(value) {
            lengthCache = value.filterValues { !it.isEmpty }
            preferences?.edit { putString(LENGTHS_KEY, lengthsToJson(value)) }
        }

    fun filterLength(label: String, videos: List<SearchResponse>): List<SearchResponse> {
        val limit = lengths[label] ?: lengths[ALL_ROWS] ?: return videos
        return videos.filter { limit.fits(SearchMetaStore[it]?.durationSeconds) }
    }

    private class Total(val text: String, val time: Long)

    /** How many videos every row has */
    private val totals = ConcurrentHashMap<String, Total>().apply {
        safe {
            val json = JSONObject(preferences?.getString(TOTALS_KEY, null) ?: return@safe)
            for (label in json.keys()) {
                val total = json.getJSONObject(label)
                put(label, Total(total.getString("text"), total.getLong("time")))
            }
        }
    }

    private val _totalsVersion = MutableLiveData(0)

    /** Changes when the title of a row has changed */
    val totalsVersion: LiveData<Int> get() = _totalsVersion

    fun titleOf(label: String): String = totals[label]?.let { "$label · ${it.text}" } ?: label

    /** Only the number of videos, null if it is not known yet */
    fun totalOf(label: String): String? = totals[label]?.text

    /** For rows that are not on the homepage */
    suspend fun findTotal(api: MainAPI, row: CustomHomeRow) {
        if (isTotalKnown(row)) return
        val first = withTimeoutOrNull(ROW_TIMEOUT_MS) { loadPage(api, row, 1) } ?: return
        val data = dataOf(api, row).ifBlank { return }
        saveTotal(row, SiteCategories.totalOf(api, row.category, data, first.items.size)
            ?: safeAsync { countPages(api, row) } ?: return)
    }

    private fun dataOf(api: MainAPI, row: CustomHomeRow) = row.link.ifBlank {
        api.mainPage.firstOrNull { it.name == row.category }?.data.orEmpty()
    }

    private fun isTotalKnown(row: CustomHomeRow) = totals[row.label]
        ?.let { System.currentTimeMillis() - it.time < TOTALS_AGE_MS } == true

    private val isAnnounced = AtomicBoolean()

    /** Many are found at about the same time, the titles are only drawn once for them */
    private fun announceTotals() {
        if (isAnnounced.getAndSet(true)) return
        ioSafe {
            delay(ANNOUNCE_MS)
            isAnnounced.set(false)
            _totalsVersion.postValue(totals.size + (0..1_000_000).random())
        }
    }

    @Synchronized
    private fun saveTotal(row: CustomHomeRow, text: String) {
        totals[row.label] = Total(text, System.currentTimeMillis())
        announceTotals()
        val json = JSONObject()
        for ((label, total) in totals)
            json.put(label, JSONObject().put("text", total.text).put("time", total.time))
        preferences?.edit { putString(TOTALS_KEY, json.toString()) }
    }

    private fun findTotal(api: MainAPI, row: CustomHomeRow, data: String, perPage: Int) {
        if (isTotalKnown(row)) return
        ioSafe {
            // The videos themselves are more important
            delay(TOTALS_DELAY_MS)
            val text = totalLimit.withPermit {
                SiteCategories.totalOf(api, row.category, data, perPage)
            } ?: countLimit.withPermit { safeAsync { countPages(api, row) } } ?: return@ioSafe
            saveTotal(row, text)
        }
    }

    private val totalLimit = Semaphore(2)
    private val countLimit = Semaphore(1)

    /** Needs many pages of the site, so it is only used if the site does not tell it */
    private suspend fun countPages(api: MainAPI, row: CustomHomeRow): String? {
        // If the site is too slow the whole count fails, as it would look like the last page
        suspend fun load(page: Int) = withTimeout(ROW_TIMEOUT_MS) {
            loadPage(api, row, page)
        }?.items.orEmpty().map { it.url }.toSet()

        val result = PageCounter.count { page ->
            // Never faster than somebody who scrolls
            delay(400)
            load(page).ifEmpty {
                // May have been just an error
                delay(1500)
                load(page)
            }
        } ?: return null
        return (if (result.isLimit) "" else "~") + SiteCategories.format(result.count) +
                if (result.isLimit) "+" else ""
    }

    /** Which page to load if a random row began with [first] and now needs its [page] */
    fun pageOf(page: Int, first: Int): Int = when {
        page == 1 -> first
        page <= first -> page - 1
        else -> page
    }

    /** Files of the plugins that the homepage needs, so that they can be loaded before all others */
    val files: List<String>
        get() = preferences?.getString(FILES_KEY, null)?.split("\n").orEmpty()

    fun saveFiles() {
        val new = sites.mapNotNull { getApiFromNameNull(it)?.sourcePlugin }.distinct()
        if (new.isNotEmpty() && new != files)
            preferences?.edit { putString(FILES_KEY, new.joinToString("\n")) }
    }

    /** Waits until the plugin is there, null if it is not installed */
    private suspend fun waitForSite(name: String): MainAPI? {
        while (true) {
            val isLast = PluginManager.loadedOnlinePlugins || PluginManager.isSafeMode()
            getApiFromNameNull(name)?.let { return it }
            if (isLast) return null
            delay(100)
        }
    }

    /** Some rows do not have so many pages, and on some sites they are a lot slower
     * @return The videos and the page they are from */
    private suspend fun loadAny(
        api: MainAPI, row: CustomHomeRow, page: Int
    ): Pair<SiteCategories.Videos?, Int> = coroutineScope {
        val random = async { withTimeoutOrNull(RANDOM_TIMEOUT_MS) { loadFirst(api, row, page) } }
        val fast = withTimeoutOrNull(PATIENCE_MS) { random.await() }
        if (fast != null) return@coroutineScope fast to page

        val plain = async { loadFirst(api, row, 1) }
        val (videos, isRandom) = select<Pair<SiteCategories.Videos?, Boolean>> {
            random.onAwait { it to true }
            plain.onAwait { it to false }
        }
        val result = when {
            videos != null -> videos to (if (isRandom) page else 1)
            isRandom -> plain.await() to 1
            else -> random.await() to page
        }
        coroutineContext.cancelChildren()
        result
    }

    private suspend fun loadFirst(api: MainAPI, row: CustomHomeRow, page: Int) =
        withContext(CoroutineName(FIRST_CARDS)) { loadPage(api, row, page) }

    private val preloads = HashMap<String, Job>()
    private val preloadLimit = Semaphore(PARALLEL)

    /** Loads the first videos and their covers as soon as a row is picked, so that they are there
     * when the homepage is */
    fun preload(api: MainAPI, row: CustomHomeRow) = synchronized(preloads) {
        if (row.label in preloads) return@synchronized
        preloads[row.label] = ioSafe {
            try {
                val videos = preloadLimit.withPermit {
                    withTimeoutOrNull(ROW_TIMEOUT_MS) { loadFirst(api, row, 1) }
                }?.items ?: return@ioSafe
                NextVideos.put(row.label, NextVideos.Row(videos, 1, true))
                val first = NextVideos.peek(row.label)?.videos.orEmpty().take(START_VIDEOS)
                context?.let { HomeStart.prepare(it, listOf(first), PRELOAD_COVERS_MS) }
            } finally {
                synchronized(preloads) { preloads.remove(row.label) }
            }
        }
    }

    /** Those that were picked just now, but never longer than [millis] */
    suspend fun awaitPreloads(labels: Collection<String>, millis: Long) {
        val jobs = synchronized(preloads) { labels.mapNotNull { preloads[it] } }
        if (jobs.isNotEmpty()) withTimeoutOrNull(millis) { jobs.joinAll() }
    }

    fun siteOf(label: String): String? = rows.firstOrNull { it.label == label }?.site

    val sites: List<String> get() = rows.map { it.site }.distinct()

    /** Plugins are loaded one by one after the start */
    val isLoaded: Boolean get() = sites.all { getApiFromNameNull(it) != null }

    fun toJson(rows: List<CustomHomeRow>): String = JSONArray().apply {
        rows.forEach { put(JSONObject().put("site", it.site).put("category", it.category).put("link", it.link)) }
    }.toString()

    fun fromJson(text: String): List<CustomHomeRow> {
        val json = JSONArray(text)
        return (0 until json.length()).mapNotNull { index ->
            val row = json.optJSONObject(index) ?: return@mapNotNull null
            val site = row.optString("site").ifBlank { return@mapNotNull null }
            CustomHomeRow(site, row.optString("category"), row.optString("link"))
            // Every row is found by its label
        }.distinctBy { it.label }
    }

    fun rowsOf(site: String, categories: List<String>): List<CustomHomeRow> =
        categories.filter { it.isNotBlank() }.distinct().ifEmpty { listOf("") }
            .map { CustomHomeRow(site, it) }

    /** Null if nothing was found */
    suspend fun loadPage(
        api: MainAPI, row: CustomHomeRow, page: Int
    ): SiteCategories.Videos? {
        if (row.link.isNotBlank())
            return SiteCategories.load(api, SiteCategory(row.category, row.link), page)
        val index = api.mainPage.indexOfFirst { it.name == row.category }
        // The site was changed and no longer has it
        if (index < 0) return null
        val result = APIRepository(api).getMainPage(page, index) as? Resource.Success
        val pages = result?.value?.filterNotNull() ?: return null
        val lists = pages.flatMap { it.items }
        val items = lists.flatMap { it.list }.distinctBy { it.url }
        if (items.isEmpty()) return null
        return SiteCategories.Videos(
            items, lists.any { it.isHorizontalImages }, pages.any { it.hasNext }
        )
    }

    /** @param isRandom Start every row somewhere else */
    fun createApi(isRandom: Boolean = this.isRandom): MainAPI = CustomHomeApi(rows, isRandom)

    private class CustomHomeApi(
        private val rows: List<CustomHomeRow>, private val isRandom: Boolean
    ) : MainAPI() {
        override var name = NAME
        override var lang = ""
        override val hasMainPage = true
        override val supportedTypes = emptySet<TvType>()
        override val getMainPageTimeoutMs: Long? = 240_000L
        override val mainPage = rows.map { MainPageData(it.label, it.label) }
        private val limit = Semaphore(PARALLEL)
        private val firstPages = ConcurrentHashMap<String, Int>()
        private val shown = ConcurrentHashMap<String, Set<String>>()

        /** What these began with was not loaded here but saved before, so for them the second page
         * is the first one that is asked for */
        private val saved: MutableSet<String> = ConcurrentHashMap.newKeySet()

        private fun placeOf(label: String, page: Int): Int {
            if (page == 1) saved -= label
            else if (!firstPages.containsKey(label)) saved += label
            return if (label in saved) page - 1 else page
        }

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
            val row = rows.firstOrNull { it.label == request.name } ?: return null
            val api = waitForSite(row.site) ?: return null
            val place = placeOf(row.label, page)
            val response = limit.withPermit {
                withTimeoutOrNull(ROW_TIMEOUT_MS) { loadRow(api, row, place) }
            }
            // Otherwise the end of the row would ask for the same page again and again
            if (response == null && page > 1)
                return newHomePageResponse(HomePageList(row.label, emptyList()), false)
            return response
        }

        private suspend fun loadRow(
            api: MainAPI, row: CustomHomeRow, page: Int
        ): HomePageResponse? {
            var first = firstPages[row.label] ?: 1
            var videos: SiteCategories.Videos? = null
            if (page == 1) {
                shown.remove(row.label)
                first = if (isRandom) randomPages.next(row.label) else 1
                if (first > 1) {
                    val any = loadAny(api, row, first)
                    videos = any.first ?: return null
                    if (any.second != first) randomPages.fail(row.label, first)
                    first = any.second
                }
                firstPages[row.label] = first
            }
            if (videos == null) videos = (if (page == 1 && isRandom) loadFirst(api, row, first)
            else loadPage(api, row, pageOf(page, first))) ?: return null

            // The same videos again if the site has moved them, or if it does not have pages
            val old = shown[row.label].orEmpty()
            var items = videos.items.filter { it.url !in old }
            var hasNext = videos.hasNext
            // The first page of a random row was in between and comes only once
            if (items.isEmpty() && page > 1 && hasNext) loadPage(api, row, page + 1)?.let { next ->
                items = next.items.filter { it.url !in old }
                hasNext = next.hasNext
            }
            // Pages without any video of the right length would look like the end of the row
            items = filterLength(row.label, items)
            var number = pageOf(page, first)
            while (items.size < START_VIDEOS && hasNext && number < pageOf(page, first) + LENGTH_PAGES &&
                (lengths[row.label] ?: lengths[ALL_ROWS]) != null
            ) {
                val next = loadPage(api, row, ++number) ?: break
                items = (items + filterLength(row.label, next.items.filter { it.url !in old }))
                    .distinctBy { it.url }
                hasNext = next.hasNext
            }
            if (isRandom) {
                var (new, seen) = SeenVideos.split(items.shuffled()) { it.url }
                if (page == 1 && hasNext && new.size < MIN_NEW) {
                    // The first one that has something is enough, as nothing is on screen yet
                    val others = List(EXTRA_PAGES) { randomPages.next(row.label) }.toSet() - first
                    val more = ArrayList<SiteCategories.Videos>()
                    withTimeoutOrNull(EXTRA_TIMEOUT_MS) {
                        val answers =
                            Channel<Pair<Int, SiteCategories.Videos?>>(others.size.coerceAtLeast(1))
                        val jobs = others.map { other ->
                            launch { answers.send(other to loadFirst(api, row, other)) }
                        }
                        for (index in jobs.indices) {
                            val (other, found) = answers.receive()
                            if (found == null) {
                                randomPages.fail(row.label, other)
                                continue
                            }
                            more += found
                            val all = (items + more.flatMap { it.items }).distinctBy { it.url }
                            if (SeenVideos.split(filterLength(row.label, all)) { it.url }
                                    .first.size >= MIN_NEW) break
                        }
                        jobs.forEach { it.cancel() }
                    }
                    items = filterLength(
                        row.label, (items + more.flatMap { it.items }).distinctBy { it.url }
                    )
                    val split = SeenVideos.split(items.shuffled()) { it.url }
                    new = split.first
                    seen = split.second
                }
                items = new + seen
            }
            shown[row.label] = old + items.map { it.url }

            if (page == 1) {
                val data = dataOf(api, row)
                if (data.isNotBlank()) findTotal(api, row, data, videos.items.size)
            }
            return newHomePageResponse(
                HomePageList(
                    row.label, items, videos.isHorizontal
                ),
                (items.isNotEmpty() || lengths.isNotEmpty() && page < 200) && (hasNext || page < first)
            )
        }
    }
}
