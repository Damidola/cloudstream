package com.lagradost.cloudstream3.ui.shorts

import android.net.Uri
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import com.lagradost.cloudstream3.mvvm.logError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListSet
import kotlin.math.abs

/** Going to another place of a video means a new request to the site, which takes a second or two.
 * So the first moments of many places in it are loaded before somebody looks for one, and the video
 * goes on from there while the rest is on its way. */
@OptIn(UnstableApi::class)
object SeekPoints {
    private const val MAX_POINTS = 40

    /** The next one only needs a few before it is on screen */
    private const val FEW_POINTS = 10

    /** Parts of a playlist are much bigger */
    private const val MAX_PARTS = 24
    private const val MIN_DISTANCE_MS = 2_000L

    /** Playing this long is enough time for the rest */
    private const val PART_SECONDS = 2.5
    private const val MIN_BYTES = 192L * 1024
    private const val MAX_BYTES = 1024L * 1024
    private const val UNKNOWN_BYTES = 448L * 1024

    /** So far from the finger nobody can see a difference on the line */
    private const val LINE_PART = 70

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Where in the file every moment is, by the link */
    private val maps = LruCache<String, SeekMap>(24)

    /** Milliseconds in the player of all that are loaded, by the link */
    private val loaded = LruCache<String, ConcurrentSkipListSet<Long>>(24)
    private val finished: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private class Point(val timeMs: Long, val url: String, val position: Long, val length: Long)

    private var job: Job? = null
    private var loading: String? = null

    /** Tells where the moments of the video are as soon as its player knows it */
    fun extractors(url: String): ExtractorsFactory = Factory(url)

    private class Factory(private val url: String) : ExtractorsFactory {
        private val factory = DefaultExtractorsFactory()

        private fun wrap(all: Array<Extractor>): Array<Extractor> =
            Array(all.size) { Listening(all[it], url) }

        override fun createExtractors(): Array<Extractor> = wrap(factory.createExtractors())

        override fun createExtractors(
            uri: Uri, responseHeaders: MutableMap<String, MutableList<String>>
        ): Array<Extractor> = wrap(factory.createExtractors(uri, responseHeaders))

        override fun setSubtitleParserFactory(
            subtitleParserFactory: SubtitleParser.Factory
        ): ExtractorsFactory = apply { factory.setSubtitleParserFactory(subtitleParserFactory) }
    }

