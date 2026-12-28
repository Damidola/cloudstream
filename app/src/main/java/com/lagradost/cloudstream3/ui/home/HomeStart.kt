package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.search.LengthStore
import com.lagradost.cloudstream3.utils.ImageLoader.warmCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** The first videos of the homepage and their covers are read while the app is still starting, so
 * that the first thing on screen is the whole homepage. */
object HomeStart {
    /** More rows are not on screen */
    private const val ROWS = 4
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
        if (isStarted) return
        isStarted = true
        val app = context.applicationContext
        videos = scope.async {
            LengthStore.read()
            val names = CustomHome.rows.map { it.label }
            if (names.isEmpty() || !CustomHome.isRandom) return@async emptyMap()
            HomeChildItemAdapter.updatePosterSize(app)
            NextVideos.load().also { warm(app, names, it) }
        }
    }

    @Synchronized
    private fun next() = videos.also { videos = null }

    /** Only the first time, null if there is nothing or if it takes too long */
    suspend fun take(): Map<String, List<SearchResponse>>? =
        next()?.let { withTimeoutOrNull(WAIT_MS) { it.await() } }?.ifEmpty { null }

    /** @param names The rows from top to bottom */
    suspend fun warm(context: Context, names: List<String>, rows: Map<String, List<SearchResponse>>) {
        val covers = names.mapNotNull { rows[it]?.ifEmpty { null } }.take(ROWS)
            .flatMap { it.take(START_VIDEOS) }
            .mapNotNull { card -> card.posterUrl?.let { it to card.posterHeaders } }
        context.warmCovers(
            covers, HomeChildItemAdapter.minPosterSize, HomeChildItemAdapter.maxPosterSize, WARM_MS
        )
    }

    /** Draws nothing until the homepage is there, it would be empty for a moment otherwise */
    fun hold(root: View) {
        if (isShown) return
        val start = SystemClock.uptimeMillis()
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!isShown && SystemClock.uptimeMillis() - start < HOLD_MS) return false
                root.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }
}
