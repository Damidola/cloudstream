package com.lagradost.cloudstream3.ui.clips

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import com.lagradost.cloudstream3.utils.alive
import android.annotation.SuppressLint
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.result.PageAhead
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.ui.search.SearchTotals
import com.lagradost.cloudstream3.ui.shorts.ShortsCache
import com.lagradost.cloudstream3.ui.shorts.ShortsViewModel
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.hypot

/** Plays the clip of a card without sound while a finger rests on it */
@OptIn(UnstableApi::class)
object CardClips {
    private class Clip(val url: String, val referer: String)

    private const val MAX_PAGE_BYTES = 2L * 1024 * 1024
    private const val MAX_CLIP_BYTES = 8L * 1024 * 1024
    private const val MAX_CLIP_MS = 12_000L
    private const val PICTURE_CLIP_MS = 5_000L
    private const val FRAME_MS = 600L
    private const val HOLD_MS = 250L

    /** The page is asked for before that, a touch that scrolls is over by then */
    private const val TOUCH_MS = 90L
    private const val PART_MS = 10_000L
    private const val RETRIES = 3
    private const val RETRY_MS = 1_000L
    private const val PAGE_AGAIN_MS = 300L
    private const val PART_TIMEOUT_MS = 30_000L

    /** Links stop working after some time */
    private const val PART_AGE_MS = 300_000L

    /** The pages of cards that stay on screen for this long are loaded, some at the same time */
    private const val CALM_MS = 500L
    private const val WARMED_AT_ONCE = 4
    private const val LINKS_AT_ONCE = 2
    private const val MOST_WITHOUT_LINKS = 12

    /** A player that is not used needs memory for nothing */
    private const val PLAYER_KEEP_MS = 15_000L
    private const val PART_QUALITY = 240

    /** Somebody who lifts the finger this fast wanted to open the video */
    private const val MAX_CLICK_MS = 450L

    private val found = LruCache<String, Clip>(8000)

    // Reading the pages must never slow down the search itself
    private val finder = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ClipFinder").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val waiting = AtomicInteger(0)

    /** The number of results is wanted at once, so it does not wait for the clips */
    private val counter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TotalFinder").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    /** Looks for clips in every page that a plugin reads */
    fun onResponse(response: Response) {
        try {
            if (response.header("Content-Type")?.contains("html", ignoreCase = true) != true) return
            if ((response.header("Content-Length")?.toLongOrNull() ?: 0) > MAX_PAGE_BYTES) return
            val page = response.request.url.toString()
            val hasTotal = SearchTotals.isWanted(page)
            val hasTime = waiting.get() <= 6
            val hasClips = PlusSettings.cardClips && hasTime
            if (!hasTotal && !hasTime) return
            val html = response.peekBody(MAX_PAGE_BYTES).string()
            if (hasTotal) counter.execute {
                try {
                    SearchTotals.read(html, page)
                } catch (t: Throwable) {
                    logError(t)
                }
            }
            if (!hasTime) return
            waiting.incrementAndGet()
            finder.execute {
                try {
                    if (LengthFinder.read(html, page)) SearchMetaStore.refresh()
                    val clips = if (hasClips) ClipFinder.find(html, page) else emptyList()
                    for (clip in clips) {
                        for (key in clip.keys) found.put(key, Clip(clip.url, page))
                    }
                } catch (t: Throwable) {
                    logError(t)
                } finally {
                    waiting.decrementAndGet()
                }
            }
        } catch (t: Throwable) {
            // The plugin gets the same error when it reads the page
            logError(t)
        }
    }

    private fun clipOf(item: SearchResponse): Clip? =
        ClipFinder.pageKey(item.url)?.let { found.get(it) }
            ?: item.posterUrl?.let { ClipFinder.posterKey(it) }?.let { found.get(it) }

    // Everything below is only used on the main thread

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val cards = WeakHashMap<View, SearchResponse>()
    private val listeners = WeakHashMap<View, HoldListener>()