    private class Listening(
        private val extractor: Extractor, private val url: String
    ) : Extractor {
        override fun sniff(input: ExtractorInput) = extractor.sniff(input)

        override fun init(output: ExtractorOutput) = extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)
            override fun endTracks() = output.endTracks()
            override fun seekMap(seekMap: SeekMap) {
                if (seekMap.isSeekable) maps.put(url, seekMap)
                output.seekMap(seekMap)
            }
        })

        override fun read(input: ExtractorInput, seekPosition: PositionHolder) =
            extractor.read(input, seekPosition)

        override fun seek(position: Long, timeUs: Long) = extractor.seek(position, timeUs)
        override fun release() = extractor.release()
        override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation
    }

    /** The coarse ones first, then those between them */
    fun order(count: Int): List<Int> {
        val order = LinkedHashSet<Int>()
        var step = Integer.highestOneBit(count.coerceAtLeast(1))
        while (step > 0) {
            for (index in 0 until count step step) order += index
            step /= 2
        }
        return order.toList()
    }

    private fun times(durationMs: Long, max: Int): List<Long> {
        val count = (durationMs / MIN_DISTANCE_MS).toInt().coerceIn(1, max)
        return order(count).map { it * durationMs / count }
    }

    private fun pointsOf(video: ShortVideo, player: ExoPlayer, isNext: Boolean): List<Point> {
        val duration = player.duration.takeIf { it > 0 } ?: return emptyList()
        val url = video.link.url
        (player.currentManifest as? HlsManifest)?.mediaPlaylist?.let { list ->
            val segments = list.segments
            if (segments.isEmpty()) return emptyList()
            return times(duration, if (isNext) FEW_POINTS / 2 else MAX_PARTS).mapNotNull { time ->
                val at = (time + video.introMs) * 1000
                segments.lastOrNull { it.relativeStartTimeUs <= at }
            }.distinctBy { it.relativeStartTimeUs }.map {
                Point(
                    it.relativeStartTimeUs / 1000 - video.introMs,
                    UriUtil.resolve(list.baseUri, it.url), it.byteRangeOffset, it.byteRangeLength
                )
            }
        }
        val map = maps[url] ?: return emptyList()
        val size = ShortsCache.sizeOf(url)
        val length = if (size <= 0) UNKNOWN_BYTES
        else (size * 1000.0 / (duration + video.introMs) * PART_SECONDS).toLong()
            .coerceIn(MIN_BYTES, MAX_BYTES)
        return times(duration, if (isNext) FEW_POINTS else MAX_POINTS).map { time ->
            val point = map.getSeekPoints((time + video.introMs) * 1000).first
            Point(point.timeUs / 1000 - video.introMs, url, point.position, length)
        }.distinctBy { it.position }
    }

    /** Called again and again while nothing else has to load
     * @param isNext It is not on screen yet
     * @return False if there is nothing left to do for it */
    fun load(video: ShortVideo, player: ExoPlayer, isNext: Boolean): Boolean {
        val url = video.link.url
        val key = "$isNext $url"
        if (key in finished || "false $url" in finished) return false
        if (loading == key && job?.isActive == true) return true
        val points = pointsOf(video, player, isNext)
        // It is not known yet, or this kind of video has none
        if (points.isEmpty()) return false
        val source = ShortsViewModel.networkOf(video.api, video.link)
        stop()
        loading = key
        job = scope.launch { loadAll(key, url, points, source) }
        return true
    }

    private suspend fun loadAll(
        key: String, url: String, points: List<Point>, source: DataSource.Factory
    ) {
        val done = synchronized(loaded) {
            loaded[url] ?: ConcurrentSkipListSet<Long>().also { loaded.put(url, it) }
        }
        var failures = 0
        for (point in points) {
            if (point.timeMs < 0 || point.timeMs in done) continue
            try {
                val spec = DataSpec.Builder().setUri(point.url).setPosition(point.position)
                    .setLength(point.length).setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                    .build()
                runInterruptible { ShortsCache.loadPoint(source, spec) }
                done += point.timeMs
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logError(t)
                // The site does not want this
                if (++failures > 2) break
            }
        }
        finished += key
    }

    /** The keyframe that a live scrub preview would show, if the file tells us */
    fun previewFrame(video: ShortVideo, player: ExoPlayer, position: Long): Long? =
        runCatching {
            (player.currentManifest as? HlsManifest)?.mediaPlaylist?.let { list ->
                val at = (position + video.introMs) * 1000
                return@runCatching list.segments.lastOrNull { it.relativeStartTimeUs <= at }?.relativeStartTimeUs
            }
            val map = maps[video.link.url] ?: return@runCatching null
            val at = (position + video.introMs) * 1000
            val points = map.getSeekPoints(at)
            val a = points.first.timeUs
            val b = points.second.timeUs
            if (abs(a - at) <= abs(b - at)) a else b
        }.getOrNull()

    /** Everything else is more important now */
    fun stop() {
        job?.cancel()
        job = null
        loading = null
    }

    /** The place that is already there and closest to the wanted one, never on the other side of
     * where the video was
     * @param isLine The finger is on the line, otherwise it can tell exactly how far to go */
    fun near(
        video: ShortVideo, position: Long, from: Long, durationMs: Long, isLine: Boolean
    ): Long? = nearest(loaded[video.link.url] ?: return null, position, from, durationMs, isLine)

    fun nearest(
        all: ConcurrentSkipListSet<Long>, position: Long, from: Long, durationMs: Long,
        isLine: Boolean
    ): Long? {
        val limit = if (isLine) (durationMs / LINE_PART).coerceAtLeast(MIN_DISTANCE_MS)
        else MIN_DISTANCE_MS
        return listOfNotNull(all.floor(position), all.ceiling(position))
            .filter { abs(it - position) <= limit && (it > from) == (position > from) }
            .minByOrNull { abs(it - position) }
    }
}
