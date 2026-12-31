package com.lagradost.cloudstream3.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.ImageView
import coil3.SingletonImageLoader
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.search.CoverFinder
import com.lagradost.cloudstream3.ui.shorts.LikedVideos
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllWatchStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultWatchState
import com.lagradost.cloudstream3.utils.ImageLoader.rememberCover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Tiny copies of the covers of every Library folder (Favorites, TikTok likes, the watch lists).
 * They live in filesDir/library_thumbs and in a map that neither Coil nor onTrimMemory empties,
 * so a Library card has its picture in the first frame instead of waiting for Coil, the disk
 * cache or the network.
 */
object LibraryThumbCache {
    private const val FOLDER = "library_thumbs"
    private const val MAX_EDGE = 300
    private const val MAX_RAM = 120
    private const val START_PER_FOLDER = 16

    private val ram = ConcurrentHashMap<String, Bitmap>()
    private val order = ArrayDeque<String>()
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(6)
    @Volatile private var started = false

    private fun nameOf(url: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
        return digest.joinToString("") { "%02x".format(it) } + ".jpg"
    }

    private fun folder(context: Context) = File(context.filesDir, FOLDER)

    private fun fileOf(context: Context, url: String) = File(folder(context), nameOf(url))

    private fun remember(url: String, bitmap: Bitmap) {
        if (ram.put(url, bitmap) == null) synchronized(order) {
            order.addLast(url)
            while (order.size > MAX_RAM) {
                val oldest = order.removeFirstOrNull() ?: break
                ram.remove(oldest)
            }
        }
    }