    /** The clips of these do not work, so a part of the video itself is played */
    private val broken = HashSet<String>()

    /** Not even that is possible */
    private val dead = HashSet<String>()

    /** The link of a video and where to begin */
    private class Part(val api: MainAPI, val link: ExtractorLink, val startMs: Long)

    private val parts = LruCache<String, Pair<Long, Deferred<Part?>>>(80)
    private var warmed = 0
    private val withoutLinks = ArrayDeque<SearchResponse>()
    private var warming: Job? = null
    private val warm = Runnable { safe { warmNext() } }

    /** Where the clip is shown */
    private var picture: ImageView? = null

    /** The page that was opened last, its clip only stops when somebody touches it */
    private class Page(val image: WeakReference<ImageView>, val item: SearchResponse) {
        var isOpen = true
        var isStopped = PlusSettings.isClipStopped
        var isVisible = true
        var positionMs = PlusSettings.clipPositions[item.url] ?: -1L
        var failures = 0
        val isPlaying get() = !isStopped && isVisible
    }

    private var page: Page? = null

    /** The clip that is there now is the one of the [page] */
    private var isPage = false
    private var playOnceMode = false

    /** It was made for a [page], which loads more in advance */
    private var isPagePlayer = false
    private val pageStart = Runnable { safe { startPage() } }

    /** The video itself is played and not a clip */
    private var isPart = false

    private var isPaused = false
    private var isScrolling = false

    /** Defers card-page warming while a list is actively scrolling so scroll frames stay smooth */
    fun setScrolling(scrolling: Boolean) {
        if (isScrolling == scrolling) return
        isScrolling = scrolling
        handler.removeCallbacks(warm)
        if (!scrolling && !isPaused) handler.postDelayed(warm, CALM_MS)
    }
    private var card: View? = null
    private var overlay: View? = null
    private var job: Job? = null
    private var player: ExoPlayer? = null

    private val next = Runnable { safe { stop() } }

    private val releasePlayer = Runnable {
        player?.release()
        player = null
    }

