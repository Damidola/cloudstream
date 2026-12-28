package com.lagradost.cloudstream3.ui.clips

import android.annotation.SuppressLint
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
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
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.ui.search.SearchTotals
import com.lagradost.cloudstream3.ui.shorts.AdFilter
import com.lagradost.cloudstream3.ui.shorts.ShortsViewModel
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.pluginDispatcher
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private const val HOLD_MS = 300L
    private const val PART_MS = 10_000L
    private const val PART_TIMEOUT_MS = 30_000L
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

    /** Shown while the video is loading */
    private var spinner: View? = null

    /** The video itself is played and not a clip */
    private var isPart = false

    private var isPaused = false
    private var card: View? = null
    private var overlay: View? = null
    private var job: Job? = null
    private var player: ExoPlayer? = null

    private val next = Runnable { safe { stop() } }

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
        // The same video may be bound again while it is touched
        if (view in listeners) return
        val listener = HoldListener(WeakReference(view))
        listeners[view] = listener
        view.setOnTouchListener(listener)
        view.findViewById<View>(R.id.background_card)?.setOnTouchListener(listener)
    }

    fun pause() {
        isPaused = true
        stop()
        player?.release()
        player = null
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

        private val hold = Runnable {
            val view = touched ?: return@Runnable
            val card = card.get()
            val item = item
            if (card == null || item == null || item.url != url) return@Runnable end()
            isHeld = true
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            safe {
                CardClips.stop()
                if (!isPaused) play(card, item)
            }
        }

        private fun end() {
            handler.removeCallbacks(hold)
            touched = null
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                end()
                val item = item
                isOurs = item != null && hasClip(item)
                if (item == null || !isOurs) return false
                touched = view
                url = item.url
                isHeld = false
                x = event.x
                y = event.y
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

    private fun play(view: View, item: SearchResponse) {
        val image = view.findViewById<ImageView>(R.id.imageView) ?: return
        val parent = image.parent as? FrameLayout ?: return
        if (image.width == 0 || image.height == 0) return
        card = view
        view.addOnAttachStateChangeListener(detachListener)

        fun <T : View> show(new: T): T {
            overlay = new
            // Directly above the picture, so the text stays on top
            parent.addView(
                new, parent.indexOfChild(image) + 1,
                FrameLayout.LayoutParams(image.width, image.height)
            )
            return new
        }

        val clip = if (item.url in broken) null else clipOf(item)
        val hasFrames = item.url !in broken &&
                !item.posterUrl?.let { ClipFinder.framesOf(it) }.isNullOrEmpty()
        val type = clip?.url?.substringBefore('?')?.trimEnd('/')?.substringAfterLast('.')?.lowercase()
        when {
            clip == null && !hasFrames -> playPart(show(TextureView(view.context)), item)
            clip == null -> playFrames(show(ImageView(view.context)), item)
            type == "gif" || type == "webp" -> playPicture(show(ImageView(view.context)), item, clip)
            else -> playVideo(show(TextureView(view.context)), clip)
        }
    }

    private fun playVideo(texture: TextureView, clip: Clip) {
        val source = OkHttpDataSource.Factory(app.baseClient).setUserAgent(USER_AGENT)
            .setDefaultRequestProperties(mapOf("referer" to clip.referer))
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
        val parent = texture.parent as? FrameLayout
        val size = (32 * texture.resources.displayMetrics.density).toInt()
        spinner = ProgressBar(texture.context).also {
            parent?.addView(it, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        }
        handler.postDelayed(next, PART_TIMEOUT_MS)
        job = scope.launch {
            var start = 0L
            val source = withContext(Dispatchers.IO) {
                try {
                    val api = getApiFromNameNull(item.apiName) ?: return@withContext null
                    val repo = APIRepository(api)
                    val page = (repo.load(item.url) as? Resource.Success)?.value
                        ?: return@withContext null
                    val data = ShortsViewModel.dataOf(page) ?: return@withContext null
                    val links = Collections.synchronizedList(ArrayList<ExtractorLink>())
                    withContext(pluginDispatcher) { repo.loadLinks(data, false, {}) { links += it } }
                    val seconds = SearchMetaStore[item]?.durationSeconds
                        ?: page.duration?.takeIf { it > 0 }?.times(60) ?: 0
                    if (seconds > 60) start = seconds * 1000L / 3
                    // A small one is there faster, and nobody sees the difference on a card
                    val all = synchronized(links) { links.toList() }
                        .filter { it !is DrmExtractorLink && !AdFilter.isAdLink(it.url) }
                    val link = all.filter { it.quality >= PART_QUALITY }.minByOrNull { it.quality }
                        ?: all.maxByOrNull { it.quality } ?: return@withContext null
                    ShortsViewModel.sourceOf(api, link)
                        .createMediaSource(ShortsViewModel.mediaOf(link))
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    logError(t)
                    null
                }
            }
            if (overlay !== texture) return@launch
            if (source == null) return@launch fail()
            playSource(texture, source, start)
        }
    }

    private fun playSource(texture: TextureView, source: MediaSource, startMs: Long = 0) {
        texture.alpha = 0f
        // The background of a video that is not there yet is black
        texture.isOpaque = false
        val exo = player ?: ExoPlayer.Builder(texture.context.applicationContext).build().apply {
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    overlay?.animate()?.alpha(1f)?.setDuration(150)?.start()
                    spinner?.isVisible = false
                    if (!isPart) return
                    handler.removeCallbacks(next)
                    handler.postDelayed(next, PART_MS)
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    (overlay as? TextureView)?.crop(videoSize)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && overlay is TextureView) stop()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (overlay is TextureView) fail()
                }
            })
        }.also { player = it }
        exo.setVideoTextureView(texture)
        exo.setMediaSource(source, startMs)
        exo.prepare()
        exo.play()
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
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
                    }
                }
            }
            if (overlay !== image) return@launch
            // It was just another picture
            if (drawable !is AnimatedImageDrawable) return@launch fail()
            image.setImageDrawable(drawable)
            drawable.start()
            handler.postDelayed(next, PICTURE_CLIP_MS)
        }
    }

    private fun playFrames(image: ImageView, item: SearchResponse) {
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        val context = image.context
        job = scope.launch {
            val frames = ArrayList<Drawable>()
            for (url in ClipFinder.framesOf(item.posterUrl.orEmpty())) {
                val request = ImageRequest.Builder(context).data(url).size(image.layoutParams.width, image.layoutParams.height)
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
            repeat(2) {
                for (frame in frames) {
                    if (overlay !== image) return@launch
                    image.setImageDrawable(frame)
                    delay(FRAME_MS)
                }
            }
            handler.post(next)
        }
    }

    private fun fail() {
        val view = card
        val item = view?.let { cards[it] }
        val wasPart = isPart
        stop()
        if (view == null || item == null) return
        if (wasPart) dead += item.url
        else {
            broken += item.url
            if (!isPaused) play(view, item)
        }
    }

    private fun stop() {
        handler.removeCallbacks(next)
        val old = job
        job = null
        card?.removeOnAttachStateChangeListener(detachListener)
        card = null
        val view = overlay
        overlay = null
        isPart = false
        val progress = spinner
        spinner = null
        if (progress != null) {
            progress.visibility = View.GONE
            handler.post { (progress.parent as? ViewGroup)?.removeView(progress) }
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
