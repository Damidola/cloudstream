package com.lagradost.cloudstream3.ui.search

import android.content.Context
import android.os.SystemClock
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.Covers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight in-memory preview cache for plugin site tiles on the empty Search screen.
 *
 * Pre-fetches page 1 (and up to [MAX_PREWARM_PAGES] pages until at least
 * [PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS] post-filter videos are collected) of a plugin's
 * first mainPage category and preloads the first 12 cover images so tapping a site tile opens
 * with covers ready almost instantaneously.
 *
 * Supports:
 * - [preWarmSite]: immediate high-priority pre-fetch triggered on ACTION_DOWN on a site tile.
 * - [preWarmTopSites]: low-priority background pre-warm (bounded concurrency = 2) while empty Search is open.
 * - [cancelBackgroundWarm]: cancels background warming when the user starts typing or leaves Search.
 */
object SitePreviewCache {

    internal const val CACHE_TTL_MS = 5L * 60L * 1000L
    private const val MAX_PREWARM_PAGES = 3
    private const val MAX_CONCURRENT_BG = 2
    private const val BG_START_DELAY_MS = 350L

    data class Entry(
        val siteName: String,
        val items: List<SearchResponse>,
        val lastPage: Int,
        val hasNext: Boolean,
        val fetchedAtMs: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = ConcurrentHashMap<String, Entry>()
    private val inFlight = ConcurrentHashMap<String, Deferred<Entry?>>()

    @Volatile
    private var bgWarmJob: Job? = null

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
    }

    fun getFresh(siteName: String, nowMs: Long = SystemClock.uptimeMillis()): Entry? {
        val entry = cache[siteName] ?: return null
        return if (isFresh(entry.fetchedAtMs, nowMs)) entry else {
            cache.remove(siteName, entry)
            null
        }
    }

    /** Awaits an already running pre-warm for [siteName] if one is in flight, or returns cached entry. */
    suspend fun awaitInFlight(siteName: String): Entry? {
        getFresh(siteName)?.let { return it }
        val job = inFlight[siteName] ?: return null
        return runCatching { job.await() }.getOrNull()
    }

    /**
     * Immediately starts (or joins) pre-warming [siteName]'s first category + first 12 covers.
     * Safe to call on ACTION_DOWN of a site tile.
     */
    fun preWarmSite(context: Context, siteName: String) {
        if (siteName.isBlank()) return
        if (getFresh(siteName) != null) return
        val appCtx = context.applicationContext ?: context
        launchFetchIfNeeded(appCtx, siteName)
    }

    /**
     * Silently pre-warms the top [maxCount] visible site tiles in low-priority background
     * with bounded concurrency ([MAX_CONCURRENT_BG] at a time) while the empty Search grid is open.
     */
    fun preWarmTopSites(context: Context, siteNames: List<String>, maxCount: Int = 6) {
        if (siteNames.isEmpty()) return
        val appCtx = context.applicationContext ?: context
        val targets = siteNames.distinct().take(maxCount)
        bgWarmJob?.cancel()
        bgWarmJob = scope.launch {
            delay(BG_START_DELAY_MS)
            val gate = Semaphore(MAX_CONCURRENT_BG)
            for (siteName in targets) {
                if (getFresh(siteName) != null) continue
                gate.acquire()
                launch {
                    try {
                        launchFetchIfNeeded(appCtx, siteName).await()
                    } finally {
                        gate.release()
                    }
                }
            }
        }
    }

    fun cancelBackgroundWarm() {
        bgWarmJob?.cancel()
        bgWarmJob = null
    }

    private fun launchFetchIfNeeded(appCtx: Context, siteName: String): Deferred<Entry?> {
        inFlight[siteName]?.let { existing ->
            if (existing.isActive) return existing
        }
        val deferred = scope.async {
            try {
                fetchFirstCategory(appCtx, siteName)
            } finally {
                inFlight.remove(siteName)
            }
        }
        val prev = inFlight.putIfAbsent(siteName, deferred)
        if (prev != null && prev.isActive) {
            deferred.cancel()
            return prev
        }
        return deferred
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
            PluginSiteBrowserDialog.filterCards(collected, SearchFilters()).size < PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS
        ) {
            fetched++
            val nextPage = page + 1
            val res = runCatching {
                repo.getMainPage(nextPage, 0)
            }.getOrNull()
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

        if (collected.isEmpty()) return null
        val entry = Entry(
            siteName = siteName,
            items = collected,
            lastPage = page,
            hasNext = hasNext,
            fetchedAtMs = SystemClock.uptimeMillis(),
        )
        cache[siteName] = entry

        // Warm the first 12 filtered covers in memory/disk cache so opening the tile shows zero black boxes
        val filtered = PluginSiteBrowserDialog.filterCards(collected, SearchFilters())
            .take(PluginSiteBrowserDialog.MIN_VISIBLE_VIDEOS)
        if (filtered.isNotEmpty()) {
            val cols = 3
            val coverW = (appCtx.resources.displayMetrics.widthPixels / cols).coerceIn(180, 480)
            val coverH = (coverW * 9) / 16
            val toWarm = filtered.mapNotNull { Covers.of(it, coverW to coverH) }
            if (toWarm.isNotEmpty()) {
                runCatching { Covers.prepareAll(appCtx, toWarm, 2_500L) }
            }
        }
        return entry
    }
}
