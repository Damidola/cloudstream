package com.lagradost.cloudstream3.ui.search

import android.content.Context
import android.os.SystemClock
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-memory + lightweight disk-snapshot preview cache of the exact tag-prioritized default category
 * of every site tile in empty Search, ensuring <=1s instant open across all plugins with zero black screen.
 */
object SitePreviewCache {

    internal const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
    internal const val DISK_CACHE_FILE = "plus_site_preview_cache.json"
    internal const val COVER_WAIT_MS = 1_800L
    internal const val REFRESH_AFTER_MS = 30_000L
    internal const val MAX_CONCURRENT_BG = 6
    private const val BG_START_DELAY_MS = 150L
    private const val FETCH_TIMEOUT_MS = 12_000L
    private const val FAILURE_BACKOFF_MS = 60_000L
    private const val MAX_DISK_ITEMS_PER_SITE = 16

    data class Entry(
        val siteName: String,
        val items: List<SearchResponse>,
        val lastPage: Int,
        val hasNext: Boolean,
        val fetchedAtMs: Long,
        val categoryKey: String = "",
        val mainPageIndex: Int = 0,
        val fromDisk: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = ConcurrentHashMap<String, Entry>()
    private val diskCache = ConcurrentHashMap<String, Entry>()
    @Volatile
    private var diskLoaded = false
    private val inFlight = HashMap<String, Deferred<Entry?>>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val unavailableCovers: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lock = Any()
    private val diskIoLock = Any()
    private val backgroundGate = Semaphore(MAX_CONCURRENT_BG)

    private var bgWarmJob: Job? = null
    private var bgTargets: List<String> = emptyList()
    private var bgGeneration = 0

    internal fun isFresh(
        fetchedAtMs: Long,
        nowMs: Long,
        ttlMs: Long = CACHE_TTL_MS,
    ): Boolean = fetchedAtMs >= 0L && nowMs >= fetchedAtMs && (nowMs - fetchedAtMs) < ttlMs

    internal fun putForTest(entry: Entry) {
        cache[entry.siteName] = entry
    }

    internal fun clear() {
        cache.clear()
        diskCache.clear()
        diskLoaded = false
        unavailableCovers.clear()
        Covers.clearSiteThumbnails()
    }

    private fun currentCategoryKeyFor(siteName: String): String? {
        val api = getApiFromNameNull(siteName) ?: return null
        return PluginSiteBrowserDialog.defaultCategoryFor(siteName, api)?.second?.data
    }

    fun getFresh(siteName: String, nowMs: Long = SystemClock.uptimeMillis()): Entry? {
        val entry = cache[siteName] ?: return null
        if (!isFresh(entry.fetchedAtMs, nowMs)) {
            cache.remove(siteName, entry)
            return null
        }
        val expectedKey = currentCategoryKeyFor(siteName)
        if (expectedKey != null && entry.categoryKey.isNotEmpty() && entry.categoryKey != expectedKey) {
            cache.remove(siteName, entry)
            return null
        }
        return entry
    }

    fun getFreshForCategory(
        siteName: String,
        categoryKey: String?,
        nowMs: Long = SystemClock.uptimeMillis(),
    ): Entry? {
        val entry = cache[siteName] ?: return null
        if (!isFresh(entry.fetchedAtMs, nowMs)) {
            cache.remove(siteName, entry)
            return null
        }
        if (categoryKey != null && entry.categoryKey.isNotEmpty() && entry.categoryKey != categoryKey) {
            return null
        }
        return entry
    }

    /** Returns a persisted disk snapshot for [siteName] matching [categoryKey] (if provided) for 0ms instant open. */
    fun getDiskSnapshot(
        context: Context,
        siteName: String,
        categoryKey: String? = currentCategoryKeyFor(siteName),
    ): Entry? {
        ensureDiskLoaded(context.filesDir)
        val entry = diskCache[siteName] ?: return null
        if (entry.items.isEmpty()) return null
        if (categoryKey != null && entry.categoryKey.isNotEmpty() && entry.categoryKey != categoryKey) {
            return null
        }
        return entry
    }

    fun hasDiskSnapshot(context: Context, siteName: String): Boolean =
        getDiskSnapshot(context, siteName) != null

    /** Local data only: never starts or waits for a network request. */
    fun getCached(context: Context, siteName: String): Entry? {
        val ram = getFresh(siteName)?.takeIf { it.items.isNotEmpty() }
        val disk = getDiskSnapshot(context, siteName)
        return preferredCached(ram, disk) { visibleCards(siteName, it).size }
    }

    internal fun preferredCached(
        ram: Entry?,
        disk: Entry?,
        visibleCount: (List<SearchResponse>) -> Int,
    ): Entry? {
        val memory = ram?.takeIf { it.items.isNotEmpty() }
        if (memory != null && visibleCount(memory.items) > 0) return memory
        return disk?.takeIf { it.items.isNotEmpty() } ?: memory
    }

    internal fun serializeDiskSnapshots(entries: Map<String, Entry>): String {
        val root = JSONObject()
        for ((site, entry) in entries) {
            if (entry.items.isEmpty()) continue
            val obj = JSONObject()
            obj.put("categoryKey", entry.categoryKey)
            obj.put("mainPageIndex", entry.mainPageIndex)
            obj.put("lastPage", entry.lastPage.coerceAtLeast(1))
            obj.put("hasNext", entry.hasNext)
            val arr = JSONArray()
            for (item in entry.items.take(MAX_DISK_ITEMS_PER_SITE)) {
                val itObj = JSONObject()
                itObj.put("name", item.name)
                itObj.put("url", item.url)
                itObj.put("apiName", item.apiName)
                if (!item.posterUrl.isNullOrBlank()) itObj.put("posterUrl", item.posterUrl)
                arr.put(itObj)
            }
            obj.put("items", arr)
            root.put(site, obj)
        }
        return root.toString()
    }

    internal fun deserializeDiskSnapshots(json: String): Map<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        if (json.isBlank()) return out
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return out
        val keys = root.keys()
        while (keys.hasNext()) {
            val site = keys.next()
            val obj = root.optJSONObject(site) ?: continue
            val arr = obj.optJSONArray("items") ?: continue
            val items = ArrayList<SearchResponse>(arr.length())
            for (i in 0 until arr.length()) {
                val itObj = arr.optJSONObject(i) ?: continue
                val name = itObj.optString("name", "")
                val url = itObj.optString("url", "")
                val apiName = itObj.optString("apiName", site)
                val poster = itObj.optString("posterUrl", "").takeIf { it.isNotBlank() }
                if (url.isNotBlank()) {
                    val stubApi = object : MainAPI() { override var name = apiName }
                    items.add(
                        stubApi.newMovieSearchResponse(name, url, TvType.NSFW, false) {
                            this.posterUrl = poster
                        }
                    )
                }
            }
            if (items.isNotEmpty()) {
                out[site] = Entry(
                    siteName = site,
                    items = items,
                    lastPage = obj.optInt("lastPage", 1).coerceAtLeast(1),
                    hasNext = obj.optBoolean("hasNext", true),
                    fetchedAtMs = 0L,
                    categoryKey = obj.optString("categoryKey", ""),
                    mainPageIndex = obj.optInt("mainPageIndex", 0),
                    fromDisk = true,
                )
            }
        }
        return out
    }

