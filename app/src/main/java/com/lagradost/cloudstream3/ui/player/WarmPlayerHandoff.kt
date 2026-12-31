package com.lagradost.cloudstream3.ui.player

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.KnownTitles
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

/**
 * Pre-warms an off-screen [ExoPlayer] on card tap before navigating to [GeneratorPlayer].
 *
 * Keeps the current screen visible until ExoPlayer reaches [Player.STATE_READY] (capped at
 * [MAX_PREWARM_WAIT_MS] so slow/dead hosts still open promptly), then hands that already-ready
 * [ExoPlayer] straight to [CS3IPlayer] so the very first frame rendered on screen is the live
 * first frame of the video with zero static poster flash and zero black screen.
 */
object WarmPlayerHandoff {
    private const val TAG = "WarmPlayerHandoff"

    /** Max time to keep the current screen visible waiting for STATE_READY before opening anyway. */
    internal const val MAX_PREWARM_WAIT_MS = 1_200L

    /** Safety TTL to auto-release an unconsumed warm player if the player fragment never attaches. */
    private const val UNCLAIMED_TTL_MS = 10_000L

    private data class WarmEntry(
        val linkUrl: String,
        val exoPlayer: ExoPlayer,
        val createdAtMs: Long,
        val cleanupRunnable: Runnable,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tapSequence = AtomicLong(0L)

    @Volatile
    private var activeJob: Job? = null

    private var pendingEntry: WarmEntry? = null

    /**
     * Starts link extraction + off-screen [ExoPlayer] pre-warming on tap, then navigates to
     * [GeneratorPlayer] as soon as [Player.STATE_READY] is reached (or [MAX_PREWARM_WAIT_MS] elapses).
     */
    fun openDirect(card: SearchResponse, act: Activity): Boolean {
        if (act.isFinishing || act.isDestroyed) return false
        KnownTitles.put(card.url, card.name)
        APIRepository.startOpening(card.apiName, card.url)

        val token = tapSequence.incrementAndGet()
        activeJob?.cancel()
        releasePendingOnMain()

        val generator = DirectPlayGenerator(card).preStart()
        val appContext = act.applicationContext
        val actRef = WeakReference(act)
        val deadlineMs = SystemClock.uptimeMillis() + MAX_PREWARM_WAIT_MS

        activeJob = scope.launch {
            var warmExo: ExoPlayer? = null
            var tempListener: Player.Listener? = null
            try {
                val linkBudget = (deadlineMs - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                val firstLink = generator.awaitFirstPlayableLink(linkBudget)
                if (token != tapSequence.get()) return@launch

                if (firstLink != null) {
                    val remaining = (deadlineMs - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                    if (remaining > 40L) {
                        val built = runCatching {
                            CS3IPlayer.buildWarmExoPlayer(appContext, firstLink)
                        }.getOrNull()

                        if (built != null) {
                            warmExo = built
                            val readySignal = CompletableDeferred<Boolean>()
                            val listener = object : Player.Listener {
                                override fun onPlaybackStateChanged(playbackState: Int) {
                                    if (playbackState == Player.STATE_READY) {
                                        readySignal.complete(true)
                                    }
                                }

                                override fun onPlayerError(error: PlaybackException) {
                                    Log.w(TAG, "Warm pre-buffer failed for ${firstLink.url}: ${error.message}")
                                    readySignal.complete(false)
                                }
                            }
                            tempListener = listener
                            built.addListener(listener)

                            val outcome = withTimeoutOrNull(remaining) { readySignal.await() }
                            built.removeListener(listener)
                            tempListener = null

                            if (token != tapSequence.get()) {
                                runCatching { built.release() }
                                warmExo = null
                                return@launch
                            }

                            if (outcome == false) {
                                // Stream errored during pre-warm; let CS3IPlayer fall back cleanly
                                runCatching { built.release() }
                                warmExo = null
                            } else {
                                // Ready (or still buffering right on the cusp): hand off to CS3IPlayer!
                                storePending(firstLink.url, built)
                                warmExo = null
                            }
                        }
                    }
                }

                if (token != tapSequence.get()) return@launch
                val targetAct = actRef.get()
                if (targetAct != null && !targetAct.isFinishing && !targetAct.isDestroyed) {
                    targetAct.navigate(
                        R.id.global_to_navigation_player,
                        GeneratorPlayer.newInstance(generator, 0)
                    )
                } else {
                    releasePendingOnMain()
                }
            } finally {
                val leftover = warmExo
                if (leftover != null) {
                    tempListener?.let { l -> runCatching { leftover.removeListener(l) } }
                    runCatching { leftover.release() }
                }
            }
        }
        return true
    }

    @MainThread
    private fun storePending(linkUrl: String, exo: ExoPlayer) {
        releasePendingInternal()
        val cleanup = Runnable { releasePendingInternal() }
        pendingEntry = WarmEntry(
            linkUrl = linkUrl,
            exoPlayer = exo,
            createdAtMs = SystemClock.uptimeMillis(),
            cleanupRunnable = cleanup
        )
        mainHandler.postDelayed(cleanup, UNCLAIMED_TTL_MS)
    }

    /**
     * Atomically claims the pre-warmed [ExoPlayer] if it matches [linkUrl].
     * Any mismatched or stale entry is released immediately so no player ever leaks.
     */
    @MainThread
    fun claim(linkUrl: String): ExoPlayer? {
        val entry = pendingEntry ?: return null
        pendingEntry = null
        mainHandler.removeCallbacks(entry.cleanupRunnable)
        val expired = SystemClock.uptimeMillis() - entry.createdAtMs > UNCLAIMED_TTL_MS
        if (expired || entry.linkUrl != linkUrl) {
            runCatching { entry.exoPlayer.release() }
            return null
        }
        return entry.exoPlayer
    }

    /** Cancels any pending pre-warm and releases any unclaimed [ExoPlayer]. */
    fun clear() {
        tapSequence.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        releasePendingOnMain()
    }

    private fun releasePendingOnMain() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releasePendingInternal()
        } else {
            mainHandler.post { releasePendingInternal() }
        }
    }

    @MainThread
    private fun releasePendingInternal() {
        val entry = pendingEntry ?: return
        pendingEntry = null
        mainHandler.removeCallbacks(entry.cleanupRunnable)
        runCatching { entry.exoPlayer.release() }
    }
}