    private fun decode(file: File): Bitmap? = runCatching {
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        )
    }.getOrNull()

    /** The picture of this cover, from the memory or straight from its tiny file. Main thread safe. */
    fun getBitmap(context: Context, url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        ram[url]?.let { if (!it.isRecycled) return it }
        if (url in missing) return null
        val file = fileOf(context.applicationContext ?: context, url)
        if (!file.isFile || file.length() == 0L) {
            missing += url
            return null
        }
        val bitmap = decode(file)
        if (bitmap == null) {
            missing += url
            return null
        }
        remember(url, bitmap)
        return bitmap
    }

    /**
     * Puts the tiny picture on the card before it is bound, so the binding finds it already shown
     * and neither clears it nor loads it again.
     */
    fun apply(view: ImageView?, card: SearchResponse, size: Pair<Int, Int>?) {
        if (view == null) return
        val found = CoverFinder.peek(card)
        val url = found?.url ?: card.posterUrl?.takeIf { it.isNotBlank() } ?: return
        val bitmap = getBitmap(view.context, url) ?: card.posterUrl?.takeIf { it != url }?.let {
            getBitmap(view.context, it)
        } ?: return
        val shownUrl = if (ram[url] === bitmap) url else card.posterUrl ?: url
        view.animate().cancel()
        view.alpha = 1f
        view.setImageBitmap(bitmap)
        view.rememberCover(shownUrl)
        val width = size?.first?.takeIf { it > 0 } ?: 1
        val height = size?.second?.takeIf { it > 0 } ?: 1
        view.setTag(R_SHOWN(view), Covers.Cover(shownUrl, found?.headers ?: card.posterHeaders, width, height))
        view.setTag(R_WANTED(view), null)
    }

    private fun R_SHOWN(view: ImageView) = com.lagradost.cloudstream3.R.id.shown_cover
    private fun R_WANTED(view: ImageView) = com.lagradost.cloudstream3.R.id.wanted_cover

    /** Reads the saved thumbnails of every Library folder at the start of the app */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext ?: context
        scope.launch {
            runCatching {
                val folders = readFolders()
                // The first cards of every folder first, they are the ones on screen when it opens
                for (items in folders) for ((url, headers) in items.take(START_PER_FOLDER)) {
                    val file = fileOf(app, url)
                    if (file.isFile) decode(file)?.let { remember(url, it) }
                    else ensure(app, url, headers)
                }
                for (items in folders) for ((url, headers) in items.drop(START_PER_FOLDER)) {
                    val file = fileOf(app, url)
                    if (file.isFile) {
                        if (ram.size < MAX_RAM) decode(file)?.let { remember(url, it) }
                    } else ensure(app, url, headers)
                }
            }
        }
    }

    private class Item(val url: String, val headers: Map<String, String>?)

    private fun readFolders(): List<List<Pair<String, Map<String, String>?>>> {
        val byState = HashMap<WatchType, MutableList<Pair<String, Map<String, String>?>>>()
        for (id in getAllWatchStateIds().orEmpty()) {
            val state = getResultWatchState(id)
            if (state == WatchType.NONE || state == WatchType.HIDDEN) continue
            val data = getBookmarkedData(id) ?: continue
            val poster = data.posterUrl?.takeIf { it.isNotBlank() } ?: continue
            byState.getOrPut(state) { ArrayList() } += poster to data.posterHeaders
        }
        val favorites = byState[WatchType.WATCHING].orEmpty().sortedByDescending { 0 }
        val liked = LikedVideos.all().mapNotNull { data ->
            data.posterUrl?.takeIf { it.isNotBlank() }?.let { it to data.posterHeaders }
        }
        val others = byState.filterKeys { it != WatchType.WATCHING }.values.toList()
        return listOf(favorites, liked) + others
    }

    /** Every item of these Library pages gets its tiny picture, the ones of the opened folder first */
    fun rememberPages(context: Context, pages: List<List<SearchResponse>>, active: Int) {
        val app = context.applicationContext ?: context
        val ordered = ArrayList<SearchResponse>()
        pages.getOrNull(active)?.let { ordered += it }
        pages.forEachIndexed { index, page -> if (index != active) ordered += page }
        scope.launch {
            val wanted = HashSet<String>()
            for (card in ordered) {
                val url = CoverFinder.peek(card)?.url ?: card.posterUrl?.takeIf { it.isNotBlank() } ?: continue
                wanted += nameOf(url)
                card.posterUrl?.takeIf { it.isNotBlank() }?.let { wanted += nameOf(it) }
                if (ram.containsKey(url)) continue
                val file = fileOf(app, url)
                if (file.isFile) {
                    if (ram.size < MAX_RAM) decode(file)?.let { remember(url, it) }
                } else ensure(app, url, card.posterHeaders)
            }
            if (wanted.isNotEmpty()) runCatching {
                for (file in folder(app).listFiles().orEmpty()) {
                    if (file.name.endsWith(".tmp")) continue
                    if (file.name !in wanted) file.delete()
                }
            }
        }
    }

    private suspend fun ensure(context: Context, url: String, headers: Map<String, String>?) {
        val target = fileOf(context, url)
        if (target.isFile && target.length() > 0) return
        missing.remove(url)
        slots.withPermit {
            if (target.isFile && target.length() > 0) return
            runCatching {
                val kept = KeptPictures.fileOf(url)?.takeIf { it.isFile }
                val source: Bitmap? = if (kept != null) decodeScaled(kept) else {
                    val result = SingletonImageLoader.get(context).execute(
                        ImageRequest.Builder(context)
                            .data(url)
                            .httpHeaders(ImageLoader.headersOf(headers))
                            .size(MAX_EDGE)
                            .allowHardware(false)
                            .build()
                    )
                    (result as? SuccessResult)?.image?.toBitmap()
                }
                val bitmap = source ?: return
                val small = scale(bitmap)
                folder(context).mkdirs()
                val temp = File(folder(context), target.name + ".tmp")
                temp.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 78, it) }
                if (temp.renameTo(target)) {
                    missing.remove(url)
                    if (!ram.containsKey(url)) remember(url, small)
                } else temp.delete()
            }
        }
    }

    private fun decodeScaled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        )
    }

    private fun scale(bitmap: Bitmap): Bitmap {
        val edge = maxOf(bitmap.width, bitmap.height)
        if (edge <= MAX_EDGE || edge <= 0) return bitmap
        val factor = MAX_EDGE.toFloat() / edge
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * factor).toInt().coerceAtLeast(1),
            (bitmap.height * factor).toInt().coerceAtLeast(1),
            true
        )
    }
}
