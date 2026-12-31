package com.lagradost.cloudstream3.ui.player

import android.app.Activity
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Pre-warms an off-screen [ExoPlayer] with a real [SurfaceTexture]/[Surface] on card tap before
 * navigating to [GeneratorPlayer].
 *
 * Keeps the current screen visible until ExoPlayer renders its very first decoded video frame
 * ([Player.Listener.onRenderedFirstFrame], capped at [MAX_PREWARM_WAIT_MS] so dead/slow hosts
 * still open promptly), then hands that already-decoded [ExoPlayer] straight to [CS3IPlayer] so
 * the very first frame shown on screen is the live first frame of the video with zero black screen.
 *
 * Also supports:
 * - [preStartOnTouchDown]: starts link extraction on ACTION_DOWN (100-200ms head start before click).
 * - [warmLinksSilently]: low-priority background pre-extraction of top Home cards into [PreExtractedLinkCache].
 */
object WarmPlayerHandoff {
    private const val TAG = "WarmPlayerHandoff"

    /** Max time to keep the current screen visible waiting for first rendered frame before opening anyway. */
    internal const val MAX_PREWARM_WAIT_MS = 3_200L

    /** Safety TTL to auto-release an unconsumed warm player if the player fragment never attaches. */
    private const val UNCLAIMED_TTL_MS = 10_000L

    /** Max age for an ACTION_DOWN touch-prestarted generator to be reused on click. */
    private const val TOUCH_PRESTART_TTL_MS = 4_000L

    /** Returned to [CS3IPlayer] when adopting a warm player; call [releaseOffscreenSurface] AFTER attaching PlayerView. */
    class WarmHandoff(
        val exoPlayer: ExoPlayer,
        val firstFrameRendered: Boolean,
        private val surface: Surface?,
        private val surfaceTexture: SurfaceTexture?,
        val isDetachedSurfaceTexture: Boolean = false,
    ) {
        private var released = false
        private var handedOffToTextureView = false

        /**
         * Transfers ownership of the already-decoded detached [SurfaceTexture] to a [android.view.TextureView]
         * so frame 0 renders immediately on VSync 0 with zero black flash.
         * Once returned, [TextureView] owns and releases the [SurfaceTexture] on detach.
         */
        fun takeDetachedSurfaceTextureForHandoff(): SurfaceTexture? {
            if (released || handedOffToTextureView || !isDetachedSurfaceTexture) return null
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
            val st = surfaceTexture ?: return null
            if (st.isReleased) return null
            handedOffToTextureView = true
            return st
        }

        /** Reverts ownership if [android.view.TextureView.setSurfaceTexture] fails so cleanup still releases it. */
        fun revertSurfaceTextureHandoff() {
            handedOffToTextureView = false
        }

        /** Disconnects [exo] cleanly from the temporary off-screen [Surface] before TextureView binds. */
        fun clearSurfaceOnPlayer(exo: ExoPlayer) {
            val s = surface ?: return
            runCatching { exo.clearVideoSurface(s) }
        }

        fun releaseOffscreenSurface() {
            if (released) return
            released = true
            runCatching { surface?.release() }
            if (!handedOffToTextureView) {
                runCatching { surfaceTexture?.release() }
            }
        }
    }

    private data class WarmEntry(
        val linkUrl: String,
        val exoPlayer: ExoPlayer,
        val firstFrameRendered: Boolean,
        val surface: Surface?,
        val surfaceTexture: SurfaceTexture?,
        val isDetachedSurfaceTexture: Boolean,
        val createdAtMs: Long,
        val cleanupRunnable: Runnable,
    )

