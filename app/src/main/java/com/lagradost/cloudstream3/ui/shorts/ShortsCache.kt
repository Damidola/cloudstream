package com.lagradost.cloudstream3.ui.shorts

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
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
import java.util.concurrent.ConcurrentHashMap

/** What was read of a video to find out its size is not downloaded again when it is played, and the
 * next videos start from here. */
@OptIn(UnstableApi::class)
object ShortsCache {
    private const val MAX_BYTES = 600L * 1024 * 1024

    const val FOLDER = "feed_videos"
    @Volatile private var cache: SimpleCache? = null

    private val warming = java.util.concurrent.atomic.AtomicBoolean(false)

    fun warm(context: Context) {
        if (cache != null || !warming.compareAndSet(false, true)) return
        val app = context.applicationContext
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).let { scope ->
            with(com.lagradost.cloudstream3.utils.Coroutines) {
                scope.ioSafe { get(app) }
            }
        }
    }

    /** Keys for which [SeekPoints] has stored a separate seek point in this session */
    private val pointKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Its files may not just be deleted while the app runs */
    @Synchronized
    fun clear(context: Context) {
        pointKeys.clear()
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

    /** Uses a single cache layer for normal playback and [ShortsAhead] segments, and only checks
     * the separate [SeekPoints] layer for URIs that actually have cached seek points. */
    fun wrap(source: DataSource.Factory): DataSource.Factory {
        val app = CloudStreamApp.context?.applicationContext ?: return source
        val ready = cache
        if (ready != null) return wrapped(ready, source)
        // Media3 creates data sources on the player thread. Open the cache only when
        // the loader thread first opens the stream.
        val lazyFactory = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            get(app)?.let { wrapped(it, source) } ?: source
        }
        return DataSource.Factory {
            if (lazyFactory.isInitialized()) lazyFactory.value.createDataSource()
            else LazyDataSource { lazyFactory.value }
        }
    }

    private fun wrapped(cache: SimpleCache, source: DataSource.Factory): DataSource.Factory {
        val base = read(cache, source)
        val withPoints = read(cache, base).setCacheKeyFactory(pointKey)
            .setCacheWriteDataSinkFactory(null)
        return DataSource.Factory { PointAwareDataSource(base, withPoints) }
    }

    private class LazyDataSource(private val factory: () -> DataSource.Factory) : DataSource {
        private val listeners = ArrayList<TransferListener>()
        private var delegate: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            delegate?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            close()
            val ds = factory().createDataSource()
            listeners.forEach { ds.addTransferListener(it) }
            delegate = ds
            return ds.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            delegate?.read(buffer, offset, length) ?: -1

        override fun getUri(): Uri? = delegate?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            delegate?.responseHeaders ?: emptyMap()

        override fun close() {
            val ds = delegate
            delegate = null
            ds?.close()
        }
    }

    private class PointAwareDataSource(
        private val baseFactory: DataSource.Factory,
        private val pointFactory: DataSource.Factory,
    ) : DataSource {
        private val listeners = ArrayList<TransferListener>()
        private val base by lazy {
            baseFactory.createDataSource().also { ds -> listeners.forEach { ds.addTransferListener(it) } }
        }
        private val withPoints by lazy {
            pointFactory.createDataSource().also { ds -> listeners.forEach { ds.addTransferListener(it) } }
        }
        private var active: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            active?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val key = dataSpec.key ?: dataSpec.uri.toString()
            val target = if (key in pointKeys) withPoints else base
            active = target
            return target.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            active?.read(buffer, offset, length) ?: -1

        override fun getUri(): Uri? = active?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            active?.responseHeaders ?: emptyMap()

        override fun close() {
            val current = active
            active = null
            current?.close()
        }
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
            pointKeys += (part.key ?: part.uri.toString())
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