    private fun ensureDiskLoaded(filesDir: File) {
        if (diskLoaded) return
        synchronized(diskIoLock) {
            if (diskLoaded) return
            diskLoaded = true
            runCatching {
                val file = File(filesDir, DISK_CACHE_FILE)
                if (file.exists() && file.length() > 0L) {
                    val parsed = deserializeDiskSnapshots(file.readText())
                    diskCache.putAll(parsed)
                }
            }
        }
    }

    private fun persistDiskSnapshot(filesDir: File, entry: Entry) {
        val visible = visibleCards(entry.siteName, entry.items).take(MAX_DISK_ITEMS_PER_SITE)
        val toSave = if (visible.isNotEmpty()) visible else entry.items.take(MAX_DISK_ITEMS_PER_SITE)
        if (toSave.isEmpty()) return
        diskCache[entry.siteName] = entry.copy(items = toSave, fromDisk = true)
        scope.launch {
            synchronized(diskIoLock) {
                runCatching {
                    val json = serializeDiskSnapshots(diskCache)
                    val out = File(filesDir, DISK_CACHE_FILE)
                    val tmp = File(filesDir, "$DISK_CACHE_FILE.tmp")
                    tmp.writeText(json)
                    if (!tmp.renameTo(out)) {
                        out.writeText(json)
                        tmp.delete()
                    }
                }
            }
        }
    }

