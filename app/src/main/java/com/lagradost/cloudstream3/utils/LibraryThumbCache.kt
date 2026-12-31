package com.lagradost.cloudstream3.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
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
    private const val MAX_RAM = 160
    private const val START_PER_FOLDER = 24

    private val ram = ConcurrentHashMap<String, Bitmap>()
    /** Decoded at the start by file name, before the bookmark scan knows which URL they belong to */
    private val earlyFiles = ConcurrentHashMap<String, Bitmap>()
    private val order = ArrayDeque<String>()
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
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

    /** Background only: decode the saved tiny file of [url] into the memory */
    private fun decodeIntoRam(app: Context, url: String) {
        if (ram.containsKey(url)) return
        val file = fileOf(app, url)
        if (!file.isFile || file.length() == 0L) {
            missing += url
            return
        }
        val bitmap = decode(file)
        if (bitmap == null) missing += url else remember(url, bitmap)
    }

    private fun decode(file: File): Bitmap? = runCatching {
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        )
    }.getOrNull()

    /** The picture of this cover only if it is already decoded in the memory. Never touches the disk. */
    fun getFromRam(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        ram[url]?.let { if (!it.isRecycled) return it }
        val early = earlyFiles.remove(nameOf(url))?.takeIf { !it.isRecycled } ?: return null
        remember(url, early)
        return early
    }

    /** The picture of this cover, from the memory or straight from its tiny file. Main thread safe. */
    fun getBitmap(context: Context, url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        getFromRam(url)?.let { return it }
        // Binding a card must never wait for the disk: read the tiny file in the background instead
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            if (url !in missing) {
                val app = context.applicationContext ?: context
                scope.launch { runCatching { decodeIntoRam(app, url) } }
            }
            return null
        }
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
     * Puts the tiny picture on the card before it is bound.
     * @return true when a bitmap was applied synchronously so the caller can skip Coil completely.
     */
    fun apply(view: ImageView?, card: SearchResponse, size: Pair<Int, Int>?): Boolean {
        if (view == null) return false
        val found = CoverFinder.peek(card)
        val url = found?.url ?: card.posterUrl?.takeIf { it.isNotBlank() } ?: return false
        val bitmap = getBitmap(view.context, url) ?: card.posterUrl?.takeIf { it != url }?.let {
            getBitmap(view.context, it)
        }
        val width = size?.first?.takeIf { it > 0 } ?: 1
        val height = size?.second?.takeIf { it > 0 } ?: 1
        if (bitmap == null) {
            // Not in memory yet: getBitmap started reading the tiny file in the background.
            // Put it on the card as soon as it is decoded, unless the card shows something else by then.
            val wanted = Covers.Cover(url, found?.headers ?: card.posterHeaders, width, height)
            fun applyLater(triesLeft: Int) {
              view.postDelayed({
                if (ram[url] == null && getFromRam(url) == null) {
                    if (triesLeft > 0) applyLater(triesLeft - 1)
                    return@postDelayed
                }
                val late = ram[url] ?: return@postDelayed
                if (view.getTag(R_WANTED) != wanted.key && view.getTag(R_SHOWN) != wanted &&
                    view.drawable != null
                ) return@postDelayed
                if (view.drawable != null && view.getTag(R_SHOWN) is Covers.Cover &&
                    (view.getTag(R_SHOWN) as Covers.Cover).url == url
                ) return@postDelayed
                show(view, late, url, wanted)
              }, 40L)
            }
            applyLater(8)
            return false
        }
        val shownUrl = if (ram[url] === bitmap) url else card.posterUrl ?: url
        show(view, bitmap, shownUrl, Covers.Cover(shownUrl, found?.headers ?: card.posterHeaders, width, height))
        return true
    }

    private fun show(view: ImageView, bitmap: Bitmap, shownUrl: String, cover: Covers.Cover) {
        view.animate().cancel()
        view.alpha = 1f
        view.setImageBitmap(bitmap)
        view.rememberCover(shownUrl)
        view.setTag(R_SHOWN, cover)
        view.setTag(R_WANTED, null)
    }

    /** Immediately saves a loaded Drawable into the local thumb cache (RAM + disk). */
    fun saveDrawable(context: Context, url: String?, drawable: Drawable?) {
        if (url.isNullOrBlank() || drawable == null) return
        if (ram.containsKey(url)) return
        val bmp = (drawable as? BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled } ?: return
        val app = context.applicationContext ?: context
        scope.launch {
            runCatching {
                val target = fileOf(app, url)
                val small = scale(bmp)
                remember(url, small)
                missing.remove(url)
                if (!target.isFile || target.length() == 0L) {
                    folder(app).mkdirs()
                    val temp = File(folder(app), target.name + ".tmp")
                    temp.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 78, it) }
                    if (!temp.renameTo(target)) temp.delete()
                }
            }
        }
    }

    /** Warms a single cover URL into RAM + disk immediately (e.g. right after Add-by-URL). */
    fun warmSingle(context: Context, url: String?, headers: Map<String, String>? = null) {
        if (url.isNullOrBlank()) return
        val app = context.applicationContext ?: context
        scope.launch { ensure(app, url, headers) }
    }

    private val R_SHOWN = com.lagradost.cloudstream3.R.id.shown_cover
    private val R_WANTED = com.lagradost.cloudstream3.R.id.wanted_cover

    /** Reads the saved thumbnails of every Library folder at the start of the app */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext ?: context
        // Saved tiny files first, without waiting for the bookmark scan, so the first folder
        // cards have their pictures in memory right after the start
        scope.launch {
            runCatching {
                val files = folder(app).listFiles().orEmpty()
                    .filter { it.isFile && it.name.endsWith(".jpg") && it.length() > 0L }
                    .sortedByDescending { it.lastModified() }
                for (file in files.take(MAX_RAM)) {
                    if (ram.size >= MAX_RAM) break
                    decode(file)?.let { earlyFiles[file.name] = it }
                }
            }
        }
        scope.launch {
            runCatching {
                val folders = readFolders()
                // Phase 1: Decode ALL already-saved disk files for visible cards first (fast, local I/O)
                val toDownload = ArrayList<Pair<String, Map<String, String>?>>()
                for (items in folders) {
                    for (pair in items.take(START_PER_FOLDER)) {
                        val (url, _) = pair
                        if (ram.containsKey(url)) continue
                        val file = fileOf(app, url)
                        if (file.isFile && file.length() > 0L) {
                            decode(file)?.let { remember(url, it) }
                        } else {
                            toDownload += pair
                        }
                    }
                }
                // Phase 2: Download missing visible covers in PARALLEL (up to 6 at once)
                for ((url, headers) in toDownload) {
                    scope.launch { ensure(app, url, headers) }
                }
                // Phase 3: Warm remaining off-screen covers in background
                for (items in folders) {
                    for ((url, headers) in items.drop(START_PER_FOLDER)) {
                        if (ram.containsKey(url)) continue
                        val file = fileOf(app, url)
                        if (file.isFile && file.length() > 0L) {
                            if (ram.size < MAX_RAM) decode(file)?.let { remember(url, it) }
                        } else {
                            scope.launch { ensure(app, url, headers) }
                        }
                    }
                }
            }
        }
    }

    private fun readFolders(): List<List<Pair<String, Map<String, String>?>>> {
        val byState = HashMap<WatchType, MutableList<Triple<Long, String, Map<String, String>?>>>()
        for (id in getAllWatchStateIds().orEmpty()) {
            val state = getResultWatchState(id)
            if (state == WatchType.NONE || state == WatchType.HIDDEN) continue
            val data = getBookmarkedData(id) ?: continue
            val poster = data.posterUrl?.takeIf { it.isNotBlank() } ?: continue
            byState.getOrPut(state) { ArrayList() } += Triple(data.latestUpdatedTime, poster, data.posterHeaders)
        }
        val favorites = byState[WatchType.WATCHING].orEmpty()
            .sortedByDescending { it.first }
            .map { it.second to it.third }
        val liked = LikedVideos.all().mapNotNull { data ->
            data.posterUrl?.takeIf { it.isNotBlank() }?.let { it to data.posterHeaders }
        }
        val others = byState.filterKeys { it != WatchType.WATCHING }.values.map { list ->
            list.sortedByDescending { it.first }.map { it.second to it.third }
        }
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
            val toDownload = ArrayList<Pair<String, Map<String, String>?>>()
            for (card in ordered) {
                val url = CoverFinder.peek(card)?.url ?: card.posterUrl?.takeIf { it.isNotBlank() } ?: continue
                wanted += nameOf(url)
                card.posterUrl?.takeIf { it.isNotBlank() }?.let { wanted += nameOf(it) }
                if (ram.containsKey(url)) continue
                val file = fileOf(app, url)
                if (file.isFile && file.length() > 0L) {
                    if (ram.size < MAX_RAM) decode(file)?.let { remember(url, it) }
                } else {
                    toDownload += url to card.posterHeaders
                }
            }
            for ((url, headers) in toDownload) {
                scope.launch { ensure(app, url, headers) }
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
        if (target.isFile && target.length() > 0L) {
            if (!ram.containsKey(url)) decode(target)?.let { remember(url, it) }
            missing.remove(url)
            return
        }
        if (!inFlight.add(url)) return
        try {
            slots.withPermit {
                if (target.isFile && target.length() > 0L) {
                    if (!ram.containsKey(url)) decode(target)?.let { remember(url, it) }
                    missing.remove(url)
                    return@withPermit
                }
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
                    val bitmap = source ?: return@runCatching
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
        } finally {
            inFlight.remove(url)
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
