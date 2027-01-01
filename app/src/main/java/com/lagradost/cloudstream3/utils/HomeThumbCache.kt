package com.lagradost.cloudstream3.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated local disk + RAM cache for the Home hero banner and top-row card covers.
 * Decoded into RAM at CloudStreamApp.onCreate() in <15ms, completely independent of Coil's
 * memory cache and onTrimMemory() evictions, so the 4 immediately visible Home images
 * (hero + first 3 cards of row 1) are already in RAM before frame 0 renders.
 */
object HomeThumbCache {
    private const val DIR_NAME = "home_thumbs"
    private const val MANIFEST_NAME = "manifest.txt"
    /** Stable copy of the hero that was on screen last, never pruned by the URL manifest */
    private const val LAST_HERO_FILE = "last_hero.img"
    private const val HERO_MAX_PX = 720
    private const val CARD_MAX_PX = 360
    private const val JPEG_QUALITY = 82
    private const val MAX_FILES = 64
    private val maxRamBytes: Int get() = MemoryBudget.current().homeThumbBytes

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetchLimiter = Semaphore(4)
    private val started = AtomicBoolean(false)
    private val inFlight = ConcurrentHashMap<String, Boolean>()
    private val knownKeys = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var lastHero: Bitmap? = null
    private val lastHeroLoaded = AtomicBoolean(false)

