package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.search.LengthStore
import com.lagradost.cloudstream3.utils.Covers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The first videos of the homepage and their covers are read while the app is still starting, so
 * that the first thing on screen is the whole homepage. */
object HomeStart {
    /** More rows are not on screen */
    const val ROWS = 4
    private const val WARM_MS = 600L
    private const val WAIT_MS = 800L

    /** The logo never stays longer than this because of the homepage */
    private const val HOLD_MS = 1_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var videos: Deferred<Map<String, NextVideos.Row>>? = null
    private var isStarted = false

    /** The rows are on screen */
    @Volatile
    var isShown = false

    @Synchronized
    fun begin(context: Context) {
        // Also when the app was closed but is still in the memory
        if (isStarted && !isShown) return
        isStarted = true
        isShown = false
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

    /** @param names The rows from top to bottom */
    suspend fun warm(context: Context, names: List<String>, rows: Map<String, NextVideos.Row>) {
        Covers.prepareAll(
            context, names.take(ROWS).flatMap { rows[it]?.videos.orEmpty().take(START_VIDEOS) }
                .mapNotNull(::coverOf), WARM_MS, isOnline = false
        )
    }

    /** Waits until the rows have the covers of their first videos, but never longer than [millis] */
    suspend fun prepare(context: Context, rows: List<List<SearchResponse>>, millis: Long) =
        Covers.prepareAll(
            context, rows.flatMap { it.take(START_VIDEOS) }.mapNotNull(::coverOf), millis
        )

    /** Warms off-screen row covers in the background without holding up the visible screen */
    fun prepareAsync(context: Context, rows: List<List<SearchResponse>>, millis: Long) {
        if (rows.isEmpty()) return
        val app = context.applicationContext
        scope.launch { prepare(app, rows, millis) }
    }

    /** Puts the covers of the first videos of these rows on the disk, without the memory */
    suspend fun save(context: Context, rows: List<List<SearchResponse>>, millis: Long) =
        Covers.saveAll(
            context, rows.flatMap { it.take(START_VIDEOS) }.mapNotNull(::coverOf), millis
        )

    private fun coverOf(card: SearchResponse) = Covers.of(
        card, HomeChildItemAdapter.minPosterSize to HomeChildItemAdapter.maxPosterSize, highQuality = true
    )

    /** Draws nothing until the homepage is there, it would be empty for a moment otherwise */
    fun hold(root: View) {
        if (isShown) return
        val start = SystemClock.uptimeMillis()
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if ((!isShown || Covers.isWaiting()) &&
                    SystemClock.uptimeMillis() - start < HOLD_MS
                ) return false
                root.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }
}
