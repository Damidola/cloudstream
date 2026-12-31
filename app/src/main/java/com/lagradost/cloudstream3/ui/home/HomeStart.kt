package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.StopWords
import com.lagradost.cloudstream3.ui.search.LengthStore
import com.lagradost.cloudstream3.ui.search.PluginSearchSettings
import com.lagradost.cloudstream3.utils.CoverMemory.compactCover
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.ImageLoader
import com.lagradost.cloudstream3.utils.ImageLoader.isPictureSaved
import com.lagradost.cloudstream3.utils.KeptPictures
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The first videos of the homepage and their covers are read while the app is still starting, so
 * that the first thing on screen is the whole homepage. */
object HomeStart {
    /** More rows are not on screen */
    const val ROWS = 4
    private const val FIRST_ROW_COVERS = 4
    private const val KEPT_ROWS = 6
    private const val WARM_MS = 1_200L
    private const val WAIT_MS = 1_500L
    private const val HERO_WARM_MS = 1_200L

    /** The logo never stays longer than this because of the homepage */
    private const val HOLD_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var videos: Deferred<Map<String, NextVideos.Row>>? = null
    private var isStarted = false

    /** The rows are on screen */
    @Volatile
    var isShown = false

    /** The top hero banner drawable is ready (or hero is disabled/empty) */
    @Volatile
    var isHeroReady = false

    private const val LAST_HERO_KEY = "plus_last_home_hero"

    /** The hero shown last time, kept across restarts and updates so the next launch picks another */
    fun lastHeroUrl(): String? = runCatching {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(
            com.lagradost.cloudstream3.CloudStreamApp.context ?: return null
        ).getString(LAST_HERO_KEY, null)
    }.getOrNull()

    fun rememberHeroUrl(url: String?) {
        if (url.isNullOrBlank()) return
        runCatching {
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(
                com.lagradost.cloudstream3.CloudStreamApp.context ?: return
            )
            prefs.edit().putString(LAST_HERO_KEY, url).apply()
        }
    }

    /** Drops the hero shown last time when there is another candidate */
    internal fun <T> withoutLastHero(candidates: List<T>, lastUrl: String?, urlOf: (T) -> String): List<T> {
        if (lastUrl == null || candidates.size <= 1) return candidates
        val rest = candidates.filter { urlOf(it) != lastUrl }
        return rest.ifEmpty { candidates }
    }

    /** Hero video URL pre-picked and decoded during cold start so HomeViewModel shows it instantly */
    @Volatile
    private var preparedHeroUrl: String? = null

    @Synchronized
    fun begin(context: Context) {
        // Also when the app was closed but is still in the memory
        if (isStarted && !isShown) return
        isStarted = true
        isShown = false
        isHeroReady = false
        preparedHeroUrl = null
        val app = context.applicationContext
        videos = scope.async {
            scope.launch { LengthStore.read() }
            val names = CustomHome.rows.map { it.label }
            if (names.isEmpty()) return@async emptyMap()
            HomeChildItemAdapter.updatePosterSize(app)
            NextVideos.loadStart(names).also { warm(app, names, it) }
        }
    }

    @Synchronized
    private fun next() = videos.also { videos = null }

    /** Only the first time, null if there is nothing or if it takes too long */
    suspend fun take(): Map<String, NextVideos.Row>? =
        next()?.let { withTimeoutOrNull(WAIT_MS) { it.await() } }?.ifEmpty { null }

    @Synchronized
    fun takePreparedHeroUrl(): String? = preparedHeroUrl.also { preparedHeroUrl = null }

    fun heroReady(context: Context, url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        if (com.lagradost.cloudstream3.utils.HomeThumbCache.getBitmap(url) != null) return true
        return SingletonImageLoader.get(context.applicationContext)
            .memoryCache?.get(MemoryCache.Key(url)) != null
    }

    fun isHeroSavedOnDisk(context: Context, url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val app = context.applicationContext
        return com.lagradost.cloudstream3.utils.HomeThumbCache.hasOnDisk(app, url) ||
            KeptPictures.fileOf(url)?.exists() == true || app.isPictureSaved(url)
    }

