package com.cloudextensions.russian

import android.graphics.BitmapFactory
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.app
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.jsoup.nodes.Document

private const val VISIBLE_REQUESTS = 48
private const val TOTAL_REQUESTS = 64
private const val PER_HOST_REQUESTS = 32
private const val COVER_IMAGE_MS = 1800L
private const val COVER_DETAIL_MS = 2200L
private const val COVER_RESOLVE_MS = 6500L
private const val COVER_LIST_MS = 8000L
private const val BACKGROUND_WAIT_MS = 5500L
private const val LEADING_WARM_MS = 1200L
private const val FAILURE_TTL_NS = 30_000_000_000L
private const val MEMORY_TTL_NS = 600_000_000_000L
private const val MEMORY_LIMIT = 2000
private const val MIN_COVER_BYTES = 3072
private const val OVERSIZE_BYTES = 1_048_577L
private const val PREVIEW_SEGMENTS = 4
private const val FILENAME_INDEX = 3
private const val SIGNATURE_BYTES = 3
private const val WEBP_OFFSET = 8
private const val WEBP_END = 12
private const val MIN_WIDTH = 96
private const val MIN_HEIGHT = 64
private const val SAMPLE_SIDE = 160
private const val SAMPLE_COUNT = 64
private const val GRID_SIDE = 8
private const val RED_SHIFT = 16
private const val RED_WEIGHT = 3
private const val GREEN_SHIFT = 8
private const val GREEN_WEIGHT = 6
private const val CHANNEL_MASK = 255
private const val WEIGHT_SUM = 10
private const val DARK_THRESHOLD = 20
private const val MIN_LIT_SAMPLES = 8
private const val MIN_CONTRAST = 16
private const val MAX_DETAIL_IMAGES = 8

/**
 * Verifies and decodes covers over HTTP before any NoodleMagazine card is handed to the app,
 * always returning verified HTTPS URLs compatible with Coil's disk cache, KeptPictures, and HomeThumbCache.
 */
