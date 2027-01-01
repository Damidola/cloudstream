package com.lagradost.cloudstream3.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import coil3.SingletonImageLoader
import coil3.dispose
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.asDrawable
import com.lagradost.cloudstream3.utils.CoverMemory.compactCover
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
import kotlinx.coroutines.withContext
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
    private val maxRam: Int get() = MemoryBudget.current().libraryThumbMaxEntries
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
        if (!ThumbValidity.usable(bitmap)) return
        synchronized(order) {
            ram[url] = bitmap
            order.remove(url)
            order.addLast(url)
            while (order.size > maxRam) {
                val oldest = order.removeFirstOrNull() ?: break
                ram.remove(oldest)
            }
        }
    }

    fun trimMemory(part: Int) {
        earlyFiles.clear()
        synchronized(order) {
            val keep = if (part <= 0) 0 else (maxRam / part).coerceAtLeast(0)
            while (order.size > keep) {
                val oldest = order.removeFirstOrNull() ?: break
                ram.remove(oldest)
            }
            if (keep == 0) ram.clear()
        }
    }

    private fun cardKey(card: SearchResponse) = "library-card|" + card.apiName + "|" + card.url

    private fun cardBitmap(context: Context, card: SearchResponse): Bitmap? =
        getBitmap(context, cardKey(card))

    /** Background only: decode the saved tiny file of [url] into the memory */
    private fun decodeIntoRam(app: Context, url: String) {
        if (valid(ram[url]) != null) return
        val file = fileOf(app, url)
        synchronized(writeLock) {
            if (!file.isFile || file.length() == 0L) {
                if (file.exists()) file.delete()
                persisted.remove(url)
                missing += url
                return
            }
            val bitmap = decode(file)
            if (bitmap == null) {
                file.delete()
                persisted.remove(url)
                missing += url
            } else {
                missing.remove(url)
                remember(url, bitmap)
            }
        }
    }

    private fun valid(bitmap: Bitmap?): Bitmap? =
        bitmap?.takeIf { ThumbValidity.usable(it) }

    fun hasDrawable(view: ImageView?): Boolean {
        val drawable = view?.drawable ?: return false
        if (drawable is BitmapDrawable) return valid(drawable.bitmap) != null
        if (drawable.alpha == 0) return false
        return true
    }

    private fun decode(file: File): Bitmap? = if (!file.isFile || file.length() == 0L) null else runCatching {
        valid(BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        ))
    }.getOrNull()

    /** The picture of this cover only if it is already decoded in the memory. Never touches the disk. */
    fun getFromRam(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        valid(ram[url])?.let { return it }
        val early = earlyFiles.remove(nameOf(url))?.takeIf { valid(it) != null } ?: return null
        remember(url, early)
        return early
    }

    fun getCardFromRam(card: SearchResponse): Bitmap? =
        getFromRam(cardKey(card))

    /** The picture of this cover, from the memory or a background read of its tiny file. */
    fun getBitmap(context: Context, url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        getFromRam(url)?.let { return it }
        val app = context.applicationContext ?: context
        // Binding a card must never wait for the disk: read the tiny file in the background instead
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            if (url !in missing && reading.add(url)) {
                scope.launch {
                    try {
                        runCatching { decodeIntoRam(app, url) }
                    } finally {
                        reading.remove(url)
                    }
                }
            }
            return null
        }
        if (url in missing) return null
        decodeIntoRam(app, url)
        return getFromRam(url)
    }

    private val reading = ConcurrentHashMap.newKeySet<String>()
    private val bindings = java.util.WeakHashMap<ImageView, Any>()

    /**
     * Puts the tiny picture on the card before it is bound.
     * @return true only when a valid bitmap from RAM was applied synchronously.
     */
    fun apply(view: ImageView?, card: SearchResponse, size: Pair<Int, Int>?): Boolean {
        if (view == null) return false
        val binding = Any()
        bindings[view] = binding
        val found = CoverFinder.peek(card)
        val key = cardKey(card)
        val alias = getFromRam(key)
        val url = found?.url ?: card.posterUrl?.takeIf { it.isNotBlank() } ?: key
        var bitmap = (if (found != null) alias else null)
            ?: getFromRam(url)
            ?: card.posterUrl?.takeIf { it != url }?.let { getFromRam(it) }
            ?: alias
            ?: getFromRam(key)
        if (bitmap == null) {
            bitmap = valid(HomeThumbCache.getBitmap(url))
                ?: card.posterUrl?.let { valid(HomeThumbCache.getBitmap(it)) }
            bitmap?.let {
                saveDrawable(view.context, url, BitmapDrawable(view.resources, it))
            }
        }
        val width = size?.first?.takeIf { it > 0 } ?: 1
        val height = size?.second?.takeIf { it > 0 } ?: 1
        val initial = valid(bitmap)
        if (initial == null) {
            val wanted = Covers.Cover(url, found?.headers ?: card.posterHeaders, width, height)
            val keys = linkedSetOf(url)
            card.posterUrl?.takeIf { it.isNotBlank() }?.let { keys += it }
            keys += key
            val app = view.context.applicationContext ?: view.context
            val ref = java.lang.ref.WeakReference(view)
            scope.launch {
                var lateKey: String? = null
                var late: Bitmap? = null
                for (candidate in keys) {
                    val decoded = runCatching {
                        getFromRam(candidate) ?: run {
                            if (candidate !in missing) decodeIntoRam(app, candidate)
                            getFromRam(candidate)
                        }
                    }.getOrNull()
                    if (decoded != null) {
                        lateKey = candidate
                        late = decoded
                        break
                    }
                }
                val picture = valid(late) ?: return@launch
                val shown = lateKey?.takeUnless { it == key } ?: url
                withContext(Dispatchers.Main) {
                    val target = ref.get() ?: return@withContext
                    if (bindings[target] !== binding || hasDrawable(target)) return@withContext
                    if (valid(picture) == null) return@withContext
                    val pending = target.getTag(R_WANTED)
                    show(target, picture, shown, Covers.Cover(
                        shown, wanted.headers, width, height
                    ))
                    // Keep the normal Coil request alive so it can replace the tiny copy.
                    if (pending is String && pending.startsWith("cover "))
                        target.setTag(R_WANTED, pending)
                }
            }
            return false
        }

        val shownUrl = if (ram[url] === initial) url
            else card.posterUrl?.takeIf { it.isNotBlank() && getFromRam(it) === initial } ?: url
        Covers.reset(view)
        view.dispose()
        Covers.attachLibrary(view, card)
        show(view, initial, shownUrl, Covers.Cover(shownUrl, found?.headers ?: card.posterHeaders, width, height))
        val applied = (view.drawable as? BitmapDrawable)?.bitmap
        if (applied === initial && valid(initial) != null) return true
        Covers.reset(view)
        return false
    }

    /** Recover a library card from its other saved keys if the normal image request failed. */
    fun recover(view: ImageView, card: SearchResponse, onMissing: () -> Unit) {
        val binding = bindings[view]
        val key = cardKey(card)
        val keys = linkedSetOf<String>()
        CoverFinder.peek(card)?.url?.let { keys += it }
        card.posterUrl?.takeIf { it.isNotBlank() }?.let { keys += it }
        keys += key
        val app = view.context.applicationContext ?: view.context
        val ref = java.lang.ref.WeakReference(view)
        scope.launch {
            var picture: Bitmap? = null
            var pictureKey: String? = null
            for (candidate in keys) {
                picture = runCatching {
                    getFromRam(candidate) ?: run {
                        decodeIntoRam(app, candidate)
                        getFromRam(candidate)
                    }
                }.getOrNull()
                if (picture != null) {
                    pictureKey = candidate
                    break
                }
            }
            withContext(Dispatchers.Main) {
                val target = ref.get() ?: return@withContext
                if (bindings[target] !== binding || !CoverFinder.isShown(target, card))
                    return@withContext
                val bitmap = valid(picture)
                if (bitmap != null) {
                    if (!hasDrawable(target)) {
                        val shown = pictureKey?.takeUnless { it == key }
                            ?: card.posterUrl?.takeIf { it.isNotBlank() } ?: key
                        show(target, bitmap, shown, Covers.Cover(
                            shown, card.posterHeaders,
                            target.width.coerceAtLeast(1), target.height.coerceAtLeast(1)
                        ))
                    }
                } else if (!hasDrawable(target)) {
                    onMissing()
                }
            }
        }
    }

    private fun show(view: ImageView, bitmap: Bitmap, shownUrl: String, cover: Covers.Cover) {
        view.animate().cancel()
        view.alpha = 1f
        view.visibility = android.view.View.VISIBLE
        view.setImageBitmap(bitmap)
        view.rememberCover(shownUrl)
        view.setTag(R_SHOWN, cover)
        view.setTag(R_WANTED, null)
    }

    private val writeLock = Any()
    private val persisted = ConcurrentHashMap.newKeySet<String>()

    private fun persist(app: Context, url: String, small: Bitmap) {
        if (!ThumbValidity.usable(small)) return
        remember(url, small)
        synchronized(writeLock) {
            val target = fileOf(app, url)
            if (!target.isFile || target.length() == 0L) {
                folder(app).mkdirs()
                val temp = File.createTempFile(target.name, ".tmp", folder(app))
                try {
                    val written = temp.outputStream().use {
                        small.compress(Bitmap.CompressFormat.JPEG, 78, it)
                    }
                    if (written && temp.renameTo(target)) persisted += url
                } finally {
                    if (temp.exists()) temp.delete()
                }
            } else persisted += url
            missing.remove(url)
        }
    }

    private fun drawableBitmap(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable) {
            val bmp = drawable.bitmap?.takeIf { !it.isRecycled } ?: return null
            if (android.os.Build.VERSION.SDK_INT >= 26 && bmp.config == Bitmap.Config.HARDWARE)
                return bmp.copy(Bitmap.Config.ARGB_8888, false)
            return bmp
        }
        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: return null
        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: return null
        val factor = (MAX_EDGE.toFloat() / maxOf(w, h)).coerceAtMost(1f)
        val width = (w * factor).toInt().coerceAtLeast(1)
        val height = (h * factor).toInt().coerceAtLeast(1)
        val copy = drawable.constantState?.newDrawable()?.mutate() ?: drawable
        val bounds = android.graphics.Rect(copy.bounds)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bmp ->
            try {
                copy.setBounds(0, 0, width, height)
                copy.draw(Canvas(bmp))
            } finally {
                copy.bounds = bounds
            }
        }
    }

    private val saving = ConcurrentHashMap.newKeySet<String>()

    /** Immediately saves a loaded Drawable into the local thumb cache (RAM + disk). */
    fun saveBitmap(context: Context, key: String?, bitmap: Bitmap?) {
        val cleanKey = key?.takeIf { it.isNotBlank() } ?: return
        if (bitmap == null || bitmap.isRecycled) return
        val scaled = scale(bitmap)
        persist(context.applicationContext, cleanKey, scaled)
    }

    fun saveDrawable(context: Context, url: String?, drawable: Drawable?) {
        if (url.isNullOrBlank() || drawable == null) return
        saveImage(context, listOf(url), drawable)
    }

    /** Keep fallback covers under a stable card key, also for cards whose original poster is missing. */
    fun saveCard(context: Context, card: SearchResponse, url: String, drawable: Drawable?) {
        if (drawable == null || url.isBlank()) return
        val keys = linkedSetOf(url)
        val alias = cardKey(card)
        if (url != card.posterUrl || aliases.contains(alias)) {
            aliases += alias
            keys += alias
        }
        saveImage(context, keys.toList(), drawable)
    }

    private val aliases = ConcurrentHashMap.newKeySet<String>()

    private fun saveImage(context: Context, keys: List<String>, drawable: Drawable) {
        val needed = keys.filter { it !in persisted || !ram.containsKey(it) }
        if (needed.isEmpty()) return
        // Avoid launching duplicate work on every bind while the same picture is being saved
        val token = keys.joinToString("\u0000")
        if (!saving.add(token)) return
        val app = context.applicationContext ?: context
        scope.launch {
            try {
                runCatching {
                    val bmp = drawableBitmap(drawable) ?: return@runCatching
                    val small = scale(bmp)
                    for (key in keys) persist(app, key, small)
                }
            } finally {
                saving.remove(token)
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
        appContext = app
        // Saved tiny files first, without waiting for the bookmark scan, so the first folder
        // cards have their pictures in memory right after the start
        scope.launch {
            runCatching {
                val files = folder(app).listFiles().orEmpty()
                    .filter { it.isFile && it.name.endsWith(".jpg") && it.length() > 0L }
                    .sortedByDescending { it.lastModified() }
                for (file in files.take(maxRam)) {
                    if (ram.size >= maxRam) break
                    val bmp = decode(file)
                    if (bmp != null) earlyFiles[file.name] = bmp
                    else synchronized(writeLock) {
                        if (decode(file) == null) file.delete()
                    }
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
                            if (ram.size < maxRam) decode(file)?.let { remember(url, it) }
                        } else {
                            scope.launch { ensure(app, url, headers) }
                        }
                    }
                }
            }
        }
    }

    @Volatile private var appContext: Context? = null

    private fun fileOfCardExists(alias: String): Boolean {
        val app = appContext ?: return false
        val exists = fileOf(app, alias).isFile
        if (exists) aliases += alias
        return exists
    }

    private fun readFolders(): List<List<Pair<String, Map<String, String>?>>> {
        val byState = HashMap<WatchType, MutableList<Triple<Long, String, Map<String, String>?>>>()
        for (id in getAllWatchStateIds().orEmpty()) {
            val state = getResultWatchState(id)
            if (state == WatchType.NONE || state == WatchType.HIDDEN) continue
            val data = getBookmarkedData(id) ?: continue
            val poster = data.posterUrl?.takeIf { it.isNotBlank() }
            if (poster == null) {
                val alias = "library-card|" + data.apiName + "|" + data.url
                if (fileOfCardExists(alias))
                    byState.getOrPut(state) { ArrayList() } += Triple(Long.MAX_VALUE, alias, null)
                continue
            }
            byState.getOrPut(state) { ArrayList() } += Triple(data.latestUpdatedTime, poster, data.posterHeaders)
            val alias = "library-card|" + data.apiName + "|" + data.url
            if (fileOfCardExists(alias)) {
                byState.getOrPut(state) { ArrayList() } += Triple(Long.MAX_VALUE, alias, null)
            }
        }
        val favorites = byState[WatchType.WATCHING].orEmpty()
            .sortedByDescending { it.first }
            .map { it.second to it.third }
        val liked = LikedVideos.all().flatMap { data ->
            val alias = "library-card|" + data.apiName + "|" + data.url
            listOfNotNull(
                (alias to null).takeIf { fileOfCardExists(alias) },
                data.posterUrl?.takeIf { it.isNotBlank() }?.let { it to data.posterHeaders }
            )
        }
        val others = byState.filterKeys { it != WatchType.WATCHING }.values.map { list ->
            list.sortedByDescending { it.first }.map { it.second to it.third }
        }
        return listOf(favorites, liked) + others
    }

    /** Every item of these Library pages gets its tiny picture, the ones of the opened folder first */
    fun rememberPages(context: Context, pages: List<List<SearchResponse>>, active: Int) {
        val app = context.applicationContext ?: context
        appContext = app
        val ordered = ArrayList<SearchResponse>()
        pages.getOrNull(active)?.let { ordered += it }
        pages.forEachIndexed { index, page -> if (index != active) ordered += page }
        scope.launch {
            val wanted = HashSet<String>()
            val toDownload = ArrayList<Pair<String, Map<String, String>?>>()
            for (card in ordered) {
                val found = CoverFinder.peek(card)
                val alias = cardKey(card)
                wanted += nameOf(alias)
                val hasAlias = fileOfCardExists(alias)
                if (hasAlias && !ram.containsKey(alias) && ram.size < maxRam) {
                    decode(fileOf(app, alias))?.let { remember(alias, it) }
                }
                val url = found?.url ?: card.posterUrl?.takeIf { it.isNotBlank() } ?: continue
                wanted += nameOf(url)
                card.posterUrl?.takeIf { it.isNotBlank() }?.let { wanted += nameOf(it) }
                if (ram.containsKey(url)) continue
                val file = fileOf(app, url)
                if (file.isFile && file.length() > 0L) {
                    if (ram.size < maxRam) decode(file)?.let { remember(url, it) }
                } else if (!hasAlias && !ram.containsKey(alias)) {
                    val headers = found?.headers ?: card.posterHeaders
                    toDownload += url to headers
                }
            }
            for ((url, headers) in toDownload) {
                scope.launch { ensure(app, url, headers) }
            }
            if (wanted.isNotEmpty()) runCatching {
                for (file in folder(app).listFiles().orEmpty()) {
                    if (file.name.endsWith(".tmp")) continue
                    if (file.name !in wanted) {
                        synchronized(writeLock) {
                            file.delete()
                            for (key in persisted) if (nameOf(key) == file.name) persisted.remove(key)
                        }
                    }
                }
            }
        }
    }

    private suspend fun ensure(context: Context, url: String, headers: Map<String, String>?) {
        val target = fileOf(context, url)
        if (target.isFile && target.length() > 0L) {
            val bitmap = ram[url] ?: decode(target)?.also { remember(url, it) }
            if (bitmap != null) {
                missing.remove(url)
                persisted += url
                return
            }
            synchronized(writeLock) {
                if (decode(target) == null) target.delete()
            }
        }
        if (url.startsWith("library-card|")) return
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
                    var source: Bitmap? = kept?.let { decodeScaled(it) }
                    if (source == null) {
                        val loader = SingletonImageLoader.get(context)
                        val normalized = url.trim().let { if (it.startsWith("//")) "https:$it" else it }
                        val data: Any = when {
                            normalized.startsWith("data:image/", true) && normalized.contains(";base64,") ->
                                android.util.Base64.decode(
                                    normalized.substringAfter(","), android.util.Base64.DEFAULT
                                )
                            normalized.startsWith("/") -> File(normalized)
                            else -> normalized
                        }
                        suspend fun request(value: Any): Bitmap? {
                            val result = loader.execute(
                                ImageRequest.Builder(context)
                                    .data(value)
                                    .httpHeaders(ImageLoader.headersOf(headers))
                                    .size(MAX_EDGE)
                                    .allowHardware(false)
                                    .compactCover(
                                        com.lagradost.cloudstream3.ui.search.Squeezed.transformationFor(url)
                                    )
                                    .build()
                            )
                            return (result as? SuccessResult)?.image?.let {
                                drawableBitmap(it.asDrawable(context.resources))
                            }
                        }
                        // Reuse a cover that another screen has already downloaded
                        source = if (data is String && data != url) request(url) else null
                        if (source == null) source = request(data)
                    }
                    val bitmap = source ?: return@runCatching
                    persist(context, url, scale(bitmap))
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