    private val detachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            if (view === card) stop()
        }
    }

    /** Called every time a card gets a video */
    fun attach(view: View, item: SearchResponse) {
        val old = cards.put(view, item)
        if (view === card && old?.url != item.url) stop()
        if (old?.url != item.url) {
            warmed = 0
            handler.removeCallbacks(warm)
            handler.postDelayed(warm, CALM_MS)
        }
        // Reuse the existing HoldListener if already created, and keep it attached to both views
        val listener = listeners[view] ?: HoldListener(WeakReference(view)).also {
            listeners[view] = it
        }
        view.setOnTouchListener(listener)
        view.findViewById<View>(R.id.background_card)?.setOnTouchListener(listener)
    }

    fun pause() {
        isPaused = true
        stop()
        handler.removeCallbacks(warm)
        warming?.cancel()
        handler.removeCallbacks(releasePlayer)
        releasePlayer.run()
    }

    fun resume() {
        isPaused = false
    }

    private fun hasClip(item: SearchResponse) = PlusSettings.cardClips && item.url !in dead

    /** A short touch opens the video, resting a moment plays the clip */
    private class HoldListener(private val card: WeakReference<View>) : View.OnTouchListener {
        private val item get() = card.get()?.let { cards[it] }
        private var touched: View? = null
        private var url: String? = null
        private var isHeld = false

        /** Otherwise the view has to get everything, or it would stay pressed */
        private var isOurs = false
        private var x = 0f
        private var y = 0f

        private val touch = Runnable {
            item?.let { if (it.url == url) APIRepository.startOpening(it.apiName, it.url) }
        }

        private val hold = Runnable {
            val view = touched ?: return@Runnable
            val card = card.get()
            val item = item
            if (card == null || item == null || item.url != url) return@Runnable end()
            isHeld = true
            // User is holding for GIF/clip preview rather than tapping to open player
            com.lagradost.cloudstream3.ui.player.WarmPlayerHandoff.cancelTouchPreStart(item.url)
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            safe {
                CardClips.stop()
                val image = card.findViewById<ImageView>(R.id.imageView)
                if (!isPaused && image != null) play(card, image, item)
            }
        }

        private fun end() {
            handler.removeCallbacks(hold)
            handler.removeCallbacks(touch)
            touched = null
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                end()
                val item = item
                if (item != null) {
                    // Start link extraction on ACTION_DOWN so a quick tap opens instantaneously;
                    // if the user keeps holding, the hold Runnable cancels it and plays the preview clip.
                    com.lagradost.cloudstream3.ui.player.WarmPlayerHandoff.preStartOnTouchDown(item)
                }
                isOurs = item != null && hasClip(item)
                if (item == null || !isOurs) return false
                touched = view
                url = item.url
                isHeld = false
                x = event.x
                y = event.y
                handler.postDelayed(touch, TOUCH_MS)
                handler.postDelayed(hold, HOLD_MS)
                return true
            }
            if (!isOurs) return false
            // It is over
            if (touched !== view) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val slop = ViewConfiguration.get(view.context).scaledTouchSlop
                    if (hypot(event.x - x, event.y - y) > slop) end()
                }

                MotionEvent.ACTION_UP -> {
                    val isClick = !isHeld || event.eventTime - event.downTime < MAX_CLICK_MS
                    if (isClick && isHeld) CardClips.stop()
                    end()
                    // The clip goes on without the finger
                    if (isClick && item?.url == url) view.performClick()
                }

                MotionEvent.ACTION_CANCEL -> end()
            }
            return true
        }
    }

    /** Plays above the picture of a page, again and again. Goes on where it was for the same one. */
    fun playPage(image: ImageView, item: SearchResponse) = safe {
        val old = page
        val isSame = old?.image?.get() === image && old.item.url == item.url
        if (isSame && isPage && card === image) return@safe
        if (isSame) old?.isOpen = true else page = Page(WeakReference(image), item)
        stop()
        startPage()
    }

    private fun startPage() {
        val page = page?.takeIf { it.isOpen } ?: return
        val image = page.image.get() ?: return
        if (isPaused || card != null || page.item.url in dead) return
        // It was stopped on another page, so it does not even begin on this one
        if (page.isStopped && page.positionMs < 0) return
        cards[image] = page.item
        isPage = true
        play(image, image, page.item)
    }

    fun stopPage(image: ImageView) {
        val page = page?.takeIf { it.image.get() === image } ?: return
        page.isOpen = false
        handler.removeCallbacks(pageStart)
        if (card === image) stop()
    }

    /** Stops the active clip if it is currently playing on [view] */
    fun stopIf(view: View) {
        if (card === view || picture === view) stop()
    }

    /** Plays the preview GIF/clip of [item] exactly ONCE directly over [image] at its exact bounds.
     * Tapping again while playing stops it cleanly. */
    fun togglePlayOnce(image: ImageView, item: SearchResponse) = safe {
        if (card === image || picture === image) {
            stop()
            return@safe
        }
        if (item.url in dead) return@safe
        stop()
        playOnceMode = true
        cards[image] = item
        play(image, image, item)
    }

    /** A touch stops the clip and the next one lets it go on, also on the pages after this one */
    fun touchPage(image: ImageView) = safe {
        val page = page?.takeIf { it.image.get() === image } ?: return@safe
        if (!isPage || card !== image) {
            if (!page.isStopped) return@safe
            page.isStopped = false
            PlusSettings.isClipStopped = false
            startPage()
            return@safe
        }
        // It is still loading behind the picture where it was stopped, and goes on as soon as it can
        if (!isThere && !page.isStopped) return@safe
        page.isStopped = !page.isStopped
        PlusSettings.isClipStopped = page.isStopped
        updatePage()
        if (page.isStopped) keepStill(page) else ClipStills.forget(page.item.url)
    }

    private val isThere
        get() = when (val view = overlay) {
            is ImageView -> view.drawable != null
            else -> view != null && view.alpha > 0f
        }

    /** Has to be called while the page can still be seen */
    fun leavePage(image: ImageView) = safe {
        val page = page?.takeIf { it.image.get() === image } ?: return@safe
        if (isPage && card === image && isThere) keepStill(page)
    }

    /** The page begins with this picture the next time, and the clip goes on from it */
    private fun keepStill(page: Page) {
        val view = overlay
        if (view is TextureView) player?.currentPosition?.takeIf { it > 0 }?.let { page.positionMs = it }
        if (page.positionMs > 0) PlusSettings.rememberClip(page.item.url, page.positionMs)
        val size = player?.videoSize
        val ratio = if (size == null || size.height == 0) 0f
        else size.width * size.pixelWidthHeightRatio / size.height
        ClipStills.remember(page.item.url, view, ratio)
    }

    /** Nobody sees it after scrolling down */
    fun setPageVisible(image: ImageView, isVisible: Boolean) {
        val page = page?.takeIf { it.image.get() === image && it.isVisible != isVisible } ?: return
        page.isVisible = isVisible
        if (isPage) safe { updatePage() }
    }

    private fun updatePage() {
        val isPlaying = page?.isPlaying == true
        val view = overlay
        if (view is TextureView) player?.playWhenReady = isPlaying
        else if (view is ImageView && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val picture = view.drawable as? AnimatedImageDrawable ?: return
            if (isPlaying) picture.start() else picture.stop()
        }
    }

    private fun hasFrames(item: SearchResponse) =
        !item.posterUrl?.let { ClipFinder.framesOf(it) }.isNullOrEmpty()

    /** The pages of the cards on screen, while nothing else happens. A clip is only looked for when
     * a finger rests on its card, the pages are more important. */
    private fun warmNext() {
        if (isPaused || isScrolling || warming?.isActive == true) return
        val context = context ?: return
        val left = PageAhead.limit(context) - warmed
        val rect = Rect()
        val items = if (left <= 0) emptyList() else cards.alive().filter { (view, item) ->
            // Those without anything below them are pages and not cards
            view is ViewGroup && PageAhead.isMissing(item) && view.isShown &&
                    view.getGlobalVisibleRect(rect)
        }.map { it.second }.distinctBy { it.url }.take(minOf(left, WARMED_AT_ONCE))
        val links = if (items.isNotEmpty()) emptyList()
        else List(minOf(LINKS_AT_ONCE, withoutLinks.size)) { withoutLinks.removeFirst() }
        if (items.isEmpty() && links.isEmpty()) return
        warmed += items.size
        withoutLinks += items
        // These are not on screen anymore
        while (withoutLinks.size > MOST_WITHOUT_LINKS) withoutLinks.removeFirst()
        warming = scope.launch {
            (items.map { item ->
                launch(Dispatchers.IO) { PageAhead.load(context, item) }
            } + links.map { item ->
                launch(Dispatchers.IO) { PageAhead.loadLinks(item) }
            }).joinAll()
            delay(100)
            handler.post(warm)
        }
    }

    private fun partOf(item: SearchResponse): Deferred<Part?> {
        val now = SystemClock.elapsedRealtime()
        parts[item.url]?.let { (time, part) ->
            val isBroken = part.isCancelled ||
                    part.isCompleted && runCatching { part.getCompleted() }.getOrNull() == null
            if (!isBroken && now - time < PART_AGE_MS) return part
        }
        val part = scope.async(Dispatchers.IO) {
            withTimeoutOrNull(PART_TIMEOUT_MS) {
                try {
                    findPart(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    logError(t)
                    null
                }
            }
        }
        parts.put(item.url, now to part)
        return part
    }

    private suspend fun findPart(item: SearchResponse): Part? {
        val api = getApiFromNameNull(item.apiName) ?: return null
        val repo = APIRepository(api)
        val page = (repo.peek(item.url) as? Resource.Success)?.value ?: return null
        val data = ShortsViewModel.dataOf(page) ?: return null
        val seconds = SearchMetaStore[item]?.durationSeconds
            ?: page.duration?.takeIf { it > 0 }?.times(60) ?: 0
        // A small one is there faster, and nobody sees the difference on a card
        val all = PageLinks.of(api, data).filter { it !is DrmExtractorLink }
        val link = all.filter { it.quality >= PART_QUALITY }.minByOrNull { it.quality }
            ?: all.maxByOrNull { it.quality } ?: return null
        return Part(api, link, if (seconds > 60) seconds * 1000L / 3 else 0)
    }

    /** @param image The clip is shown directly above it */
    private fun play(view: View, image: ImageView, item: SearchResponse) {
        val parent = image.parent as? FrameLayout ?: return
        if (image.width == 0 || image.height == 0) return
        card = view
        picture = image
        view.addOnAttachStateChangeListener(detachListener)

        fun <T : View> show(new: T): T {
            overlay = new
            new.x = image.x
            new.y = image.y
            new.outlineProvider = image.outlineProvider
            new.clipToOutline = image.clipToOutline
            // Directly above the picture, so the text stays on top, matching exact image dimensions
            parent.addView(
                new, parent.indexOfChild(image) + 1,
                FrameLayout.LayoutParams(image.width, image.height)
            )
            return new
        }

        val clip = if (item.url in broken) null else clipOf(item)
        val hasFrames = item.url !in broken && hasFrames(item)
        val type = clip?.url?.substringBefore('?')?.trimEnd('/')?.substringAfterLast('.')?.lowercase()
        when {
            clip == null && !hasFrames -> playPart(show(TextureView(view.context)), item)
            clip == null -> playFrames(show(ImageView(view.context)), item)
            type == "gif" || type == "webp" -> playPicture(show(ImageView(view.context)), item, clip)
            else -> playVideo(show(TextureView(view.context)), clip)
        }
    }

    private fun playVideo(texture: TextureView, clip: Clip) {
        val network = OkHttpDataSource.Factory(app.baseClient).setUserAgent(USER_AGENT)
            .setDefaultRequestProperties(mapOf("referer" to clip.referer))
        // Played many times on a page, but only loaded once
        val source = if (isPage) ShortsCache.wrap(network) else network
        playSource(
            texture, DefaultMediaSourceFactory(source).createMediaSource(MediaItem.fromUri(clip.url))
        )
        handler.postDelayed(next, MAX_CLIP_MS)
    }

    /** For sites without clips, some seconds from the middle of the video */
    private fun playPart(texture: TextureView, item: SearchResponse) {
        isPart = true
        texture.alpha = 0f
        texture.isOpaque = false
        handler.postDelayed(next, PART_TIMEOUT_MS)
        job = scope.launch {
            val part = partOf(item).await()
            if (overlay !== texture) return@launch
            val source = part?.let {
                safe {
                    ShortsViewModel.sourceOf(it.api, it.link)
                        .createMediaSource(ShortsViewModel.mediaOf(it.link))
                }
            } ?: return@launch fail()
            playSource(texture, source, part.startMs)
        }
    }

    private fun playSource(texture: TextureView, source: MediaSource, startMs: Long = 0) {
        texture.alpha = 0f
        // The background of a video that is not there yet is black
        texture.isOpaque = false
        handler.removeCallbacks(releasePlayer)
        if (isPagePlayer != isPage) releasePlayer.run()
        isPagePlayer = isPage
        val exo = player ?: ExoPlayer.Builder(texture.context.applicationContext).setLoadControl(
            // Only a few seconds are shown, so it starts with very little and never loads much
            // On a page it goes on and must not wait for more
            if (isPage) DefaultLoadControl.Builder()
                .setBufferDurationsMs(10_000, 25_000, 500, 1_500)
                .setTargetBufferBytes(8 * 1024 * 1024).build()
            else DefaultLoadControl.Builder().setBufferDurationsMs(2_000, 6_000, 200, 500)
                .setTargetBufferBytes(5 * 1024 * 1024).build()
        ).build().apply {
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    overlay?.animate()?.alpha(1f)?.setDuration(150)?.start()
                    if (isPage) {
                        handler.removeCallbacks(next)
                        page?.failures = 0
                        return
                    }
                    if (!isPart) return
                    handler.removeCallbacks(next)
                    handler.postDelayed(next, PART_MS)
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    (overlay as? TextureView)?.crop(videoSize)
                    if (isPage) page?.item?.url?.let {
                        PlusSettings.rememberShape(it, videoSize.width, videoSize.height)
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && overlay is TextureView) stop()
                }

                override fun onPlayerError(error: PlaybackException) {
                    val texture = overlay as? TextureView ?: return
                    val page = page
                    // The connection was gone for a moment, the last picture stays until it is back
                    if (isPage && page != null && texture.alpha > 0f && page.failures++ < RETRIES)
                        handler.postDelayed({ if (overlay === texture) player?.prepare() }, RETRY_MS)
                    else fail()
                }
            })
        }.also { player = it }
        exo.setVideoTextureView(texture)
        val page = page?.takeIf { isPage }
        exo.repeatMode = if (page != null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exo.setMediaSource(source, page?.positionMs?.takeIf { it >= 0 } ?: startMs)
        exo.prepare()
        exo.playWhenReady = page?.isPlaying != false
    }

    /** Fills the card like the picture does */
    private fun TextureView.crop(size: VideoSize) {
        val width = layoutParams.width.toFloat()
        val height = layoutParams.height.toFloat()
        if (size.width == 0 || size.height == 0 || width == 0f || height == 0f) return
        val video = size.width * size.pixelWidthHeightRatio / size.height
        val ratio = video / (width / height)
        setTransform(Matrix().apply {
            setScale(maxOf(ratio, 1f), maxOf(1 / ratio, 1f), width / 2, height / 2)
        })
    }

    private fun playPicture(image: ImageView, item: SearchResponse, clip: Clip) {
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return fail()
        job = scope.launch {
            val drawable = withContext(Dispatchers.IO) {
                safe {
                    val request = Request.Builder().url(clip.url).header("referer", clip.referer)
                        .header("user-agent", USER_AGENT).build()
                    app.baseClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        val bytes = response.peekBody(MAX_CLIP_BYTES).bytes()
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                            val sourceWidth = info.size.width
                            val sourceHeight = info.size.height
                            val width = image.layoutParams?.width ?: 0
                            val height = image.layoutParams?.height ?: 0
                            if (sourceWidth > 0 && sourceHeight > 0 && width > 0 && height > 0) {
                                val multiplier = maxOf(
                                    width.toDouble() / sourceWidth,
                                    height.toDouble() / sourceHeight
                                )
                                if (multiplier < 1) decoder.setTargetSize(
                                    kotlin.math.round(sourceWidth * multiplier).toInt().coerceAtLeast(1),
                                    kotlin.math.round(sourceHeight * multiplier).toInt().coerceAtLeast(1)
                                )
                            }
                        }
                    }
                }
            }
            if (overlay !== image) return@launch
            // It was just another picture
            if (drawable !is AnimatedImageDrawable) return@launch fail()
            image.setImageDrawable(drawable)
            if (isPage) {
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                return@launch updatePage()
            }
            if (playOnceMode) {
                drawable.repeatCount = 0
                drawable.registerAnimationCallback(object : Animatable2.AnimationCallback() {
                    override fun onAnimationEnd(d: Drawable?) {
                        if (overlay === image) stop()
                    }
                })
                drawable.start()
                handler.postDelayed(next, MAX_CLIP_MS)
            } else {
                drawable.start()
                handler.postDelayed(next, PICTURE_CLIP_MS)
            }
        }
    }

    private fun playFrames(image: ImageView, item: SearchResponse) {
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        val context = image.context
        job = scope.launch {
            val frames = ArrayList<Drawable>()
            for (url in ClipFinder.framesOf(item.posterUrl.orEmpty())) {
                val request = ImageRequest.Builder(context).data(url).size(image.layoutParams.width, image.layoutParams.height)
                    .scale(coil3.size.Scale.FILL)
                    .precision(coil3.size.Precision.INEXACT)
                    .compactCover()
                    .httpHeaders(NetworkHeaders.Builder().apply {
                        set("User-Agent", USER_AGENT)
                        item.posterHeaders?.forEach { (key, value) -> set(key, value) }
                    }.build()).build()
                val result = SingletonImageLoader.get(context).execute(request)
                if (overlay !== image) return@launch
                // There are no more
                if (result !is SuccessResult) break
                frames += result.image.asDrawable(context.resources)
            }
            if (frames.size < 3) return@launch fail()
            var round = 0
            var first = page?.takeIf { isPage && it.positionMs > 0 }
                ?.let { (it.positionMs / FRAME_MS).toInt() % frames.size } ?: 0
            val maxRounds = if (playOnceMode) 1 else 2
            while (isPage || round++ < maxRounds) {
                for (index in first until frames.size) {
                    first = 0
                    if (overlay !== image) return@launch
                    image.setImageDrawable(frames[index])
                    if (isPage) page?.positionMs = index * FRAME_MS
                    delay(FRAME_MS)
                    while (isPage && page?.isPlaying == false) delay(100)
                }
            }
            handler.post(next)
        }
    }

    private fun fail() {
        val view = card
        val image = picture
        val item = view?.let { cards[it] }
        val wasPart = isPart
        val wasPage = isPage
        val wasPlayOnce = playOnceMode
        val isRepeated = !wasPart && !isPaused
        stop(isRepeated)
        // It belongs to a clip that does not work
        if (wasPage) page?.positionMs = -1
        if (view == null || image == null || item == null) return
        if (wasPart) dead += item.url
        else {
            broken += item.url
            isPage = wasPage
            playOnceMode = wasPlayOnce
            if (isRepeated) play(view, image, item)
        }
    }

    /** @param isRepeated The same card gets another clip at once */
    /** Immediately stops and releases the preview clip player (e.g., on tab switch or app background) */
    fun releaseNow() {
        stop()
        handler.removeCallbacks(releasePlayer)
        releasePlayer.run()
    }

    private fun stop(isRepeated: Boolean = false) {
        handler.removeCallbacks(next)
        handler.removeCallbacks(pageStart)
        if (isPage && overlay is TextureView) player?.currentPosition?.takeIf { it > 0 }
            ?.let { page?.positionMs = it }
        // Also when the same video is opened again
        if (isPage) page?.let {
            if (it.positionMs > 0) PlusSettings.rememberClip(it.item.url, it.positionMs)
        }
        // The one of the page goes on after that of a card on it
        if (card != null && !isPage && !isRepeated && !isPaused && page?.isOpen == true)
            handler.postDelayed(pageStart, PAGE_AGAIN_MS)
        isPage = false
        playOnceMode = false
        val old = job
        job = null
        card?.removeOnAttachStateChangeListener(detachListener)
        card = null
        val view = overlay
        overlay = null
        isPart = false
        picture = null
        if (player != null) {
            handler.removeCallbacks(releasePlayer)
            handler.postDelayed(releasePlayer, PLAYER_KEEP_MS)
        }
        if (view is TextureView) player?.apply {
            stop()
            clearVideoTextureView(view)
        }
        // May be called while the parent is being detached, and removing it now would break that
        if (view != null) {
            view.visibility = View.GONE
            handler.post { (view.parent as? ViewGroup)?.removeView(view) }
        }
        old?.cancel()
    }
}
