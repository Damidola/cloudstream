package com.lagradost.cloudstream3.ui.shorts

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.result.PageAhead
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** The next videos of the feed are on the phone before somebody swipes to them. First the beginning
 * of all of them, then more of the nearest ones, the short ones completely.
 * Only used on the main thread. */
@OptIn(UnstableApi::class)
object ShortsAhead {
    const val VIDEOS = 10
    private const val NEAR_VIDEOS = 5
    private const val START_SECONDS = 10
    private const val NEAR_SECONDS = 40

    /** For those that do not tell how big a second is */
    private const val START_BYTES = 2_500L * 1024
    private const val NEAR_BYTES = 8L * 1024 * 1024
    private const val MIN_BYTES = 768L * 1024
    private const val MAX_BYTES = 16L * 1024 * 1024
    private const val AT_ONCE = 3

    /** Less than this is not enough to begin with */
    private const val LEAST_BYTES = 200L * 1024
    private const val START_TIMEOUT_MS = 10_000L

    /** Paid for by the size, so there is only what makes swiping fast */
    const val METERED_VIDEOS = 5
    private const val METERED_SECONDS = 5
    private const val ASK_AGAIN_MS = 10_000L

    /** The player also only uses this part of the connection */
    private const val BANDWIDTH_PART = 0.7f

    private class Part(val video: ShortVideo, val seconds: Int, val isNear: Boolean) {
        val key get() = "$isNear ${video.link.url}"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = LinkedHashMap<String, Job>()
    private var isMetered = true
    private var askAgain = 0L
    private val done = LruCache<String, Boolean>(200)
    private val bitrates = LruCache<String, Int>(200)

    /** The quality of a playlist that was loaded ahead, null if there is no choice */
    fun bitrateOf(url: String): Int? = bitrates[url]

    /** Links whose beginning is on the phone, from any thread */
    private val starts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** It begins without waiting for the internet */
    fun isReady(video: ShortVideo) = video.link.url in starts

    /** For a video from the last time, its beginning may still be there
     * @param bitrate See [bitrateOf], 0 if it is not known */
    fun restore(video: ShortVideo, bitrate: Int): Boolean {
        val url = video.link.url
        if (bitrate > 0) bitrates.put(url, bitrate)
        val length = ShortsCache.startOf(url)
        val isThere = if (video.link.type == ExtractorLinkType.VIDEO) length >= LEAST_BYTES
        else length > 0
        if (isThere) starts += url
        return isThere
    }

    /** Loads the beginning
     * @return False if the site is too slow for the feed */
    suspend fun loadStart(context: Context, video: ShortVideo): Boolean {
        if (isReady(video)) return true
        val app = context.applicationContext
        val seconds = if (PageAhead.isMetered(app)) METERED_SECONDS else START_SECONDS
        return withTimeoutOrNull(START_TIMEOUT_MS) {
            try {
                runInterruptible(Dispatchers.IO) { read(app, Part(video, seconds, false)) }
                starts += video.link.url
                true
            } catch (t: Throwable) {
                currentCoroutineContext().ensureActive()
                logError(t)
                false
            }
        } ?: false
    }

    /** @param videos The next ones, the nearest first
     * @param isCalm The video on screen has enough, otherwise it gets most of the connection */
    fun load(context: Context, videos: List<ShortVideo>, isCalm: Boolean) {
        val app = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        // Called all the time, and nobody may notice that
        if (now > askAgain) {
            isMetered = PageAhead.isMetered(app)
            askAgain = now + ASK_AGAIN_MS
        }
        val parts = if (isMetered) videos.take(METERED_VIDEOS).map { Part(it, METERED_SECONDS, false) }
        else videos.map { Part(it, START_SECONDS, false) } +
                videos.take(NEAR_VIDEOS).map { Part(it, NEAR_SECONDS, true) }
        val wanted = parts.map { it.key }.toSet()
        for (key in jobs.keys.filter { it !in wanted }) jobs.remove(key)?.cancel()
        for (part in parts) {
            if (jobs.size >= if (isMetered || !isCalm) 1 else AT_ONCE) return
            val key = part.key
            if (key in jobs || done[key] != null || !part.isNear && isReady(part.video)) continue
            // The same file is only loaded once at a time
            if (jobs.keys.any { it.substringAfter(' ') == part.video.link.url }) continue
            val job = scope.launch {
                try {
                    runInterruptible(Dispatchers.IO) { read(app, part) }
                    starts += part.video.link.url
                } catch (t: Throwable) {
                    currentCoroutineContext().ensureActive()
                    logError(t)
                }
                // Also if the site does not want to, it is only a head start
                done.put(key, true)
                jobs.remove(key)
            }
            jobs[key] = job
        }
    }

