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
import kotlinx.coroutines.delay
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
    private var videos: Deferred<Map<String, List<SearchResponse>>>? = null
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
            LengthStore.read()
            val names = CustomHome.rows.map { it.label }
            if (names.isEmpty()) return@async emptyMap()
            HomeChildItemAdapter.updatePosterSize(app)
            NextVideos.loadStart().also { warm(app, names, it) }
        }
    }

    @Synchronized
    private fun next() = videos.also { videos = null }

    /** Only the first time, null if there is nothing or if it takes too long */
    suspend fun take(): Map<String, List<SearchResponse>>? =
        next()?.let { withTimeoutOrNull(WAIT_MS) { it.await() } }?.ifEmpty { null }

    /** @param names The rows from top to bottom */
    suspend fun warm(context: Context, names: List<String>, rows: Map<String, List<SearchResponse>>) {
        Covers.prepareAll(
            context, names.take(ROWS).flatMap { rows[it].orEmpty().take(START_VIDEOS) }
                .mapNotNull(::coverOf), WARM_MS, isOnline = false
        )
    }

    /** Waits until the rows on screen have the covers of their first videos, but never longer than
     * [millis]. All others come after them. */
    suspend fun prepare(
        context: Context, rows: List<List<SearchResponse>>, others: List<List<SearchResponse>>,
        millis: Long
    ) {
        for (video in rows.flatten() + others.flatten()) coverOf(video)?.let { Covers.prepare(context, it) }
        withTimeoutOrNull(millis) {
            while (rows.any { row ->
                    row.count { isReady(context, it) } < minOf(START_VIDEOS, row.size)
                }) delay(20)
        }
    }

    fun coverOf(card: SearchResponse) = Covers.of(
        card, HomeChildItemAdapter.minPosterSize to HomeChildItemAdapter.maxPosterSize
    )

    /** It can be on screen without a hole in the place of its cover */
    fun isReady(context: Context, card: SearchResponse) =
        coverOf(card)?.let { Covers.isReady(context, it) } ?: true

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