    /** Decodes the hero banner into Coil's RAM cache under [url] using the same settings as HomeScrollAdapter */
    suspend fun warmHero(
        context: Context,
        url: String?,
        headers: Map<String, String>?,
        millis: Long = HERO_WARM_MS,
        isOnline: Boolean = true
    ): Boolean {
        if (url.isNullOrBlank()) return false
        val app = context.applicationContext
        if (heroReady(app, url)) return true
        val heroW = app.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val heroH = (heroW * 9 / 16).coerceAtLeast(1)
        val data: Any = KeptPictures.fileOf(url)?.takeIf { it.exists() } ?: url
        val req = ImageRequest.Builder(app)
            .data(data)
            .httpHeaders(ImageLoader.headersOf(headers))
            .size(heroW, heroH)
            .scale(Scale.FILL)
            .precision(Precision.INEXACT)
            .compactCover()
            .memoryCacheKey(url)
            .crossfade(false)
            .networkCachePolicy(if (isOnline) CachePolicy.ENABLED else CachePolicy.DISABLED)
            .build()
        withTimeoutOrNull(millis) {
            SingletonImageLoader.get(app).execute(req)
        }
        return heroReady(app, url)
    }

    /** Orders hero candidates so a pre-warmed or already-cached candidate comes first (still random among ready ones) */
    internal fun <T> prioritizeHeroCandidates(
        candidates: List<T>,
        preparedUrl: String?,
        urlOf: (T) -> String,
        isReady: (T) -> Boolean,
        isOnDisk: (T) -> Boolean
    ): List<T> {
        if (candidates.size <= 1) return candidates
        val prepared = preparedUrl?.let { target -> candidates.firstOrNull { urlOf(it) == target } }
        val inRam = ArrayList<T>()
        val onDisk = ArrayList<T>()
        val remote = ArrayList<T>()
        for (item in candidates) {
            if (prepared != null && urlOf(item) == preparedUrl) continue
            when {
                isReady(item) -> inRam += item
                isOnDisk(item) -> onDisk += item
                else -> remote += item
            }
        }
        val result = ArrayList<T>(candidates.size)
        if (prepared != null) result += prepared
        result += inRam
        result += onDisk
        result += remote
        return result
    }

    private fun pickColdStartHero(context: Context, videos: List<SearchResponse>): SearchResponse? {
        val eligible = withoutLastHero(
            HiddenVideos.filter(videos)
                .distinctBy { it.url }
                .filter { !it.posterUrl.isNullOrBlank() }
                .filterNot { item ->
                    StopWords.addedFor(item.apiName)
                        .any { w -> w.isNotBlank() && item.name.contains(w, ignoreCase = true) }
                }
                .shuffled(),
            lastHeroUrl()
        ) { it.url }
        if (eligible.isEmpty()) return null
        val ordered = prioritizeHeroCandidates(
            candidates = eligible,
            preparedUrl = null,
            urlOf = { it.url },
            isReady = { heroReady(context, it.posterUrl) },
            isOnDisk = { isHeroSavedOnDisk(context, it.posterUrl) }
        )
        return ordered.firstOrNull()
    }