    /** How many are being loaded ahead right now, only used on the main thread */
    val loading get() = jobs.size

    /** Its player loads it from now on */
    fun leave(video: ShortVideo) {
        for (key in jobs.keys.filter { it.substringAfter(' ') == video.link.url })
            jobs.remove(key)?.cancel()
    }

    /** What is on screen needs the whole connection */
    fun stop() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }

    private fun read(context: Context, part: Part) {
        val video = part.video
        val source = ShortsViewModel.networkOf(video.api, video.link)
        when (video.link.type) {
            ExtractorLinkType.VIDEO -> {
                val spec = DataSpec.Builder().setUri(video.link.url).setPosition(0)
                    .setLength(bytesOf(part)).setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                ShortsCache.load(source, spec.build())
            }

            ExtractorLinkType.M3U8 -> readPlaylist(context, source, part)
            else -> Unit
        }
    }

    private fun bytesOf(part: Part): Long {
        val video = part.video
        val seconds = part.seconds + video.introMs / 1000
        val length = if (video.durationMs > 0) (video.durationMs + video.introMs) / 1000
        else SearchMetaStore[video.card]?.durationSeconds?.toLong() ?: 0L
        return bytesOf(seconds, length, ShortsCache.sizeOf(video.link.url))
            ?: if (part.isNear) NEAR_BYTES else START_BYTES
    }

    /** Null if nobody knows how big a second is */
    fun bytesOf(seconds: Long, length: Long, size: Long): Long? =
        if (length <= 0 || size <= 0) null
        else (size.toDouble() / length * seconds).toLong().coerceIn(MIN_BYTES, MAX_BYTES)

    private fun readPlaylist(context: Context, source: DataSource.Factory, part: Part) {
        fun playlistOf(uri: Uri): HlsPlaylist =
            DataSourceInputStream(ShortsCache.wrap(source).createDataSource(), DataSpec(uri))
                .use { HlsPlaylistParser().parse(uri, it) }

        val first = playlistOf(part.video.link.url.toUri())
        val list = (if (first is HlsMultivariantPlaylist)
            playlistOf(variantOf(context, first, part.video.link.url) ?: return) else first) as? HlsMediaPlaylist ?: return
        val from = part.video.introMs * 1000
        val until = from + part.seconds * 1_000_000L
        val loaded = HashSet<String>()
        for (segment in list.segments) {
            if (segment.relativeStartTimeUs + segment.durationUs <= from) continue
            if (segment.relativeStartTimeUs >= until) break
            for (piece in listOfNotNull(segment.initializationSegment, segment)) {
                if (!loaded.add("${piece.url} ${piece.byteRangeOffset}")) continue
                ShortsCache.load(
                    source, DataSpec.Builder()
                        .setUri(UriUtil.resolveToUri(list.baseUri, piece.url))
                        .setPosition(piece.byteRangeOffset).setLength(piece.byteRangeLength)
                        .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build()
                )
            }
        }
    }

    /** The one that the player is going to begin with */
    private fun variantOf(context: Context, list: HlsMultivariantPlaylist, url: String): Uri? {
        fun fits(size: Int, limit: (Int) -> Boolean) = size <= 0 || limit(size)
        val small = list.variants.filter { variant ->
            fits(minOf(variant.format.width, variant.format.height)) {
                it <= PlusSettings.shortsMaxQuality
            }
        }.ifEmpty { list.variants }
        val all = small.filter { variant ->
            fits(minOf(variant.format.width, variant.format.height)) {
                it >= PlusSettings.shortsMinQuality
            }
        }.ifEmpty { small }
        val speed = DefaultBandwidthMeter.getSingletonInstance(context).bitrateEstimate * BANDWIDTH_PART
        val best = all.filter { it.format.bitrate <= speed }.maxByOrNull { it.format.bitrate }
            ?: all.minByOrNull { it.format.bitrate }
        if (list.variants.size > 1) best?.format?.bitrate?.takeIf { it > 0 }
            ?.let { bitrates.put(url, it) }
        return best?.url
    }
}
