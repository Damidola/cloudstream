package com.lagradost.cloudstream3.ui.clips

import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.TextureView
import android.view.View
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.ui.search.SearchTotals
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import java.nio.ByteBuffer
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.hypot

/** Plays the clips of the cards on screen, one after the other and without sound */
@OptIn(UnstableApi::class)
object CardClips {
    private class Clip(val url: String, val referer: String)

    private const val MAX_PAGE_BYTES = 2L * 1024 * 1024
    private const val MAX_CLIP_BYTES = 8L * 1024 * 1024
    private const val MAX_CLIP_MS = 12_000L
    private const val PICTURE_CLIP_MS = 5_000L
    private const val FRAME_MS = 600L

    private val found = LruCache<String, Clip>(8000)

    // Reading the pages must never slow down the search itself
    private val finder = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ClipFinder").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val waiting = AtomicInteger(0)

    /** Looks for clips in every page that a plugin reads */
    fun onResponse(response: Response) {
        try {
            if (response.header("Content-Type")?.contains("html", ignoreCase = true) != true) return
            if ((response.header("Content-Length")?.toLongOrNull() ?: 0) > MAX_PAGE_BYTES) return
            val page = response.request.url.toString()
            val hasTotal = waiting.get() <= 20 && SearchTotals.isWanted(page)
            val hasTime = waiting.get() <= 6
            val hasClips = PlusSettings.cardClips && hasTime
            if (!hasTotal && !hasTime) return
            val html = response.peekBody(MAX_PAGE_BYTES).string()
            waiting.incrementAndGet()
            finder.execute {
                try {
                    if (hasTotal) SearchTotals.read(html, page)
                    if (hasTime && LengthFinder.read(html, page)) SearchMetaStore.refresh()
                    val clips = if (hasClips) ClipFinder.find(html, page) else emptyList()
                    for (clip in clips) {
                        for (key in clip.keys) found.put(key, Clip(clip.url, page))
                    }
                    if (clips.isNotEmpty()) schedule()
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
    private val roots = WeakHashMap<View, Boolean>()

    /** So that all cards on screen get their turn */
    private val alreadyPlayed = HashSet<String>()
    private val broken = HashSet<String>()

    private var isPaused = false
    private var card: View? = null
    private var overlay: View? = null
    private var job: Job? = null
    private var player: ExoPlayer? = null

    private val evaluate = Runnable { safe { evaluate() } }
    private val next = Runnable { safe { finish() } }

    private val detachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            if (view === card) {
                stop()
                schedule()
            }
        }
    }

    private fun schedule(delay: Long = 500) {
        handler.removeCallbacks(evaluate)
        handler.postDelayed(evaluate, delay)
    }

    /** Called every time a card gets a video */
    fun attach(view: View, item: SearchResponse) {
        val old = cards.put(view, item)
        if (view === card && old?.url != item.url) stop()
        schedule()
    }

    fun pause() {
        isPaused = true
        handler.removeCallbacks(evaluate)
        stop()
        player?.release()
        player = null
    }

    fun resume() {
        isPaused = false
        schedule()
    }

    private fun evaluate() {
        if (isPaused || !PlusSettings.cardClips) {
            stop()
            return
        }
        val shown = cards.entries.filter { (view, _) -> view.isShown && visiblePart(view) > 0.7f }
        for ((view, _) in shown) {
            val root = view.rootView
            if (roots.put(root, true) == null) {
                root.viewTreeObserver.addOnScrollChangedListener { schedule() }
            }
        }
        val current = card
        if (current != null) {
            if (shown.any { it.key === current }) return
            stop()
        }
        val playable = shown.filter { (_, item) ->
            item.url !in broken &&
                    (clipOf(item) != null || !item.posterUrl?.let { ClipFinder.framesOf(it) }.isNullOrEmpty())
        }
        if (playable.isEmpty()) return
        val waiting = playable.filter { it.value.url !in alreadyPlayed }.ifEmpty {
            alreadyPlayed.clear()
            playable
        }
        val (view, item) = waiting.minBy { distanceToCenter(it.key) }.toPair()
        play(view, item)
    }

    private fun visiblePart(view: View): Float {
        val rect = Rect()
        if (view.width == 0 || view.height == 0 || !view.getGlobalVisibleRect(rect)) return 0f
        return rect.width().toFloat() * rect.height() / (view.width.toFloat() * view.height)
    }

    private fun distanceToCenter(view: View): Double {
        val rect = Rect()
        view.getGlobalVisibleRect(rect)
        val root = view.rootView
        return hypot(rect.exactCenterX() - root.width / 2.0, rect.exactCenterY() - root.height / 2.0)
    }

    private fun play(view: View, item: SearchResponse) {
        val image = view.findViewById<ImageView>(R.id.imageView) ?: return
        val parent = image.parent as? FrameLayout ?: return
        if (image.width == 0 || image.height == 0) return
        card = view
        alreadyPlayed += item.url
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

        val clip = clipOf(item)
        val type = clip?.url?.substringBefore('?')?.trimEnd('/')?.substringAfterLast('.')?.lowercase()
        when {
            clip == null -> playFrames(show(ImageView(view.context)), item)
            type == "gif" || type == "webp" -> playPicture(show(ImageView(view.context)), item, clip)
            else -> playVideo(show(TextureView(view.context)), item, clip)
        }
    }

    private fun playVideo(texture: TextureView, item: SearchResponse, clip: Clip) {
        texture.alpha = 0f
        // The background of a video that is not there yet is black
        texture.isOpaque = false
        val source = OkHttpDataSource.Factory(app.baseClient).setUserAgent(USER_AGENT)
            .setDefaultRequestProperties(mapOf("referer" to clip.referer))
        val exo = player ?: ExoPlayer.Builder(texture.context.applicationContext).build().apply {
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    overlay?.animate()?.alpha(1f)?.setDuration(150)?.start()
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    (overlay as? TextureView)?.crop(videoSize)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && overlay is TextureView) finish()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (overlay is TextureView) fail()
                }
            })
        }.also { player = it }
        exo.setVideoTextureView(texture)
        exo.setMediaSource(
            DefaultMediaSourceFactory(source).createMediaSource(MediaItem.fromUri(clip.url))
        )
        exo.prepare()
        exo.play()
        handler.postDelayed(next, MAX_CLIP_MS)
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
        card?.let { cards[it] }?.let { broken += it.url }
        finish()
    }

    private fun finish() {
        stop()
        schedule(200)
    }

    private fun stop() {
        handler.removeCallbacks(next)
        val old = job
        job = null
        card?.removeOnAttachStateChangeListener(detachListener)
        card = null
        val view = overlay
        overlay = null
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