    private val ram = object : LruCache<String, Bitmap>(maxRamBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    fun trimMemory(part: Int) {
        if (part <= 0) {
            ram.evictAll()
            lastHero = null
            lastHeroLoaded.set(false)
        } else {
            ram.trimToSize((ram.maxSize() / part).coerceAtLeast(0))
        }
    }

    internal fun keyFor(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(32)
        for (i in 0 until 16) {
            val b = digest[i].toInt() and 0xFF
            sb.append("0123456789abcdef"[b ushr 4])
            sb.append("0123456789abcdef"[b and 0x0F])
        }
        return sb.toString()
    }

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun fileFor(context: Context, key: String): File = File(dir(context), "$key.jpg")

    /** Pure O(1) RAM lookup — safe on the main thread, never touches disk. */
    fun getBitmap(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        val bmp = ram.get(keyFor(url)) ?: return null
        return if (ThumbValidity.usable(bmp)) bmp else null
    }

    /** Stores a decoded cover bitmap in the dedicated RAM cache (independent of Coil evictions). */
    fun putRam(url: String?, bitmap: Bitmap?) {
        if (url.isNullOrBlank() || bitmap == null || !ThumbValidity.usable(bitmap)) return
        ram.put(keyFor(url), bitmap)
    }

    /**
     * Synchronously decodes a small local plugin cover file (file://...) into RAM on cache miss
     * so rebinding on Home launch or Search scroll-up paints on frame 0 with zero black flash.
     */
    fun decodeLocalFileToRam(url: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        if (!url.startsWith("file://")) return null
        getBitmap(url)?.let { return it }
        return runCatching {
            val file = File(java.net.URI(url))
            if (!file.exists() || file.length() !in 1L..300_000L) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val maxW = reqWidth.coerceAtLeast(180)
            val maxH = reqHeight.coerceAtLeast(180)
            var sample = 1
            while ((bounds.outWidth / (sample * 2)) >= maxW && (bounds.outHeight / (sample * 2)) >= maxH) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            if (!ThumbValidity.usable(bmp)) {
                bmp.recycle()
                return null
            }
            ram.put(keyFor(url), bmp)
            bmp
        }.getOrNull()
    }

    fun hasOnDisk(context: Context, url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val key = keyFor(url)
        if (ram.get(key)?.isRecycled == false) return true
        if (knownKeys.containsKey(key)) return true
        val exists = runCatching { fileFor(context, key).let { it.exists() && it.length() > 0L } }.getOrDefault(false)
        if (exists) knownKeys[key] = true
        return exists
    }

    /**
     * The hero picture that was shown last time, whatever its URL. A new launch picks another
     * random hero, so this is what can be painted at once until that new one is decoded.
     * RAM first; otherwise one small local file is decoded (a few ms), never the network.
     */
    fun lastHeroBitmap(context: Context): Bitmap? {
        lastHero?.let { if (ThumbValidity.usable(it)) return it }
        if (!lastHeroLoaded.compareAndSet(false, true)) return null
        val bmp = runCatching {
            val file = File(dir(context), LAST_HERO_FILE)
            if (file.exists() && file.length() > 0L) BitmapFactory.decodeFile(file.absolutePath) else null
        }.getOrNull()
        if (bmp != null && ThumbValidity.usable(bmp)) {
            lastHero = bmp
            return bmp
        }
        return null
    }

    private fun rememberLastHero(context: Context, bitmap: Bitmap) {
        if (!ThumbValidity.usable(bitmap)) return
        lastHero = bitmap
        lastHeroLoaded.set(true)
        scope.launch {
            runCatching {
                val folder = dir(context)
                val target = File(folder, LAST_HERO_FILE)
                val tmp = File(folder, "$LAST_HERO_FILE.tmp")
                FileOutputStream(tmp).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }

    /** Called at CloudStreamApp.onCreate(): decodes all persisted Home thumbs into RAM in <15ms. */
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            runCatching {
                if (lastHero == null) {
                    val file = File(dir(app), LAST_HERO_FILE)
                    if (file.exists() && file.length() > 0L) {
                        val bmp = BitmapFactory.decodeFile(file.absolutePath)
                        if (bmp != null && ThumbValidity.usable(bmp)) lastHero = bmp
                    }
                    lastHeroLoaded.set(true)
                }
            }
        }
        scope.launch {
            runCatching {
                val folder = dir(app)
                val manifest = File(folder, MANIFEST_NAME)
                val orderedKeys = if (manifest.exists()) {
                    manifest.readLines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                } else {
                    folder.listFiles()
                        ?.filter { it.isFile && it.name.endsWith(".jpg") && it.length() > 0L }
                        ?.sortedByDescending { it.lastModified() }
                        ?.map { it.name.removeSuffix(".jpg") }
                        .orEmpty()
                }
                for (key in orderedKeys.take(MAX_FILES)) {
                    val file = File(folder, "$key.jpg")
                    if (!file.exists() || file.length() <= 0L) continue
                    knownKeys[key] = true
                    if (ThumbValidity.usable(ram.get(key))) continue
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null && ThumbValidity.usable(bmp)) {
                        ram.put(key, bmp)
                    } else {
                        file.delete()
                        knownKeys.remove(key)
                    }
                }
            }
        }
    }

    fun saveDrawable(context: Context, url: String?, drawable: Drawable?, isHero: Boolean = false) {
        if (PlusSettings.incognito || url.isNullOrBlank() || drawable == null) return
        val app = context.applicationContext
        val key = keyFor(url)
        val raw = drawableToBitmap(drawable) ?: return
        if (!ThumbValidity.usable(raw)) return
        val maxSide = if (isHero) HERO_MAX_PX else CARD_MAX_PX
        val scaled = scaleDown(raw, maxSide)
        if (!ThumbValidity.usable(scaled)) return
        if (ram.get(key)?.let { !it.isRecycled && it.width >= scaled.width } != true) {
            ram.put(key, scaled)
        }
        knownKeys[key] = true
        if (isHero) rememberLastHero(app, scaled)
        scope.launch {
            writeToDisk(app, key, scaled)
        }
    }