internal class NoodleHomePosters(
    @Suppress("UNUSED_PARAMETER") cacheDirectory: File?,
    private val detail: suspend (String) -> Document,
) {
    private val visible = Semaphore(VISIBLE_REQUESTS)
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Work.dispatcher)
    private val inflight = HashMap<String, Deferred<Resolved?>>()
    private val memory = Collections.synchronizedMap(BoundedMap<String, Resolved>(MEMORY_LIMIT))
    private val failed = Collections.synchronizedMap(BoundedMap<String, Long>(MEMORY_LIMIT))

    internal data class Resolved(
        val url: String,
        val headers: Map<String, String>,
        val savedAt: Long = System.nanoTime(),
    )

    private val client by lazy {
        app.baseClient
            .newBuilder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = TOTAL_REQUESTS
                    maxRequestsPerHost = PER_HOST_REQUESTS
                }
            )
            .build()
    }

    suspend fun prepare(cards: List<VideoCard>, prefetch: Boolean = false): List<VideoCard> {
        val pending =
            cards.map { card ->
                card to
                    start(
                        card,
                        card.poster
                            ?.takeUnless { it.startsWith("file:") }
                            ?.let { Network.imageHeaders(it, origin(card.url)) }
                            .orEmpty(),
                        prefetch,
                    )
            }
        withTimeoutOrNull(if (prefetch) BACKGROUND_WAIT_MS else COVER_LIST_MS) {
            pending.forEach { it.second.await() }
        }
        return pending.mapNotNull { (card, job) ->
            val ready = if (job.isCompleted && !job.isCancelled) job.await() else null
            val verifiedUrl = ready?.url ?: cached(card)
            when {
                verifiedUrl != null -> card.copy(poster = verifiedUrl)
                job.isCompleted -> null
                else -> card.takeUnless { it.poster?.startsWith("file:") == true }
            }
        }.let { readyFirst(it) }
    }

    /** The final gate for Home, Search and the early search results. */
    suspend fun verified(items: List<SearchResponse>): List<SearchResponse> = coroutineScope {
        // Start leading cards first so the top covers never queue behind tail cards.
        val jobs = arrayOfNulls<Deferred<Resolved?>>(items.size)
        val order =
            (0 until minOf(LEADING_COVERS, items.size)) +
                (minOf(LEADING_COVERS, items.size) until items.size)
        for (index in order) {
            val item = items[index]
            if (item !is MovieSearchResponse) continue
            val poster = item.posterUrl?.takeUnless { it.startsWith("file:") }
            val card = VideoCard(item.name, item.url, poster)
            if (cachedResolved(card) == null) {
                jobs[index] = start(card, item.posterHeaders.orEmpty(), false)
            }
        }
        withTimeoutOrNull(COVER_LIST_MS) { jobs.map { job -> async { job?.await() } }.awaitAll() }
        items.mapIndexedNotNull { index, item ->
            if (item !is MovieSearchResponse) return@mapIndexedNotNull null
            val card =
                VideoCard(item.name, item.url, item.posterUrl?.takeUnless { it.startsWith("file:") })
            val resolved =
                cachedResolved(card)
                    ?: jobs[index]?.let { job ->
                        if (job.isCompleted && !job.isCancelled) job.await() else null
                    }
            resolved
                ?.takeUnless { it.url.startsWith("file:") }
                ?.let { item.copy(posterUrl = it.url, posterHeaders = it.headers) }
        }
    }

    /** Ensures leading verified covers are already in Coil's disk cache before Home renders them. */
    suspend fun warmLeading(items: List<SearchResponse>) = coroutineScope {
        if (!ImagePrefetch.isInApp || items.isEmpty()) return@coroutineScope
        val targets =
            items
                .asSequence()
                .mapNotNull { item ->
                    val url = item.posterUrl?.takeIf { it.isNotBlank() && !it.startsWith("file:") }
                        ?: return@mapNotNull null
                    url to item.posterHeaders.orEmpty()
                }
                .distinctBy { it.first }
                .toList()
        if (targets.isEmpty()) return@coroutineScope
        withTimeoutOrNull(LEADING_WARM_MS) {
            targets.map { (url, headers) -> async { ImagePrefetch.await(url, headers) } }.awaitAll()
        }
    }

    private fun start(
        card: VideoCard,
        headers: Map<String, String>,
        prefetch: Boolean,
    ): Deferred<Resolved?> {
        val key = NoodleCatalogue.identity(card.url)
        synchronized(lock) {
            inflight[key]?.let {
                return it
            }
            val job =
                scope.async(start = CoroutineStart.LAZY) {
                    try {
                        cachedResolved(card)?.let {
                            return@async it
                        }
                        val failure = failed[key]
                        if (failure != null && System.nanoTime() - failure < FAILURE_TTL_NS)
                            return@async null
                        val result =
                            visible.withPermit {
                                RequestLimits.optional(COVER_RESOLVE_MS) { resolve(card, headers) }
                            }
                        if (result != null) {
                            memory[key] = result
                            failed.remove(key)
                            if (!prefetch && ImagePrefetch.isInApp) {
                                ImagePrefetch.warm(result.url, result.headers)
                            }
                        } else failed[key] = System.nanoTime()
                        result
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: LinkageError) {
                        null
                    } finally {
                        synchronized(lock) { inflight.remove(key) }
                    }
                }
            inflight[key] = job
            job.start()
            return job
        }
    }

    fun cachedResolved(card: VideoCard): Resolved? =
        memory[NoodleCatalogue.identity(card.url)]?.takeIf {
            System.nanoTime() - it.savedAt < MEMORY_TTL_NS && !it.url.startsWith("file:")
        }

    fun cached(card: VideoCard): String? = cachedResolved(card)?.url

    fun readyFirst(cards: List<VideoCard>): List<VideoCard> {
        val candidates = cards.take(LEADING_COVERS + ALTERNATE_COUNT)
        val (ready, remaining) = candidates.partition { cached(it) != null }
        return ready + remaining + cards.drop(candidates.size)
    }

    private fun origin(url: String): String =
        url.toHttpUrlOrNull()
            ?.newBuilder()
            ?.encodedPath("/")
            ?.query(null)
            ?.fragment(null)
            ?.build()
            ?.toString() ?: url

    private suspend fun resolve(card: VideoCard, headers: Map<String, String>): Resolved? {
        cachedResolved(card)?.let {
            return it
        }
        val tried = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val baseHeaders =
            headers.filterKeys { !it.equals("Cookie", ignoreCase = true) }.ifEmpty {
                Network.headers(origin(card.url))
            }

        suspend fun image(raw: String, budget: Long = COVER_IMAGE_MS): Resolved? {
            if (raw.startsWith("file:")) return null
            if (!tried.add(raw)) return null
            val imageHeaders = Network.replacementImageHeaders(raw, card.url, baseHeaders)
            if (!verify(raw, imageHeaders, budget)) return null
            Metadata.rememberPoster(card.url, raw)
            return Resolved(raw, imageHeaders)
        }

        suspend fun race(candidates: List<String>): Resolved? {
            val urls = candidates.distinct().filter { it !in tried && !it.startsWith("file:") }
            if (urls.isEmpty()) return null
            if (urls.size == 1) return image(urls.single())
            return coroutineScope {
                val results = Channel<Resolved?>(urls.size)
                val jobs =
                    urls.map { url ->
                        launch {
                            val result =
                                try {
                                    image(url)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                            results.send(result)
                        }
                    }
                try {
                    repeat(urls.size) {
                        val result = results.receive()
                        if (result != null) return@coroutineScope result
                    }
                    null
                } finally {
                    jobs.forEach { it.cancel() }
                }
            }
        }

        // Keep the site's own CDN proxy first; direct VK/OK hosts are region-blocked in Ukraine.
        fun expand(url: String): List<String> =
            listOfNotNull(url, NoodleSearchPosters.directImage(url)).distinct()

        val listing = card.poster?.takeIf { it.isNotBlank() && !it.startsWith("file:") }
        if (listing != null) {
            image(listing)?.let {
                return it
            }
            NoodleSearchPosters.directImage(listing)?.let { direct ->
                image(direct)?.let {
                    return it
                }
            }
        }

        val alternatives =
            (Metadata.noodleAlternatives(card.url).flatMap(::expand) + derived(card)).distinct()
        return coroutineScope {
            val declared = async {
                RequestLimits.optional(COVER_DETAIL_MS) {
                    val page = detail(card.url)
                    if (
                        NoodleCatalogue.identity(page.baseUri()) !=
                            NoodleCatalogue.identity(card.url)
                    )
                        emptyList()
                    else NoodleSearchPosters.publishedImages(page)
                }.orEmpty()
            }
            val alternate = race(alternatives.take(MAX_DETAIL_IMAGES))
            if (alternate != null) {
                declared.cancel()
                return@coroutineScope alternate
            }
            val published = declared.await().flatMap(::expand).distinct().take(MAX_DETAIL_IMAGES)
            race(published)
        }
    }

    private fun derived(card: VideoCard): List<String> {
        val result = mutableListOf<String>()
        val poster = card.poster?.takeUnless { it.startsWith("file:") }?.toHttpUrlOrNull()
        val identity = NoodleCatalogue.identity(card.url)
        if (poster != null) {
            val path = poster.pathSegments
            if (
                poster.host.endsWith(".pvvstream.pro") &&
                    path.size == PREVIEW_SEGMENTS &&
                    path[0] == "videos" &&
                    identity == "watch:${path[1]}_${path[2]}"
            ) {
                for (name in listOf("preview_320.jpg", "preview_800.jpg")) {
                    result += poster.newBuilder().setPathSegment(FILENAME_INDEX, name).build().toString()
                }
            }
        }
        val id = identity.removePrefix("watch:")
        if (identity.startsWith("watch:") && videoId.matches(id)) {
            val owner = id.substringBefore('_')
            val video = id.substringAfter('_')
            if (result.isEmpty())
                result += "https://img77.pvvstream.pro/videos/$owner/$video/preview_320.jpg"
        }
        Metadata.savedPoster(card.url)?.takeUnless { it.startsWith("file:") }?.let { saved ->
            result += saved
            NoodleSearchPosters.directImage(saved)?.let(result::add)
        }
        return result.distinct()
    }

    private suspend fun verify(
        url: String,
        headers: Map<String, String>,
        budget: Long,
    ): Boolean =
        RequestLimits.optional(budget) {
            val request =
                Request.Builder()
                    .url(url)
                    .apply { headers.forEach { (name, value) -> header(name, value) } }
                    .build()
            val bytes =
                withContext(Dispatchers.IO) {
                    Network.read(request, client) { response ->
                        val body = response.body?.source() ?: return@read null
                        val type = response.header("Content-Type").orEmpty().lowercase()
                        val imageType =
                            type.isBlank() ||
                                type.startsWith("image/jpeg") ||
                                type.startsWith("image/jpg") ||
                                type.startsWith("image/pjpeg") ||
                                type.startsWith("image/webp") ||
                                type.startsWith("application/octet-stream")
                        if (
                            response.code != 200 && response.code != 206 ||
                                !imageType ||
                                body.request(OVERSIZE_BYTES)
                        )
                            null
                        else body.readByteArray()
                    }
                } ?: return@optional false
            withContext(Dispatchers.IO) { usableImage(bytes) }
        } == true

    fun displayUrl(card: VideoCard): String? =
        cached(card) ?: card.poster?.takeUnless { it.startsWith("file:") }

    companion object {
        const val LEADING_COVERS = 3
        private const val ALTERNATE_COUNT = 4
        private val videoId = Regex("""-?[0-9]+_[0-9]+""")
    }

    private fun usableImage(bytes: ByteArray): Boolean {
        if (bytes.size <= MIN_COVER_BYTES) return false
        val jpeg =
            bytes.size >= SIGNATURE_BYTES &&
                bytes[0] == 0xff.toByte() &&
                bytes[1] == 0xd8.toByte() &&
                bytes[2] == 0xff.toByte()
        val webp =
            bytes.size >= WEBP_END &&
                String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(bytes, WEBP_OFFSET, 4, Charsets.US_ASCII) == "WEBP"
        if (!jpeg && !webp) return false
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            bounds.outWidth >= MIN_WIDTH &&
                bounds.outHeight >= MIN_HEIGHT &&
                hasContrast(bytes, maxOf(bounds.outWidth, bounds.outHeight))
        } catch (e: RuntimeException) {
            e.message == "Stub!"
        }
    }

    private fun hasContrast(bytes: ByteArray, side: Int): Boolean {
        val sample =
            BitmapFactory.Options().apply { inSampleSize = (side / SAMPLE_SIDE).coerceAtLeast(1) }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, sample) ?: return false
        return try {
            val brightness =
                (0 until SAMPLE_COUNT).map { index ->
                    val pixel =
                        bitmap.getPixel(
                            index % GRID_SIDE * bitmap.width / GRID_SIDE,
                            index / GRID_SIDE * bitmap.height / GRID_SIDE,
                        )
                    ((pixel shr RED_SHIFT and CHANNEL_MASK) * RED_WEIGHT +
                        (pixel shr GREEN_SHIFT and CHANNEL_MASK) * GREEN_WEIGHT +
                        (pixel and CHANNEL_MASK)) / WEIGHT_SUM
                }
            brightness.count { it > DARK_THRESHOLD } >= MIN_LIT_SAMPLES &&
                brightness.max() - brightness.min() >= MIN_CONTRAST
        } finally {
            bitmap.recycle()
        }
    }
}