    private data class TouchPreStart(
        val url: String,
        val generator: DirectPlayGenerator,
        val startedAtMs: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tapSequence = AtomicLong(0L)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var bgWarmJob: Job? = null

    @Volatile
    private var touchPreStart: TouchPreStart? = null

    private val recentSilentWarms = ConcurrentHashMap<String, Long>()

    private var pendingEntry: WarmEntry? = null

    /**
     * Called on ACTION_DOWN on any video card to start link extraction 100-200ms before ACTION_UP/onClick.
     * Debounced per card URL and never blocks the UI thread.
     */
    fun preStartOnTouchDown(card: SearchResponse?) {
        val url = card?.url?.takeIf { it.isNotBlank() } ?: return
        if (PreExtractedLinkCache.get(url) != null) return
        val now = SystemClock.uptimeMillis()
        val existing = touchPreStart
        if (existing != null && existing.url == url && now - existing.startedAtMs < TOUCH_PRESTART_TTL_MS) {
            return
        }
        val gen = DirectPlayGenerator(card).preStart()
        touchPreStart = TouchPreStart(url, gen, now)
    }

    /** Clears a pending ACTION_DOWN pre-start (e.g. when the user holds the cover for GIF/clip preview). */
    fun cancelTouchPreStart(url: String? = null) {
        val existing = touchPreStart ?: return
        if (url == null || existing.url == url) {
            touchPreStart = null
        }
    }

    /**
     * Silently pre-extracts links for the top Home cards in low-priority background after a short
     * delay so it never competes with cover loading, making taps on top cards open with 0ms extraction latency.
     */
    fun warmLinksSilently(cards: List<SearchResponse>, delayMs: Long = 900L) {
        if (cards.isEmpty()) return
        val candidates = cards.distinctBy { it.url }.take(3)
        bgWarmJob?.cancel()
        bgWarmJob = bgScope.launch {
            if (delayMs > 0L) delay(delayMs)
            val now = SystemClock.uptimeMillis()
            for (card in candidates) {
                val url = card.url
                if (url.isBlank()) continue
                if (PreExtractedLinkCache.get(url) != null) continue
                val last = recentSilentWarms[url]
                if (last != null && now - last < 5L * 60L * 1000L) continue
                recentSilentWarms[url] = now
                runCatching {
                    val gen = DirectPlayGenerator(card).preStart()
                    gen.awaitFirstPlayableLink(6_000L)
                }
            }
        }
    }

    private fun obtainGenerator(card: SearchResponse): DirectPlayGenerator {
        val now = SystemClock.uptimeMillis()
        val pre = touchPreStart
        if (pre != null && pre.url == card.url && now - pre.startedAtMs < TOUCH_PRESTART_TTL_MS) {
            touchPreStart = null
            return pre.generator.preStart()
        }
        return DirectPlayGenerator(card).preStart()
    }

    /**
     * Starts link extraction + off-screen [ExoPlayer] first-frame pre-rendering on tap, then navigates
     * to [GeneratorPlayer] as soon as frame 0 is decoded & rendered (or [MAX_PREWARM_WAIT_MS] elapses).
     */
    fun openDirect(card: SearchResponse, act: Activity): Boolean {
        if (act.isFinishing || act.isDestroyed) return false
        KnownTitles.put(card.url, card.name)
        APIRepository.startOpening(card.apiName, card.url)

        val token = tapSequence.incrementAndGet()
        activeJob?.cancel()
        releasePendingOnMain()

        val generator = obtainGenerator(card)
        val appContext = act.applicationContext
        val actRef = WeakReference(act)
        val deadlineMs = SystemClock.uptimeMillis() + MAX_PREWARM_WAIT_MS

        activeJob = scope.launch {
            var warmExo: ExoPlayer? = null
            var warmSurface: Surface? = null
            var warmSurfaceTexture: SurfaceTexture? = null
            var warmDetached = false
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
                            // Bind a real off-screen detached SurfaceTexture (API 26+) so MediaCodec decodes
                            // frame 0 at full resolution BEFORE navigation, and TextureView adopts it directly
                            // via setSurfaceTexture() for true zero-black-frame VSync 0 rendering.
                            runCatching {
                                val detached = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                                val st = if (detached) {
                                    SurfaceTexture(false)
                                } else {
                                    SurfaceTexture(0).apply { setDefaultBufferSize(16, 16) }
                                }
                                val s = Surface(st)
                                warmDetached = detached
                                warmSurfaceTexture = st
                                warmSurface = s
                                built.setVideoSurface(s)
                            }

                            val frameSignal = CompletableDeferred<Boolean>()
                            var renderedFirstFrame = false
                            val listener = object : Player.Listener {
                                override fun onRenderedFirstFrame() {
                                    renderedFirstFrame = true
                                    frameSignal.complete(true)
                                }

                                override fun onPlaybackStateChanged(playbackState: Int) {
                                    if (playbackState == Player.STATE_READY && warmSurface == null) {
                                        frameSignal.complete(true)
                                    }
                                }

                                override fun onPlayerError(error: PlaybackException) {
                                    Log.w(TAG, "Warm pre-buffer failed for ${firstLink.url}: ${error.message}")
                                    frameSignal.complete(false)
                                }
                            }
                            tempListener = listener
                            built.addListener(listener)

                            val outcome = withTimeoutOrNull(remaining) { frameSignal.await() }
                            built.removeListener(listener)
                            tempListener = null

                            if (token != tapSequence.get()) {
                                releaseWarmResources(built, warmSurface, warmSurfaceTexture)
                                warmExo = null
                                warmSurface = null
                                warmSurfaceTexture = null
                                return@launch
                            }

                            if (outcome == false) {
                                releaseWarmResources(built, warmSurface, warmSurfaceTexture)
                                warmExo = null
                                warmSurface = null
                                warmSurfaceTexture = null
                            } else {
                                // Start playback immediately on handoff (unless user enabled startPaused)
                                // so video is already moving on the very first visible VSync.
                                val startPaused = runCatching {
                                    com.lagradost.cloudstream4.AppSettings(appContext).player.startPaused.get()
                                }.getOrDefault(false)
                                if (!startPaused) {
                                    runCatching {
                                        built.volume = com.lagradost.cloudstream3.utils.LowVolumeAttenuator.scaleFor(appContext)
                                        built.playWhenReady = true
                                    }
                                }
                                storePending(
                                    linkUrl = firstLink.url,
                                    exo = built,
                                    firstFrameRendered = renderedFirstFrame,
                                    surface = warmSurface,
                                    surfaceTexture = warmSurfaceTexture,
                                    isDetachedSurfaceTexture = warmDetached,
                                )
                                warmExo = null
                                warmSurface = null
                                warmSurfaceTexture = null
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
                    releaseWarmResources(leftover, warmSurface, warmSurfaceTexture)
                } else {
                    runCatching { warmSurface?.release() }
                    runCatching { warmSurfaceTexture?.release() }
                }
            }
        }
        return true
    }