    /** @param names The rows from top to bottom */
    suspend fun warm(context: Context, names: List<String>, rows: Map<String, NextVideos.Row>) {
        val app = context.applicationContext
        if (HomeChildItemAdapter.minPosterSize <= 0) HomeChildItemAdapter.updatePosterSize(app)

        val allOrderedRows = names.mapNotNull { rows[it]?.videos?.takeIf { v -> v.isNotEmpty() } }
        val firstRowVideos = allOrderedRows.firstOrNull().orEmpty()
        val firstRowHoriz = isHorizontalRow(firstRowVideos)
        val firstRowCovers = firstRowVideos.take(FIRST_ROW_COVERS).mapNotNull { coverOf(it, firstRowHoriz) }
        val allOtherRowCovers = allOrderedRows.drop(1).flatMap { vids ->
            val horiz = isHorizontalRow(vids)
            vids.take(3).mapNotNull { coverOf(it, horiz) }
        }

        val heroCandidate = if (PlusSettings.randomOnHome && PluginSearchSettings[CustomHome.NAME].randomOnHome) {
            val allVideos = names.flatMap { rows[it]?.videos.orEmpty() }
            pickColdStartHero(app, allVideos)?.also { preparedHeroUrl = it.url }
        } else {
            isHeroReady = true
            null
        }

        // Only block cold start for the 4 immediately visible images (hero + first 3 cards of row 1)
        // with a tight 650ms budget so Home renders immediately and never times out the splash into a blank screen.
        val topBudgetMs = 650L
        withTimeoutOrNull(topBudgetMs) {
            coroutineScope {
                val firstJob = async {
                    if (firstRowCovers.isNotEmpty()) {
                        Covers.prepareAll(app, firstRowCovers.take(3), topBudgetMs, isOnline = false)
                        val missingFirstThree = firstRowCovers.take(3).filter { !Covers.isReady(app, it) }
                        if (missingFirstThree.isNotEmpty()) {
                            Covers.prepareAll(app, missingFirstThree, topBudgetMs, isOnline = true)
                        }
                    }
                }
                val heroJob = async {
                    val heroUrl = heroCandidate?.posterUrl
                    if (!heroUrl.isNullOrBlank()) {
                        val readyFromDisk = warmHero(app, heroUrl, heroCandidate.posterHeaders, topBudgetMs, isOnline = false)
                        if (!readyFromDisk) {
                            warmHero(app, heroUrl, heroCandidate.posterHeaders, topBudgetMs, isOnline = true)
                        }
                    }
                }
                firstJob.await()
                heroJob.await()
            }
        }
        // Warm remaining cards of row 1 AND the first 3 covers of ALL categories in priority order
        if (firstRowCovers.size > 3 || allOtherRowCovers.isNotEmpty()) {
            scope.launch {
                val bgCovers = firstRowCovers.drop(3) + allOtherRowCovers
                // First pass: decode any disk-cached covers immediately
                Covers.prepareAll(app, bgCovers, WARM_MS, isOnline = false)
                // Second pass: fetch missing covers in small top-to-bottom batches so top categories appear first
                val missing = bgCovers.filter { !Covers.isReady(app, it) }
                for (batch in missing.chunked(6)) {
                    Covers.prepareAll(app, batch, 2_000L, isOnline = true)
                }
            }
        }
    }

    /** Persists the hero and top-row covers in filesDir/plus_pictures/home so cold starts and app updates never miss */
    fun keepHomeCovers(
        context: Context,
        heroUrl: String?,
        rows: List<List<SearchResponse>>,
        nextRows: List<List<SearchResponse>> = emptyList()
    ) {
        if (PlusSettings.incognito) return
        val app = context.applicationContext
        val urls = LinkedHashSet<String>()
        if (!heroUrl.isNullOrBlank()) urls += heroUrl
        for (row in rows.take(KEPT_ROWS)) {
            for (card in row.take(FIRST_ROW_COVERS)) {
                card.posterUrl?.takeIf { it.isNotBlank() }?.let { urls += it }
            }
        }
        for (row in nextRows.take(KEPT_ROWS)) {
            for (card in row.take(FIRST_ROW_COVERS)) {
                card.posterUrl?.takeIf { it.isNotBlank() }?.let { urls += it }
            }
        }
        if (urls.isEmpty()) return
        val cardEntries = ArrayList<Pair<String, Map<String, String>?>>()
        for (row in rows.take(KEPT_ROWS)) {
            for (card in row.take(FIRST_ROW_COVERS)) {
                card.posterUrl?.takeIf { it.isNotBlank() }?.let { cardEntries += it to card.posterHeaders }
            }
        }
        for (row in nextRows.take(KEPT_ROWS)) {
            for (card in row.take(FIRST_ROW_COVERS)) {
                card.posterUrl?.takeIf { it.isNotBlank() }?.let { cardEntries += it to card.posterHeaders }
            }
        }
        com.lagradost.cloudstream3.utils.HomeThumbCache.keepAndWarm(
            context = app,
            heroUrl = heroUrl,
            heroHeaders = null,
            cardEntries = cardEntries
        )
        scope.launch {
            KeptPictures.keep(app, "home", urls, isOnly = true)
        }
    }

    internal fun isHorizontalRow(videos: List<SearchResponse>): Boolean =
        videos.isNotEmpty() && videos.all { it.type == com.lagradost.cloudstream3.TvType.NSFW }