    internal fun targets(siteNames: List<String>): List<String> =
        siteNames.filter { it.isNotBlank() }.distinct()

    fun hasCategories(siteName: String): Boolean =
        getApiFromNameNull(siteName)?.mainPage?.isNotEmpty() == true

    private fun visibleCards(siteName: String, items: List<SearchResponse>): List<SearchResponse> =
        PluginSiteBrowserDialog.filterCards(
            items,
            SearchFilters().withDefaultsOf(PluginSearchSettings[siteName])
        )

    private fun coversOf(context: Context, siteName: String, items: List<SearchResponse>): List<Covers.Cover> {
        val width = (context.resources.displayMetrics.widthPixels - 8.toPx).coerceAtLeast(1)
        val size = SearchAdapter.coverSizeIn(width, PlusSettings.siteBrowserColumns.coerceAtLeast(1), false)
        return visibleCards(siteName, items)
            .take(PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS)
            .mapNotNull { Covers.of(it, size) }
    }

    /** True when the videos and all of their first covers are in memory for the current default category */
    fun isReady(context: Context, siteName: String): Boolean {
        val entry = getFresh(siteName) ?: return false
        if (synchronized(lock) { inFlight[siteName]?.isCompleted == false }) return false
        val visible = visibleCards(siteName, entry.items)
        if (visible.size < PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS && entry.hasNext) return false
        return coversOf(context, siteName, entry.items).all {
            it.url in unavailableCovers || Covers.isReady(context, it)
        }
    }

    /** Awaits an already running pre-warm for [siteName] if one is in flight, or returns cached entry. */
    suspend fun awaitInFlight(siteName: String): Entry? {
        val job = synchronized(lock) { inFlight[siteName] }
        if (job != null) {
            try {
                return job.await()
            } catch (e: CancellationException) {
                if (!job.isCancelled) throw e
                return getFresh(siteName)
            } catch (_: Throwable) {
                return getFresh(siteName)
            }
        }
        return getFresh(siteName)
    }

    /** Immediately starts (or joins) pre-warming, ahead of the background queue. */
    fun preWarmSite(context: Context, siteName: String) {
        if (siteName.isBlank()) return
        val appCtx = context.applicationContext ?: context
        launchFetchIfNeeded(appCtx, siteName)
    }

    suspend fun awaitWarm(context: Context, siteName: String, timeoutMs: Long = 2_500L): Entry? {
        val appCtx = context.applicationContext ?: context
        val job = launchFetchIfNeeded(appCtx, siteName) ?: return getFresh(siteName)
        return try {
            withTimeoutOrNull(timeoutMs) { job.await() } ?: getFresh(siteName)
        } catch (e: CancellationException) {
            kotlinx.coroutines.currentCoroutineContext().let {
                if (it[Job]?.isCancelled == true) throw e
            }
            getFresh(siteName)
        } catch (_: Throwable) {
            getFresh(siteName)
        }
    }

