package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.core.view.children
import androidx.core.view.doOnAttach
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.Image
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.toBitmap
import coil3.dispose
import coil3.memory.MemoryCache
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.lagradost.cloudstream3.ui.ScreenPicture
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.search.Squeezed
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.ImageLoader.hasCover
import com.lagradost.cloudstream3.utils.ImageLoader.isPictureSaved
import com.lagradost.cloudstream3.utils.ImageLoader.rememberCover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.WeakHashMap

/** The covers of the cards on phones. A normal request of a view only begins when the card is
 * already on screen, so every card would be empty for a moment. These begin before that, and what
 * is in the memory is there in the first frame. */
object Covers {
    class Cover(
        val url: String,
        val headers: Map<String, String>?,
        val width: Int,
        val height: Int,
        val highQuality: Boolean = false
    ) {
        val key get() = if (highQuality) "cover hq $width $height $url" else "cover $width $height $url"
    }

    /** What comes later than this was missing on screen, so it appears softly */
    private const val AT_ONCE_MS = 50L
    private const val FADE_MS = 140L

    private val loading = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val drawing = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = HashMap<String, Deferred<ImageResult>>()

    /** Views that wait for a cover and if it is on the phone, only used on the main thread */
    private val waiting = WeakHashMap<ImageView, Boolean>()
    /** O(1) index of the most recently cached MemoryCache.Key per url so inAnySize() never scans all cache keys on scroll */
    private val knownKeys = java.util.concurrent.ConcurrentHashMap<String, MemoryCache.Key>()
    private var activeHolds = 0
    @Volatile private var lastWaitCheckMs = 0L

    /** Null if it has none or if the size is not known */
    fun of(card: SearchResponse, size: Pair<Int, Int>?, highQuality: Boolean = false): Cover? {
        val url = card.posterUrl?.takeIf { it.isNotBlank() } ?: return null
        if (size == null || size.first <= 0 || size.second <= 0) return null
        return Cover(url, card.posterHeaders, size.first, size.second, highQuality)
    }

    private fun ready(context: Context, cover: Cover): Image? {
        val key = MemoryCache.Key(cover.key)
        val img = SingletonImageLoader.get(context).memoryCache?.get(key)?.image
        if (img != null) knownKeys[cover.url] = key
        return img
    }

    /** Small first-frame copies for every site tile, sized by [MemoryBudget] */
    private val siteThumbnails = object : android.util.LruCache<String, android.graphics.Bitmap>(
        MemoryBudget.current().siteThumbnailsBytes
    ) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    private fun siteThumbnail(url: String): android.graphics.Bitmap? =
        siteThumbnails.get(url)?.takeIf { !it.isRecycled }

    fun clearSiteThumbnails() = siteThumbnails.evictAll()

    fun trimSiteThumbnails(part: Int) {
        if (part <= 0) siteThumbnails.evictAll()
        else siteThumbnails.trimToSize((siteThumbnails.maxSize() / part).coerceAtLeast(0))
    }