    /** Persists hero + first-row covers to disk/RAM and trims old unused thumbs. */
    fun keepAndWarm(
        context: Context,
        heroUrl: String?,
        heroHeaders: Map<String, String>?,
        cardEntries: List<Pair<String, Map<String, String>?>>,
    ) {
        if (PlusSettings.incognito) return
        val app = context.applicationContext
        val ordered = LinkedHashMap<String, Triple<String, Map<String, String>?, Boolean>>()
        if (!heroUrl.isNullOrBlank()) {
            ordered[keyFor(heroUrl)] = Triple(heroUrl, heroHeaders, true)
        }
        for ((url, headers) in cardEntries) {
            if (url.isBlank()) continue
            val k = keyFor(url)
            if (k !in ordered) {
                ordered[k] = Triple(url, headers, false)
            }
            if (ordered.size >= MAX_FILES) break
        }
        if (ordered.isEmpty()) return

        scope.launch {
            runCatching {
                val folder = dir(app)
                val manifest = File(folder, MANIFEST_NAME)
                val tmp = File(folder, "$MANIFEST_NAME.tmp")
                tmp.writeText(ordered.keys.joinToString("\n"))
                tmp.renameTo(manifest)

                // Prune stale files beyond MAX_FILES
                val keepSet = ordered.keys
                folder.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".jpg")) {
                        val k = f.name.removeSuffix(".jpg")
                        if (k !in keepSet) {
                            f.delete()
                            knownKeys.remove(k)
                        }
                    }
                }
            }

            for ((key, triple) in ordered) {
                val (url, headers, isHero) = triple
                val file = fileFor(app, key)
                if (file.exists() && file.length() > 0L) {
                    val bmp = ram.get(key)?.takeIf { ThumbValidity.usable(it) }
                        ?: runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                    if (bmp != null && ThumbValidity.usable(bmp)) {
                        knownKeys[key] = true
                        ram.put(key, bmp)
                        continue
                    }
                    file.delete()
                    knownKeys.remove(key)
                    ram.remove(key)
                }
                if (inFlight.putIfAbsent(key, true) != null) continue
                scope.launch {
                    try {
                        fetchLimiter.withPermit {
                            val maxSide = if (isHero) HERO_MAX_PX else CARD_MAX_PX
                            val kept = KeptPictures.fileOf(url)?.takeIf { it.exists() }
                            val req = ImageRequest.Builder(app)
                                .data(kept ?: url)
                                .httpHeaders(ImageLoader.headersOf(headers))
                                .size(maxSide, maxSide)
                                .scale(Scale.FIT)
                                .precision(Precision.INEXACT)
                                .crossfade(false)
                                .memoryCachePolicy(CachePolicy.READ_ONLY)
                                .build()
                            val res = SingletonImageLoader.get(app).execute(req)
                            if (res is SuccessResult) {
                                val raw = drawableToBitmap(res.image.asDrawable(app.resources))
                                if (raw != null && ThumbValidity.usable(raw)) {
                                    val scaled = scaleDown(raw, maxSide)
                                    if (!ThumbValidity.usable(scaled)) return@withPermit
                                    ram.put(key, scaled)
                                    knownKeys[key] = true
                                    writeToDisk(app, key, scaled)
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        inFlight.remove(key)
                    }
                }
            }
        }
    }

    private fun writeToDisk(context: Context, key: String, bitmap: Bitmap) {
        if (!ThumbValidity.usable(bitmap)) return
        runCatching {
            val target = fileFor(context, key)
            val tmp = File(target.parentFile, "$key.tmp")
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable) {
            val bmp = drawable.bitmap
            if (bmp != null && !bmp.isRecycled) return bmp
        }
        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: return null
        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: return null
        val bmp = Bitmap.createBitmap(w.coerceAtMost(HERO_MAX_PX), h.coerceAtMost(HERO_MAX_PX), Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        val copy = drawable.constantState?.newDrawable()?.mutate() ?: drawable
        val bounds = android.graphics.Rect(copy.bounds)
        try {
            copy.setBounds(0, 0, canvas.width, canvas.height)
            copy.draw(canvas)
        } finally {
            copy.setBounds(bounds)
        }
        return bmp
    }

    private fun scaleDown(src: Bitmap, maxSide: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxSide && h <= maxSide) return src
        val ratio = maxSide.toFloat() / maxOf(w, h).toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }
}
