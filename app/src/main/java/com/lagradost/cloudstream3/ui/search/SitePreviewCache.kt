package com.lagradost.cloudstream3.ui.search

import android.content.Context
import android.os.SystemClock
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** In-memory previews of the first category of every site tile in empty Search. */
object SitePreviewCache {

    // Keep completed previews for the session; navigating away never removes them
    internal const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
    private const val MAX_PREWARM_PAGES = 4
    private const val MAX_CONCURRENT_BG = 3
    private const val BG_START_DELAY_MS = 350L
    private const val FETCH_TIMEOUT_MS = 15_000L
    private const val FAILURE_BACKOFF_MS = 60_000L

    data class Entry(
        val siteName: String,
        val items: List<SearchResponse>,
        val lastPage: Int,
        val hasNext: Boolean,
        val fetchedAtMs: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = ConcurrentHashMap<String, Entry>()
    private val inFlight = HashMap<String, Deferred<Entry?>>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val unavailableCovers: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lock = Any()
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
        unavailableCovers.clear()
        Covers.clearSiteThumbnails()
    }

    fun getFresh(siteName: String, nowMs: Long = SystemClock.uptimeMillis()): Entry? {
        val entry = cache[siteName] ?: return null
        return if (isFresh(entry.fetchedAtMs, nowMs)) entry else {
            cache.remove(siteName, entry)
            null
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

    /** True when the videos and all of their first covers are in memory */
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

    suspend fun awaitWarm(context: Context, siteName: String, timeoutMs: Long = 4_000L): Entry? {
        val appCtx = context.applicationContext ?: context
        val job = launchFetchIfNeeded(appCtx, siteName) ?: return getFresh(siteName)
        return try {
            withTimeoutOrNull(timeoutMs) { job.await() } ?: getFresh(siteName)
        } catch (e: CancellationException) {
            // Only this waiter was cancelled, or the shared fetch was cancelled
            kotlinx.coroutines.currentCoroutineContext().let {
                if (it[Job]?.isCancelled == true) throw e
            }
            getFresh(siteName)
        } catch (_: Throwable) {
            getFresh(siteName)
        }
    }

    fun isLoading(siteName: String): Boolean =
        synchronized(lock) { inFlight[siteName]?.isCompleted == false }

    /** Progressively pre-warms all sites in the order of the user's tiles, three at a time. */
    fun preWarmTopSites(context: Context, siteNames: List<String>, maxCount: Int = Int.MAX_VALUE) {
        if (siteNames.isEmpty()) return
        val appCtx = context.applicationContext ?: context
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
                                } catch (t: Throwable) {
                                    backgroundGate.release()
                                    throw t
                                }
                                if (job == null) {
                                    backgroundGate.release()
                                    continue
                                }
                                // The permit belongs to the fetch itself: leaving Search stops the
                                // queue, but a fetch already running may finish and keep its result.
                                job.invokeOnCompletion { backgroundGate.release() }
                                try {
                                    job.await()
                                } catch (e: CancellationException) {
                                    if (!job.isCancelled) throw e
                                } catch (_: Throwable) {
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Stops starting new background work. Completed entries and running fetches are kept. */
    fun cancelBackgroundWarm() {
        synchronized(lock) {
            bgWarmJob?.cancel()
            bgWarmJob = null
            bgTargets = emptyList()
            ++bgGeneration
        }
    }

    private fun launchFetchIfNeeded(appCtx: Context, siteName: String): Deferred<Entry?>? {
        synchronized(lock) {
            inFlight[siteName]?.let { if (!it.isCompleted) return it }
            if (!hasCategories(siteName)) return null
            if (isReady(appCtx, siteName)) return null
            lateinit var deferred: Deferred<Entry?>
            deferred = scope.async(start = CoroutineStart.LAZY) {
                try {
                    val result = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                        val existing = getFresh(siteName)
                        if (existing != null &&
                            (visibleCards(siteName, existing.items).size >= PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS ||
                                !existing.hasNext)
                        ) {
                            warmCovers(appCtx, existing)
                        } else {
                            fetchFirstCategory(appCtx, siteName)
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

    private suspend fun fetchFirstCategory(appCtx: Context, siteName: String): Entry? {
        val api = getApiFromNameNull(siteName) ?: return null
        if (api.mainPage.isEmpty()) return null
        val repo = APIRepository(api)
        val collected = ArrayList<SearchResponse>()
        val seenUrls = HashSet<String>()
        var page = 0
        var hasNext = true
        var fetched = 0

        while (fetched < MAX_PREWARM_PAGES && hasNext &&
            visibleCards(siteName, collected).size < PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS
        ) {
            fetched++
            val nextPage = page + 1
            val res = try {
                repo.getMainPage(nextPage, 0)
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
                hasNext = added > 0 && pages.any { it.hasNext }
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
        )
        // Publish only after the covers have been prepared
        return warmCovers(appCtx, entry)
    }

    private suspend fun warmCovers(appCtx: Context, entry: Entry): Entry {
        try {
            val covers = coversOf(appCtx, entry.siteName, entry.items)
            if (covers.isNotEmpty()) {
                Covers.prepareAll(appCtx, covers, 4_000L)
                for (cover in covers) {
                    Covers.keepSiteThumbnail(appCtx, cover)
                }
            }
        } catch (e: CancellationException) {
            // Even if the overall timeout hit, keep the videos already fetched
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