    /** Refresh content after a cached site has opened, without removing the displayed videos. */
    suspend fun refreshInBackground(context: Context, siteName: String): Entry? {
        val appCtx = context.applicationContext ?: context
        val existing = getFresh(siteName)
        if (existing != null && existing.items.isNotEmpty() && !isLoading(siteName) &&
            isFresh(existing.fetchedAtMs, SystemClock.uptimeMillis(), REFRESH_AFTER_MS)
        ) {
            // A cold open has just downloaded this category.
            return existing
        }
        val job = launchFetchIfNeeded(appCtx, siteName, force = true) ?: return getFresh(siteName)
        return try {
            job.await()
        } catch (e: CancellationException) {
            if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isCancelled == true) throw e
            getFresh(siteName)
        } catch (_: Throwable) {
            getFresh(siteName)
        }
    }

    fun isLoading(siteName: String): Boolean =
        synchronized(lock) { inFlight[siteName]?.isCompleted == false }

    @Volatile
    private var startupWarmStarted = false

    /**
     * Shortly after startup (once Home settles): loads the persisted disk snapshots into RAM on IO and
     * warms every site tile with [MAX_CONCURRENT_BG] parallel workers, so any site opens instantly.
     */
    fun warmFromStartup(context: Context, siteNames: () -> List<String>) {
        if (startupWarmStarted) return
        startupWarmStarted = true
        val appCtx = context.applicationContext ?: context
        scope.launch {
            ensureDiskLoaded(appCtx.filesDir)
            // Decode the saved covers of every snapshot so cached sites show all covers at once
            for (entry in diskCache.values.toList()) {
                runCatching {
                    val covers = coversOf(appCtx, entry.siteName, entry.items)
                    if (covers.isNotEmpty()) {
                        kotlinx.coroutines.coroutineScope {
                            covers.map { cover ->
                                async {
                                    withTimeoutOrNull(COVER_WAIT_MS) { Covers.prepareAll(appCtx, listOf(cover), COVER_WAIT_MS) }
                                    Covers.keepSiteThumbnail(appCtx, cover)
                                }
                            }.awaitAll()
                        }
                    }
                }
            }
            val names = runCatching { siteNames() }.getOrDefault(emptyList())
            if (names.isNotEmpty()) preWarmTopSites(appCtx, names)
        }
    }

    /** Progressively pre-warms all sites in the order of the user's tiles, four at a time. */
    fun preWarmTopSites(context: Context, siteNames: List<String>, maxCount: Int = Int.MAX_VALUE) {
        if (siteNames.isEmpty()) return
        val appCtx = context.applicationContext ?: context
        ensureDiskLoaded(appCtx.filesDir)
        val selected = targets(siteNames).take(maxCount.coerceAtLeast(0))
        synchronized(lock) {
            if (bgWarmJob?.isActive == true && bgTargets == selected) return
            bgWarmJob?.cancel()
            bgTargets = selected
            ++bgGeneration
            bgWarmJob = scope.launch {
                delay(BG_START_DELAY_MS)
                val next = AtomicInteger(0)
                coroutineScope {
                    repeat(minOf(MAX_CONCURRENT_BG, selected.size)) {
                        launch {
                            while (true) {
                                val index = next.getAndIncrement()
                                if (index >= selected.size) break
                                val siteName = selected[index]
                                if (!hasCategories(siteName)) continue
                                val failed = failedAt[siteName]
                                if (failed != null && SystemClock.uptimeMillis() - failed < FAILURE_BACKOFF_MS) continue
                                if (isReady(appCtx, siteName)) continue
                                backgroundGate.acquire()
                                val job = try {
                                    launchFetchIfNeeded(appCtx, siteName)
                                } catch (e: Throwable) {
                                    backgroundGate.release()
                                    throw e
                                }
                                try {
                                    job?.await()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Throwable) {
                                } finally {
                                    backgroundGate.release()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Stops the background queue; an already running fetch still finishes. */
    fun cancelBackgroundWarm() {
        synchronized(lock) {
            ++bgGeneration
            bgWarmJob?.cancel()
            bgWarmJob = null
            bgTargets = emptyList()
        }
    }

    private fun launchFetchIfNeeded(
        appCtx: Context,
        siteName: String,
        force: Boolean = false,
    ): Deferred<Entry?>? {
        synchronized(lock) {
            inFlight[siteName]?.let { if (!it.isCompleted) return it }
            if (!hasCategories(siteName)) return null
            if (!force && isReady(appCtx, siteName)) return null
            lateinit var deferred: Deferred<Entry?>
            deferred = scope.async(start = CoroutineStart.LAZY) {
                try {
                    val result = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                        val existing = getFresh(siteName)
                        if (!force && existing != null &&
                            (visibleCards(siteName, existing.items).size >= PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS ||
                                !existing.hasNext)
                        ) {
                            warmCovers(appCtx, existing)
                        } else {
                            fetchDefaultCategory(appCtx, siteName)
                        }
                    }
                    if (result == null) failedAt[siteName] = SystemClock.uptimeMillis()
                    else failedAt.remove(siteName)
                    result
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    failedAt[siteName] = SystemClock.uptimeMillis()
                    getFresh(siteName)
                }
            }
            inFlight[siteName] = deferred
            deferred.invokeOnCompletion {
                synchronized(lock) {
                    if (inFlight[siteName] === deferred) inFlight.remove(siteName)
                }
            }
            deferred.start()
            return deferred
        }
    }

    private suspend fun fetchDefaultCategory(appCtx: Context, siteName: String): Entry? {
        val api = getApiFromNameNull(siteName) ?: return null
        val (targetMainPageIdx, targetPage) = PluginSiteBrowserDialog.defaultCategoryFor(siteName, api)
            ?: return null
        val repo = APIRepository(api)
        val collected = ArrayList<SearchResponse>()
        val seenUrls = HashSet<String>()
        var page = 0
        var hasNext = true
        var unchangedPages = 0
        val startedCovers = HashSet<String>()

        var pagesFetched = 0
        while (hasNext && pagesFetched < SiteBrowserLoading.MAX_PAGES_PER_BATCH &&
            visibleCards(siteName, collected).size < PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS
        ) {
            pagesFetched++
            val nextPage = page + 1
            val res = try {
                repo.getMainPage(nextPage, targetMainPageIdx)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (res is Resource.Success) {
                val pages = res.value.filterNotNull()
                val newItems = pages.flatMap { it.items }.flatMap { it.list }
                var added = 0
                for (item in newItems) {
                    if (seenUrls.add(item.url)) {
                        collected.add(item)
                        added++
                    }
                }
                page = nextPage
                unchangedPages = if (added == 0) unchangedPages + 1 else 0
                hasNext = pages.any { it.hasNext } && unchangedPages < SiteBrowserLoading.MAX_UNCHANGED_PAGES
                coversOf(appCtx, siteName, collected).forEach { cover ->
                    if (startedCovers.add(cover.key)) Covers.prepare(appCtx, cover)
                }
            } else {
                hasNext = false
            }
        }

        if (collected.isEmpty()) return getFresh(siteName)
        val entry = Entry(
            siteName = siteName,
            items = collected,
            lastPage = page,
            hasNext = hasNext,
            fetchedAtMs = SystemClock.uptimeMillis(),
            categoryKey = targetPage.data,
            mainPageIndex = targetMainPageIdx,
            fromDisk = false,
        )
        // Publish the videos before waiting for thumbnails so the site can open immediately.
        cache[siteName] = entry
        persistDiskSnapshot(appCtx.filesDir, entry)
        return warmCovers(appCtx, entry)
    }

    private suspend fun warmCovers(appCtx: Context, entry: Entry): Entry {
        cache[entry.siteName] = entry
        try {
            val covers = coversOf(appCtx, entry.siteName, entry.items)
            if (covers.isNotEmpty()) {
                kotlinx.coroutines.coroutineScope {
                    covers.distinctBy { it.key }.map { cover ->
                        async { withTimeoutOrNull(COVER_WAIT_MS) { Covers.prepareAll(appCtx, listOf(cover), COVER_WAIT_MS) } }
                    }.awaitAll()
                }
                for (cover in covers) {
                    Covers.keepSiteThumbnail(appCtx, cover)
                }
                val late = covers.filter { !Covers.isReady(appCtx, it) }
                if (late.isNotEmpty()) scope.launch {
                    for (cover in late) launch {
                        Covers.prepareAll(appCtx, listOf(cover), 15_000L)
                        Covers.keepSiteThumbnail(appCtx, cover)
                        if (Covers.isReady(appCtx, cover)) unavailableCovers.remove(cover.url)
                    }
                }
            }
        } catch (e: CancellationException) {
            cache[entry.siteName] = entry
            throw e
        } finally {
            cache[entry.siteName] = entry
        }
        for (cover in coversOf(appCtx, entry.siteName, entry.items)) {
            if (Covers.isReady(appCtx, cover)) unavailableCovers.remove(cover.url)
            else unavailableCovers.add(cover.url)
        }
        return entry
    }
}
