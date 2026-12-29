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

/** What was read of a video to find out its size is not downloaded again when it is played, and the
 * next videos start from here. */
@OptIn(UnstableApi::class)
object ShortsCache {
    private const val MAX_BYTES = 600L * 1024 * 1024

    const val FOLDER = "feed_videos"
    private var cache: SimpleCache? = null

    /** Its files may not just be deleted while the app runs */
    @Synchronized
    fun clear(context: Context) {
        val cache = get(context) ?: return
        for (key in cache.keys.toList()) cache.removeResource(key)
    }

    @Synchronized
    private fun get(context: Context): SimpleCache? = cache ?: safe {
        SimpleCache(
            File(context.cacheDir, FOLDER), LeastRecentlyUsedCacheEvictor(MAX_BYTES),
            StandaloneDatabaseProvider(context.applicationContext)
        )
    }.also { cache = it }

    /** Whatever plays keeps the rest of its file for itself, so these have another name */
    private val pointKey = CacheKeyFactory { (it.key ?: it.uri.toString()) + "#point" }

    private fun read(cache: SimpleCache, source: DataSource.Factory) =
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(source)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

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

    /** How much of the beginning is there, 0 if nothing is */
    fun startOf(url: String): Long = safe {
        CloudStreamApp.context?.let { get(it) }?.getCachedLength(url, 0, MAX_BYTES)
    }?.coerceAtLeast(0) ?: 0L

    /** Blocks until this part is there, the player finds it under the same name */
    @Throws(IOException::class)
    fun load(source: DataSource.Factory, part: DataSpec) {
        val cache = CloudStreamApp.context?.let { get(it) } ?: throw IOException("No cache")
        try {
            CacheWriter(read(cache, source).createDataSource(), part, null, null).cache()
        } catch (e: DataSourceException) {
            // The video ends before that
            if (e.reason != PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) throw e
        }
    }
}