    /** Waits until the rows have the covers of their first videos, using exact orientation sizes */
    suspend fun prepare(context: Context, rows: List<List<SearchResponse>>, millis: Long) {
        val app = context.applicationContext
        if (HomeChildItemAdapter.minPosterSize <= 0) HomeChildItemAdapter.updatePosterSize(app)
        val covers = rows.flatMap { vids ->
            val horiz = isHorizontalRow(vids)
            vids.take(START_VIDEOS).mapNotNull { coverOf(it, horiz) }
        }
        Covers.prepareAll(app, covers, millis)
    }

    /** Preloads the first [cardsPerRow] covers of [rows] using each row's exact isHorizontalImages flag */
    suspend fun prepareHomeLists(
        context: Context,
        rows: List<com.lagradost.cloudstream3.HomePageList>,
        millis: Long,
        cardsPerRow: Int = 3
    ) {
        if (rows.isEmpty()) return
        val app = context.applicationContext
        if (HomeChildItemAdapter.minPosterSize <= 0) HomeChildItemAdapter.updatePosterSize(app)
        val covers = rows.flatMap { row ->
            row.list.take(cardsPerRow).mapNotNull { coverOf(it, row.isHorizontalImages) }
        }
        Covers.prepareAll(app, covers, millis)
    }

    /** Background top-to-bottom preloader for the first 3 covers of ALL Home categories */
    fun prepareAllCategoriesAsync(
        context: Context,
        rows: List<com.lagradost.cloudstream3.HomePageList>,
        cardsPerRow: Int = 3
    ) {
        if (rows.isEmpty()) return
        val app = context.applicationContext
        scope.launch {
            if (HomeChildItemAdapter.minPosterSize <= 0) HomeChildItemAdapter.updatePosterSize(app)
            val covers = rows.flatMap { row ->
                row.list.take(cardsPerRow).mapNotNull { coverOf(it, row.isHorizontalImages) }
            }.distinctBy { it.key }
            for (batch in covers.chunked(6)) {
                val missing = batch.filter { !Covers.isReady(app, it) }
                if (missing.isNotEmpty()) {
                    Covers.prepareAll(app, missing, 2_000L, isOnline = true)
                }
            }
        }
    }

    /** Warms off-screen row covers in the background without holding up the visible screen */
    fun prepareAsync(context: Context, rows: List<List<SearchResponse>>, millis: Long) {
        if (rows.isEmpty()) return
        val app = context.applicationContext
        scope.launch { prepare(app, rows, millis) }
    }

    /** Puts the covers of the first videos of these rows on the disk, without the memory */
    suspend fun save(context: Context, rows: List<List<SearchResponse>>, millis: Long) {
        val covers = rows.flatMap { vids ->
            val horiz = isHorizontalRow(vids)
            vids.take(START_VIDEOS).mapNotNull { coverOf(it, horiz) }
        }
        Covers.saveAll(context, covers, millis)
    }

    internal fun coverOf(card: SearchResponse, isHorizontal: Boolean = false) = coverOf(
        card,
        if (isHorizontal) HomeChildItemAdapter.maxPosterSize to HomeChildItemAdapter.minPosterSize
        else HomeChildItemAdapter.minPosterSize to HomeChildItemAdapter.maxPosterSize
    )

    internal fun coverOf(card: SearchResponse, size: Pair<Int, Int>) = Covers.of(
        card, size, highQuality = false
    )

    internal fun shouldHoldSplash(
        shown: Boolean,
        heroReady: Boolean,
        waitingCovers: Boolean,
        elapsedMs: Long
    ): Boolean = (!shown || !heroReady || waitingCovers) && elapsedMs < HOLD_MS

    /** Draws nothing until the homepage is there, it would be empty for a moment otherwise */
    fun hold(root: View) {
        if (isShown && isHeroReady) return
        val start = SystemClock.uptimeMillis()
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (shouldHoldSplash(
                        shown = isShown,
                        heroReady = isHeroReady,
                        waitingCovers = Covers.isWaiting(),
                        elapsedMs = SystemClock.uptimeMillis() - start
                    )
                ) return false
                root.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }
}
