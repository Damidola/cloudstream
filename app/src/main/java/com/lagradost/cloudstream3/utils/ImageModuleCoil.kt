package com.lagradost.cloudstream3.utils

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Build.VERSION.SDK_INT
import android.util.Log
import android.widget.ImageView
import androidx.annotation.DrawableRes
import coil3.EventListener
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.decode.BitmapFactoryDecoder
import coil3.disk.DiskCache
import coil3.dispose
import coil3.intercept.Interceptor
import coil3.load
import coil3.memory.MemoryCache
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.request.crossfade
import coil3.toBitmap
import coil3.util.DebugLogger
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.network.buildDefaultClientWithoutCache
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Dispatcher
import okio.Path.Companion.toOkioPath
import java.io.File
import java.nio.ByteBuffer

object ImageLoader {
    private const val TAG = "CoilImgLoader"

    /** About 300 cards, a picture that is read from the disk again flashes while scrolling */
    private const val MAX_PICTURES = 140L * 1024 * 1024
    private const val MIN_PICTURES = 48L * 1024 * 1024

    /** The pictures are not in the memory that Android counts for an app, so only what the whole
     * phone has is important. Before Android 8 they are. */
    private fun memoryFor(context: Context): Long {
        val heap = Runtime.getRuntime().maxMemory() / 5
        if (SDK_INT < Build.VERSION_CODES.O) return minOf(heap, MAX_PICTURES)
        val phone = safe {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }.totalMem
        } ?: return minOf(heap, MAX_PICTURES)
        return (phone / 24).coerceIn(MIN_PICTURES, MAX_PICTURES)
    }

    /** Pictures that are not on screen, they are still on the disk */
    fun Context.trimPictures(part: Int) {
        val cache = SingletonImageLoader.get(this).memoryCache ?: return
        if (part <= 0) cache.clear() else cache.trimToSize(cache.maxSize / part)
    }

    /** A cover that is still being loaded ahead is not loaded a second time for its card, it
     * waits for the first one and then reads it from the disk */
    private class OneDownload : Interceptor {
        private class Turn {
            val mutex = Mutex()
            var users = 0
        }

        private val turns = HashMap<String, Turn>()

        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val url = (chain.request.data as? String)?.takeIf { it.startsWith("http") }
                ?: return chain.proceed()
            val turn = synchronized(turns) { turns.getOrPut(url) { Turn() }.also { it.users++ } }
            try {
                return turn.mutex.withLock { chain.proceed() }
            } finally {
                synchronized(turns) { if (--turn.users == 0) turns.remove(url) }
            }
        }
    }

    internal fun buildImageLoader(context: PlatformContext): ImageLoader {
        val isBrokenHardware = hasPotentialBrokenHardware()
        return ImageLoader.Builder(context)
            .crossfade(false)
            .precision(coil3.size.Precision.INEXACT)
            .allowHardware(SDK_INT >= 28 && !isBrokenHardware)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(memoryFor(context))
                    // Otherwise every page has to load its pictures again after going back to it
                    .strongReferencesEnabled(true)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve(AppCache.PICTURES).toOkioPath())
                    // A percentage would never be more than 250 MB, which is less than a day
                    .maxSizeBytes(700L * 1024 * 1024)
                    .build()
            }
            /** Pass interceptors with care, unnecessary passing tokens to servers
            or image hosting services causes unauthorized exceptions **/
            .components {
                add(OneDownload())
                add(CoverMemory.Factory(useBitmapFactory = isBrokenHardware))
                add(OkHttpNetworkFetcherFactory(callFactory = {
                    // Covers are already kept in Coil's disk cache above, so skip the shared HTTP cache
                    buildDefaultClientWithoutCache(context).newBuilder()
                        // The covers of a page often come from the same address
                        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 6 })
                        .build()
                }))
                if (isBrokenHardware) {
                    add(BitmapFactoryDecoder.Factory())
                } // sw decoder
            }
            .apply {
                if (isBrokenHardware) { // coil will auto choose optimal config on modern device
                    bitmapConfig(Bitmap.Config.ARGB_8888)
                }
                setupCoilLogger()
            }
            .build()
    }

    /** DebugLogger on debug builds which won't slow down release builds & use EventListener for
    Errors on release builds. **/
    internal fun ImageLoader.Builder.setupCoilLogger() {
        if (BuildConfig.DEBUG) {
            logger(DebugLogger())
        } else {
            eventListener(object : EventListener() {
                override fun onError(request: ImageRequest, result: ErrorResult) {
                    super.onError(request, result)
                    Log.e(TAG, "Image load error: ${result.throwable.message ?: result.throwable}")
                    Log.e(TAG, "  URL: ${request.data}")
                    Log.e(TAG, "  allowHardware: ${request.allowHardware}")
                    Log.e(TAG, "  hardware: ${Build.HARDWARE}, board: ${Build.BOARD}")
                }
            })
        }
    }

    /** coil's built in loader attached w/ global synchronized instance **/
    private fun ImageView.loadImageInternal(
        imageData: Any?,
        headers: Map<String, String>? = null,
        builder: ImageRequest.Builder.() -> Unit = {} // for placeholder, error & transformations
    ) {
        if (imageData is String && imageData.isNotBlank() && drawable != null && getTag(R.id.imageView) == imageData) {
            return
        }
        // clear image to avoid loading & flickering issue at fast scrolling (~recycler view/lazy column)
        this.dispose()
        setTag(R.id.imageView, null)
        if (imageData == null) return
        // setImageResource is better than coil3 on resources due to attr
        if (imageData is Int) {
            this.setImageResource(imageData); return
        }
        // Do NOT set R.id.imageView tag before the image finishes loading:
        // rememberCover(url) sets it strictly on onSuccess so placeholders/failed loads are never skipped.
        // headers can be overridden by extensions.
        this.load(imageData, SingletonImageLoader.get(context)) {
            this.httpHeaders(headersOf(headers))
            builder() // if passed
        }
    }

    /** The last ones that were asked for */
    private val preloaded = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Unit>?
        ): Boolean = size > 1000
    }

    /** Only puts it on the disk, so that it does not have to be downloaded when it is shown */
    fun Context.preloadImage(url: String, headers: Map<String, String>?) {
        synchronized(preloaded) { if (preloaded.put(url, Unit) != null) return }
        SingletonImageLoader.get(this).enqueue(
            diskRequest(url, headers).newBuilder().listener(
                // Not there yet, so it may be asked for again
                onCancel = { synchronized(preloaded) { preloaded.remove(url) } },
                onError = { _, _ -> synchronized(preloaded) { preloaded.remove(url) } }
            ).build()
        )
    }

    fun Context.isPictureSaved(url: String): Boolean = safe {
        SingletonImageLoader.get(this).diskCache?.openSnapshot(url)?.use { true }
    } ?: false

    /** Has to be called when the cover is there */
    fun ImageView.rememberCover(url: String) = setTag(R.id.imageView, url)

    /** The same card is drawn again after every small change, loading its cover again would flash */
    fun ImageView.hasCover(url: String) = drawable != null && getTag(R.id.imageView) == url

    /** A small copy whose pixels can be read, null if it does not load */
    suspend fun Context.loadBitmap(url: String, headers: Map<String, String>?, size: Int): Bitmap? {
        val request = ImageRequest.Builder(this).data(url).httpHeaders(headersOf(headers))
            .memoryCachePolicy(CachePolicy.DISABLED).allowHardware(false).size(size).build()
        return (SingletonImageLoader.get(this).execute(request) as? SuccessResult)?.image?.toBitmap()
    }

    private fun Context.diskRequest(url: String, headers: Map<String, String>?) =
        ImageRequest.Builder(this).data(url)
            .httpHeaders(headersOf(headers))
            .memoryCachePolicy(CachePolicy.DISABLED)
            .size(32)
            .build()

    internal fun headersOf(headers: Map<String, String>?) =
        NetworkHeaders.Builder().also { headerBuilder ->
            headerBuilder["User-Agent"] = USER_AGENT
            headers?.forEach { (key, value) -> headerBuilder[key] = value }
        }.build()

    private fun hasPotentialBrokenHardware(): Boolean {
        val hardware = Build.HARDWARE?.lowercase() ?: ""
        val board = Build.BOARD?.lowercase() ?: ""
        val model = Build.MODEL?.lowercase() ?: ""
        val manufacturer = Build.MANUFACTURER?.lowercase() ?: ""
        val allwinnerPatterns = listOf("sun50iw9", "h713", "allwinner", "sunxi")
        val problematicModels =
            listOf("hy320", "hy300", "a10plus", "magcubic", "sinoy", "android tv box")
        return allwinnerPatterns.any { it in hardware || it in board || it in manufacturer } ||
                problematicModels.any { it in model }
    }

    /** TYPE_SAFE_LOADERS **/
    fun ImageView.loadImage(
        imageData: UiImage?,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = when (imageData) {
        is UiImage.Image -> loadImageInternal(
            imageData = imageData.url,
            headers = imageData.headers,
            builder = builder
        )

        is UiImage.Bitmap -> loadImageInternal(imageData = imageData.bitmap, builder = builder)
        is UiImage.Drawable -> loadImageInternal(imageData = imageData.resId, builder = builder)
        null -> loadImageInternal(null, builder = builder)
    }

    fun ImageView.loadImage(
        imageData: String?,
        headers: Map<String, String>? = null,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = loadImageInternal(imageData = imageData, headers = headers, builder = builder)

    fun ImageView.loadImage(
        imageData: Uri?,
        headers: Map<String, String>? = null,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = loadImageInternal(imageData = imageData, headers = headers, builder = builder)

    fun ImageView.loadImage(
        imageData: File?,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = loadImageInternal(imageData = imageData, builder = builder)

    fun ImageView.loadImage(
        @DrawableRes imageData: Int?,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = loadImageInternal(imageData = imageData, builder = builder)

    fun ImageView.loadImage(
        imageData: Drawable?,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = loadImageInternal(imageData = imageData, builder = builder)

    fun ImageView.loadImage(
        imageData: Bitmap?,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = loadImageInternal(imageData = imageData, builder = builder)

    fun ImageView.loadImage(
        imageData: ByteArray?,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = loadImageInternal(imageData = imageData, builder = builder)

    fun ImageView.loadImage(
        imageData: ByteBuffer?,
        builder: ImageRequest.Builder.() -> Unit = {}
    ) = loadImageInternal(imageData = imageData, builder = builder)
}
