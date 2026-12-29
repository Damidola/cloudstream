package com.lagradost.cloudstream3.ui.shorts

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.mvvm.safe
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** What was read of a video to find out its size is not downloaded again when it is played, and the
 * next videos start from here. */
@OptIn(UnstableApi::class)
object ShortsCache {
    private const val MAX_BYTES = 200L * 1024 * 1024

    /** Enough for the first seconds */
    private const val START_BYTES = 1536L * 1024

    private var cache: SimpleCache? = null

    @Synchronized
    private fun get(context: Context): SimpleCache? = cache ?: safe {
        SimpleCache(
            File(context.cacheDir, "feed_videos"), LeastRecentlyUsedCacheEvictor(MAX_BYTES),
            StandaloneDatabaseProvider(context.applicationContext)
        )
    }.also { cache = it }

    /** Whatever plays keeps the rest of its file for itself, so these have another name */
    private val pointKey = CacheKeyFactory { (it.key ?: it.uri.toString()) + "#point" }

    private fun read(cache: SimpleCache, source: DataSource.Factory) =
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(source)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private fun write(source: DataSource.Factory): CacheDataSource.Factory? =
        CloudStreamApp.context?.let { get(it) }?.let { read(it, source) }

    /** First looks at what [SeekPoints] has loaded */
    fun wrap(source: DataSource.Factory): DataSource.Factory {
        val cache = CloudStreamApp.context?.let { get(it) } ?: return source
        return read(cache, read(cache, source)).setCacheKeyFactory(pointKey)
            .setCacheWriteDataSinkFactory(null)
    }

    /** Blocks until this part of the video is there */
    @Throws(IOException::class)
    fun loadPoint(source: DataSource.Factory, part: DataSpec) {
        val cache = CloudStreamApp.context?.let { get(it) } ?: throw IOException("No cache")
        // Nothing is loaded that was already played
        val played = read(cache, source).setCacheWriteDataSinkFactory(null)
        val data = read(cache, played).setCacheKeyFactory(pointKey).createDataSource()
        try {
            CacheWriter(data, part, null, null).cache()
        } catch (e: DataSourceException) {
            // The video ends before that
            if (e.reason != PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) throw e
        }
    }

    /** Bytes of the whole video, 0 if it is not known */
    fun sizeOf(url: String): Long = safe {
        val cache = CloudStreamApp.context?.let { get(it) } ?: return@safe 0L
        ContentMetadata.getContentLength(cache.getContentMetadata(url))
    }?.coerceAtLeast(0) ?: 0L

    /** Blocks until the beginning is there */
    fun loadStart(source: DataSource.Factory, url: String) {
        val data = write(source)?.createDataSource() ?: return
        try {
            CacheWriter(
                data, DataSpec.Builder().setUri(url).setPosition(0).setLength(START_BYTES)
                    .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build(), null, null
            ).cache()
        } catch (_: InterruptedIOException) {
        } catch (_: Exception) {
            // Shorter than that, or the site is slow. It is only a head start.
        }
    }
}