    fun keepSiteThumbnail(context: Context, cover: Cover) {
        if (siteThumbnail(cover.url) != null) return
        runCatching {
            val image = ready(context, cover)
            val src = image?.toBitmap() ?: HomeThumbCache.getBitmap(cover.url) ?: return
            val maxSide = 200
            val ratio = minOf(1f, maxSide.toFloat() / maxOf(src.width, src.height).coerceAtLeast(1))
            val w = (src.width * ratio).toInt().coerceAtLeast(1)
            val h = (src.height * ratio).toInt().coerceAtLeast(1)
            val readable = if (android.os.Build.VERSION.SDK_INT >= 26 &&
                src.config == android.graphics.Bitmap.Config.HARDWARE
            ) src.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else src
            if (readable == null) return
            val thumb = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565)
            android.graphics.Canvas(thumb).drawBitmap(
                readable, null, android.graphics.Rect(0, 0, w, h),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
            )
            siteThumbnails.put(cover.url, thumb)
        }
    }

    fun isReady(context: Context, cover: Cover) =
        ready(context, cover) != null || HomeThumbCache.getBitmap(cover.url) != null ||
            siteThumbnail(cover.url) != null

    /** O(1) lookup for a cached copy of this picture in memory without scanning all cache keys on the main thread */
    fun inAnySize(context: Context, url: String): Drawable? {
        val cache = SingletonImageLoader.get(context).memoryCache ?: return null
        val known = knownKeys[url]
        if (known != null) {
            cache[known]?.image?.let { return it.asDrawable(context.resources) }
            knownKeys.remove(url, known)
        }
        cache[MemoryCache.Key(url)]?.image?.let { return it.asDrawable(context.resources) }
        // Anything cached under a sized key that Covers itself did not record (hero warm, other pages)
        var best: Image? = null
        var bestKey: MemoryCache.Key? = null
        for (key in cache.keys) {
            val k = key.key
            if (k == url || (k.startsWith("cover ") && k.endsWith(" $url"))) {
                val image = cache[key]?.image ?: continue
                if (best == null || image.width > best.width) {
                    best = image
                    bestKey = key
                }
            }
        }
        if (best != null && bestKey != null) {
            knownKeys[url] = bestKey
            return best.asDrawable(context.resources)
        }
        (HomeThumbCache.getBitmap(url) ?: siteThumbnail(url))?.let { bmp ->
            return android.graphics.drawable.BitmapDrawable(context.resources, bmp)
        }
        return null
    }

    /** The same cover is only loaded once at a time, no matter how many wait for it
     * @param isOnline False to only take it if it is already on the phone */
    private fun load(context: Context, cover: Cover, isOnline: Boolean): Deferred<ImageResult> {
        val app = context.applicationContext ?: context
        val name = if (isOnline) cover.key else "saved " + cover.key
        val job = synchronized(jobs) {
            jobs.getOrPut(name) {
                loading.async(start = CoroutineStart.LAZY) {
                    try {
                        SingletonImageLoader.get(app).execute(
                            ImageRequest.Builder(app).data(KeptPictures.fileOf(cover.url) ?: cover.url)
                                .httpHeaders(ImageLoader.headersOf(cover.headers))
                                .memoryCacheKey(cover.key)
                                .size(
                                    if (cover.highQuality) (cover.width * 3) / 2 else cover.width,
                                    if (cover.highQuality) (cover.height * 3) / 2 else cover.height
                                ).scale(Scale.FILL)
                                .precision(if (cover.highQuality) Precision.EXACT else Precision.INEXACT)
                                .compactCover(Squeezed.transformationFor(cover.url))
                                .crossfade(false)
                                .networkCachePolicy(
                                    if (isOnline) CachePolicy.ENABLED else CachePolicy.DISABLED
                                ).build()
                        ).also { res ->
                            if (res is SuccessResult) {
                                knownKeys[cover.url] = MemoryCache.Key(cover.key)
                                if (cover.url.startsWith("file://")) {
                                    val bmp = (res.image.asDrawable(app.resources) as? android.graphics.drawable.BitmapDrawable)?.bitmap
                                    HomeThumbCache.putRam(cover.url, bmp)
                                }
                            }
                        }
                    } finally {
                        synchronized(jobs) { jobs.remove(name) }
                    }
                }
            }
        }
        job.start()
        return job
    }

    /** Has it in the memory before its card is on screen */
    fun prepare(context: Context, cover: Cover) {
        if (!isReady(context, cover)) load(context, cover, isOnline = true)
    }

    /** Those just outside of the screen in both directions, the next ones first
     * @param sizeOf Null for what is not a card */
    fun prepareAround(
        recyclerView: RecyclerView, cards: List<Any?>, count: Int,
        sizeOf: (SearchResponse) -> Pair<Int, Int>?
    ) {
        if (!isLayout(PHONE)) return
        val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        if (first < 0 || last < 0) return
        for (index in (last + 1..last + count) + (first - 1 downTo first - count)) {
            val card = cards.getOrNull(index) as? SearchResponse ?: continue
            prepare(recyclerView.context, of(card, sizeOf(card)) ?: continue)
        }
    }

    /** Waits until they are in the memory, but never longer than [millis] */
    suspend fun prepareAll(
        context: Context, covers: List<Cover>, millis: Long, isOnline: Boolean = true
    ) {
        val missing = covers.distinctBy { it.key }.filter { !isReady(context, it) }
        if (missing.isEmpty()) return
        withTimeoutOrNull(millis) { missing.map { load(context, it, isOnline) }.awaitAll() }
    }

    /** Only puts them on the disk, without decoding them or keeping them in the memory, and waits
     * until they are there, but never longer than [millis] */
    suspend fun saveAll(context: Context, covers: List<Cover>, millis: Long) {
        val app = context.applicationContext ?: context
        val missing = covers.distinctBy { it.url }
            .filter { KeptPictures.fileOf(it.url) == null && !app.isPictureSaved(it.url) }
        if (missing.isEmpty()) return
        withTimeoutOrNull(millis) {
            missing.map { cover ->
                loading.async {
                    SingletonImageLoader.get(app).execute(
                        ImageRequest.Builder(app).data(cover.url)
                            .httpHeaders(ImageLoader.headersOf(cover.headers))
                            .memoryCachePolicy(CachePolicy.DISABLED)
                            // Nothing is decoded, the file is only written
                            .size(32)
                            .build()
                    )
                }
            }.awaitAll()
        }
    }

    private class Upgrade(val width: Int, val height: Int)

    private val upgrades = WeakHashMap<ImageView, Upgrade>()

    /** Size for which the picture on screen was loaded, a smaller card keeps its sharper picture */
    private val resolutions = WeakHashMap<ImageView, Upgrade>()

    /** Forgets what the view was waiting for */
    fun reset(view: ImageView) {
        upgrades.remove(view)
        resolutions.remove(view)

        view.setTag(R.id.wanted_cover, null)
        view.setTag(R.id.shown_cover, null)
        waiting.remove(view)
        if (view.alpha != 1f) {
            view.animate().cancel()
            view.alpha = 1f
        }
    }

    private fun replaceSharper(view: ImageView, image: Image) {
        val bitmap = (view.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        if (bitmap != null && bitmap.width >= image.width) return
        view.setImageDrawable(image.asDrawable(view.resources))
    }

    /** Loads a sharper picture for a bigger card, the current one never disappears in between */
    fun resize(view: ImageView, width: Int, height: Int) {
        if (!isLayout(PHONE) || width <= 0 || height <= 0) return
        val old = view.getTag(R.id.shown_cover) as? Cover ?: return
        if (!view.hasCover(old.url)) {
            // The first picture is still loading; look at the size again when it arrives
            if (view.getTag(R.id.wanted_cover) != null && (old.width != width || upgrades[view] != null))
                upgrades[view] = Upgrade(width, height)
            return
        }

        val next = Cover(old.url, old.headers, width, height)
        val resolution = resolutions[view] ?: Upgrade(old.width, old.height)
        if (width <= resolution.width) {
            upgrades.remove(view)
            resolutions[view] = resolution
            if (old.width != width || old.height != height)
                view.setTag(R.id.shown_cover, next)
            return
        }

        val running = upgrades[view]
        if (running != null && running.width == width && running.height == height) return
        resolutions[view] = resolution

        val image = ready(view.context, next)
        if (image != null) {
            upgrades.remove(view)
            replaceSharper(view, image)
            resolutions[view] = Upgrade(width, height)
            view.setTag(R.id.shown_cover, next)
            return
        }

        val upgrade = Upgrade(width, height)
        upgrades[view] = upgrade
        val job = load(view.context, next, isOnline = true)
        drawing.launch {
            val result = try {
                job.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (upgrades[view] !== upgrade) return@launch
            upgrades.remove(view)
            val shown = view.getTag(R.id.shown_cover) as? Cover
            if (shown?.url != next.url || !view.hasCover(next.url)) return@launch
            if (result is SuccessResult) {
                replaceSharper(view, result.image)
                resolutions[view] = Upgrade(width, height)
                view.setTag(R.id.shown_cover, next)
            }
        }
    }

    /** @param onError Called if it does not load */
    fun show(view: ImageView, cover: Cover, onError: (Throwable) -> Unit) =
        show(view, cover, false, onError)

    /** The library never fades its covers, also when another size of one is already in memory */
    fun showInstantly(view: ImageView, cover: Cover, onError: (Throwable) -> Unit) =
        show(view, cover, true, onError)

    private fun show(view: ImageView, cover: Cover, instant: Boolean, onError: (Throwable) -> Unit) {
        // If a plugin returned a local file:// cache path that was since evicted, recover immediately instead of flashing black.
        if (cover.url.startsWith("file://")) {
            val localExists = runCatching {
                val f = java.io.File(java.net.URI(cover.url))
                f.exists() && f.length() > 0L
            }.getOrDefault(false)
            if (!localExists) {
                onError(java.io.FileNotFoundException(cover.url))
                return
            }
        }
        // The same card is drawn again after every small change.
        // Only skip when the cover is already drawn, or an active load job for this exact key is still running.
        val hasDrawable = ThumbValidity.displayed(view)
        val alreadyShown = hasDrawable && (
            view.hasCover(cover.url) || (view.getTag(R.id.shown_cover) as? Cover)?.url == cover.url
        )
        // A library card always subscribes again, so no rebind can leave it without a result.
        val inFlight = !libraryCards.containsKey(view) &&
            view.getTag(R.id.wanted_cover) == cover.key &&
            synchronized(jobs) { jobs[cover.key]?.isActive == true }
        if (alreadyShown || inFlight) {
            if (alreadyShown) saveLibraryView(view, cover.url)
            if (hasDrawable && view.alpha != 1f) {
                view.animate().cancel()
                view.alpha = 1f
            }
            return
        }
        // Whatever this view already shows of the same video stays until the new picture is there
        val kept = view.drawable?.takeIf {
            ThumbValidity.displayed(view) &&
                (view.hasCover(cover.url) || (view.getTag(R.id.shown_cover) as? Cover)?.url == cover.url)
        }
        view.dispose()
        view.setTag(R.id.imageView, null)
        reset(view)
        view.setTag(R.id.shown_cover, cover)
        val image = ready(view.context, cover)
        if (image != null) {
            view.setImageDrawable(image.asDrawable(view.resources))
            view.rememberCover(cover.url)
            saveLibraryView(view, cover.url)
            return
        }
        val homeThumb = (HomeThumbCache.getBitmap(cover.url)
            ?: if (cover.url.startsWith("file://")) HomeThumbCache.decodeLocalFileToRam(cover.url, cover.width, cover.height) else null
        )?.takeIf { ThumbValidity.usable(it) }
        if (homeThumb != null) {
            if (kept == null || !cover.highQuality) view.setImageBitmap(homeThumb)
            else view.setImageDrawable(kept)
            view.rememberCover(cover.url)
            saveLibraryView(view, cover.url)
            if (ThumbValidity.displayed(view) && (homeThumb.width >= cover.width || !cover.highQuality || cover.url.startsWith("file://")))
                return
        }
        // Keep the picture already on screen for this URL until the new one arrives.
        val fallback = kept
            ?: siteThumbnail(cover.url)?.let {
                android.graphics.drawable.BitmapDrawable(view.resources, it)
            }
            ?: (if (libraryCards.containsKey(view)) {
                LibraryThumbCache.getFromRam(cover.url)?.let {
                    android.graphics.drawable.BitmapDrawable(view.resources, it)
                }
            } else null)
            ?: inAnySize(view.context, cover.url)?.takeIf {
                (it as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { bmp ->
                    !bmp.isRecycled
                } ?: true
            }
        if (view.drawable !== fallback) view.setImageDrawable(fallback)
        if (fallback != null) {
            view.rememberCover(cover.url)
            saveLibraryView(view, cover.url)
        }
        view.setTag(R.id.wanted_cover, cover.key)
        expect(view, cover.url)
        val start = SystemClock.uptimeMillis()
        val job = load(view.context, cover, isOnline = true)
        val libraryCard = libraryCards[view]
        drawing.launch {
            val result = try {
                job.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            }
            // Save even if the card scrolled away before the download finished
            if (libraryCard != null && result is SuccessResult) {
                val app = view.context.applicationContext ?: view.context
                LibraryThumbCache.saveCard(app, libraryCard, cover.url, result.image.asDrawable(app.resources))
            }
            // It has another card now
            if (view.getTag(R.id.wanted_cover) != cover.key) return@launch
            val changedSize = upgrades[view]
            reset(view)
            view.setTag(R.id.shown_cover, cover)
            when (result) {
                is SuccessResult -> {
                    val loaded = result.image.asDrawable(view.resources)
                    val bmp = (loaded as? android.graphics.drawable.BitmapDrawable)?.bitmap
                    val invalid = loaded is android.graphics.drawable.BitmapDrawable &&
                        (bmp == null || bmp.isRecycled)
                    if (!invalid) {
                        view.setImageDrawable(loaded)
                        view.rememberCover(cover.url)
                    } else if (ThumbValidity.displayed(view)) {
                        view.rememberCover(cover.url)
                    }
                }

                is ErrorResult -> {
                    onError(result.throwable)
                }
            }
            if (changedSize != null && result is SuccessResult)
                resize(view, changedSize.width, changedSize.height)
        }
    }

    private val libraryCards = WeakHashMap<ImageView, SearchResponse>()

    fun attachLibrary(view: ImageView, card: SearchResponse?) {
        if (card == null) libraryCards.remove(view) else libraryCards[view] = card
    }

    private fun saveLibraryView(view: ImageView, loadedUrl: String? = null) {
        val card = libraryCards[view] ?: return
        val drawable = view.drawable ?: return
        val url = loadedUrl ?: (view.getTag(R.id.imageView) as? String) ?: return
        // Never persist a placeholder or an image left over from another card
        if (!view.hasCover(url)) return
        if (view.getTag(R.id.wanted_cover) is String &&
            (view.getTag(R.id.wanted_cover) as String).startsWith("default|")
        ) return
        LibraryThumbCache.saveCard(view.context, card, url, drawable)
    }

    private fun isOnScreen(view: View) =
        view.isAttachedToWindow && view.isShown && view.getGlobalVisibleRect(Rect())

    /** Other small pictures that the page should not appear without */
    fun expect(view: ImageView, url: String) {
        waiting[view] = true
        val app = view.context.applicationContext ?: return
        // Reading files here would stop whatever is scrolled
        drawing.launch {
            val isSaved = withContext(Dispatchers.IO) {
                KeptPictures.fileOf(url) != null || app.isPictureSaved(url)
            }
            if (isSaved || view !in waiting) return@launch
            val wanted = view.getTag(R.id.wanted_cover) as? String
            if (wanted == null || wanted.endsWith(" $url")) waiting[view] = false
        }
    }

    fun arrived(view: ImageView) {
        waiting.remove(view)
    }

    /** All that are on screen in this page */
    fun on(root: View): List<Cover> {
        if (!root.isVisible) return emptyList()
        val result = ArrayList<Cover>()
        collectOn(root, result)
        return result
    }

    private fun collectOn(view: View, out: MutableList<Cover>) {
        if (!view.isVisible) return
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collectOn(view.getChildAt(i), out)
            return
        }
        val cover = view.getTag(R.id.shown_cover) as? Cover ?: return
        if (isOnScreen(view)) out += cover
    }

    /** Covers that are on the phone but not on screen yet, those from the internet may take long */
    fun isWaiting(isOnline: Boolean = false): Boolean {
        lastWaitCheckMs = SystemClock.uptimeMillis()
        return waiting.alive().any { (view, isSaved) -> (isSaved || isOnline) && isOnScreen(view) }
    }

    /** What was on screen before stays until the page is complete, so that nothing of it comes a
     * moment later. Never longer than [millis].
     * @param isReady What the page shows is there */
    fun hold(
        root: View, millis: Long, isAnimated: Boolean = false, isReady: () -> Boolean = { true }
    ) {
        if (!isLayout(PHONE)) return
        if (isAnimated && ScreenPicture.takeDirect()) return
        // Better, as nothing has to stop for it
        if (ScreenPicture.waitFor(millis, isAnimated) { root.isLaidOut && isReady() }) return
        root.doOnAttach {
            val observer = root.viewTreeObserver
            val start = SystemClock.uptimeMillis()
            activeHolds++
            observer.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    // A page that is made before it is opened is not on screen, nothing waits for it
                    if (root.isAttachedToWindow && root.isShown &&
                        SystemClock.uptimeMillis() - start < millis && (!isReady() || isWaiting())
                    ) return false
                    activeHolds = (activeHolds - 1).coerceAtLeast(0)
                    (if (observer.isAlive) observer else root.viewTreeObserver)
                        .removeOnPreDrawListener(this)
                    return true
                }
            })
        }
    }
}