    private fun releaseWarmResources(
        exo: ExoPlayer?,
        surface: Surface?,
        surfaceTexture: SurfaceTexture?,
    ) {
        runCatching { exo?.clearVideoSurface() }
        runCatching { exo?.release() }
        runCatching { surface?.release() }
        runCatching { surfaceTexture?.release() }
    }

    @MainThread
    private fun storePending(
        linkUrl: String,
        exo: ExoPlayer,
        firstFrameRendered: Boolean,
        surface: Surface?,
        surfaceTexture: SurfaceTexture?,
        isDetachedSurfaceTexture: Boolean = false,
    ) {
        releasePendingOnMain()
        val cleanup = Runnable {
            val current = pendingEntry
            if (current != null && current.exoPlayer === exo) {
                pendingEntry = null
                releaseWarmResources(current.exoPlayer, current.surface, current.surfaceTexture)
            }
        }
        pendingEntry = WarmEntry(
            linkUrl = linkUrl,
            exoPlayer = exo,
            firstFrameRendered = firstFrameRendered,
            surface = surface,
            surfaceTexture = surfaceTexture,
            isDetachedSurfaceTexture = isDetachedSurfaceTexture,
            createdAtMs = SystemClock.uptimeMillis(),
            cleanupRunnable = cleanup,
        )
        mainHandler.postDelayed(cleanup, UNCLAIMED_TTL_MS)
    }

    /**
     * Claims the pre-warmed [WarmHandoff] if it matches [linkUrl].
     * If a warm player exists for a different URL, it is released so it never leaks.
     */
    @MainThread
    fun claim(linkUrl: String): WarmHandoff? {
        val entry = pendingEntry ?: return null
        pendingEntry = null
        mainHandler.removeCallbacks(entry.cleanupRunnable)
        if (entry.linkUrl == linkUrl) {
            return WarmHandoff(
                exoPlayer = entry.exoPlayer,
                firstFrameRendered = entry.firstFrameRendered,
                surface = entry.surface,
                surfaceTexture = entry.surfaceTexture,
                isDetachedSurfaceTexture = entry.isDetachedSurfaceTexture,
            )
        }
        releaseWarmResources(entry.exoPlayer, entry.surface, entry.surfaceTexture)
        return null
    }

    /** Cancels any in-flight warm open and releases any unclaimed warm player. */
    fun cancel() {
        tapSequence.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        touchPreStart = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releasePendingOnMain()
        } else {
            mainHandler.post { releasePendingOnMain() }
        }
    }

    @MainThread
    private fun releasePendingOnMain() {
        val entry = pendingEntry ?: return
        pendingEntry = null
        mainHandler.removeCallbacks(entry.cleanupRunnable)
        releaseWarmResources(entry.exoPlayer, entry.surface, entry.surfaceTexture)
    }
}
