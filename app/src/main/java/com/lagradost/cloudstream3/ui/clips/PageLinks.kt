package com.lagradost.cloudstream3.ui.clips

import android.os.SystemClock
import android.util.LruCache
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.shorts.AdFilter
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.pluginDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections

/** The links of a video for its clip and for its resolution, the site is only asked once for both */
object PageLinks {
    private const val TIMEOUT_MS = 30_000L

    /** Links stop working after some time */
    private const val AGE_MS = 300_000L

    private class Entry(val time: Long, val links: Deferred<List<ExtractorLink>>)

    private val scope = CoroutineScope(SupervisorJob() + pluginDispatcher)
    private val entries = LruCache<String, Entry>(60)
    private val best = LruCache<String, Int>(1000)

    private val bestOfPage = LruCache<String, Int>(1000)
    private val bestSizeOfPage = LruCache<String, Long>(400)

    fun knownSizeBytes(url: String): Long? = bestSizeOfPage[url]

    fun rememberSize(url: String, bytes: Long) {
        if (bytes > 0L) bestSizeOfPage.put(url, bytes)
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024L * 1024L) return "${(bytes / 1024L).coerceAtLeast(1)} KB"
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.1f GB", mb / 1024.0)
        else "${mb.toInt().coerceAtLeast(1)} MB"
    }

    /** Lightweight non-blocking HEAD probe for direct video stream file size (cached per URL) */
    suspend fun probeSizeBytes(cacheKey: String, link: ExtractorLink): Long? {
        bestSizeOfPage[cacheKey]?.let { return it }
        if (link.type != com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO) return null
        val size = withTimeoutOrNull(4_000L) {
            runCatching {
                com.lagradost.cloudstream3.app.head(
                    url = link.url,
                    headers = link.headers,
                    referer = link.referer,
                    verify = false
                ).size
            }.getOrNull()
        }?.takeIf { it > 0L } ?: return null
        bestSizeOfPage.put(cacheKey, size)
        return size
    }

    /** Releases older cached link entries under memory pressure or backgrounding */
    fun trim() {
        synchronized(entries) { entries.trimToSize(15) }
        best.trimToSize(300)
        bestOfPage.trimToSize(300)
        bestSizeOfPage.trimToSize(120)
    }

    private val qualityListeners = java.util.concurrent.CopyOnWriteArrayList<(String, Int) -> Unit>()

    fun addQualityListener(listener: (String, Int) -> Unit) {
        qualityListeners.addIfAbsent(listener)
    }

    fun removeQualityListener(listener: (String, Int) -> Unit) {
        qualityListeners.remove(listener)
    }

    /** The same for a page that was open before */
    fun bestQuality(url: String): Int? = bestOfPage[url]

    fun remember(url: String, quality: Int) {
        val prev = bestOfPage.put(url, quality)
        if (prev != quality && quality > 0) {
            for (listener in qualityListeners) listener(url, quality)
        }
    }

    private fun keyOf(api: MainAPI, data: String) = "${api.name}|$data"

    /** The highest resolution that the site has, null if it is not known */
    fun bestQuality(api: MainAPI, data: String): Int? = best[keyOf(api, data)]

    suspend fun of(api: MainAPI, data: String): List<ExtractorLink> {
        val key = keyOf(api, data)
        val now = SystemClock.elapsedRealtime()
        val entry = synchronized(entries) {
            entries[key]?.takeIf { now - it.time < AGE_MS && !it.links.isCancelled }
                ?: Entry(now, scope.async { load(api, data, key) }).also { entries.put(key, it) }
        }
        return entry.links.await()
    }

    private suspend fun load(api: MainAPI, data: String, key: String): List<ExtractorLink> {
        val found = Collections.synchronizedList(ArrayList<ExtractorLink>())
        withTimeoutOrNull(TIMEOUT_MS) {
            APIRepository(api).loadLinks(data, false, {}) { found += it }
        }
        val links = synchronized(found) { found.toList() }.filter { !AdFilter.isAdLink(it.url) }
        // Without any it is worth trying again
        if (links.isEmpty()) synchronized(entries) { entries.remove(key) }
        links.map { it.quality }.filter { it > 0 && it != Qualities.Unknown.value }.maxOrNull()
            ?.let { best.put(key, it) }
        val directBest = links.filter { it.type == com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO }
            .maxByOrNull { it.quality }
        if (directBest != null && bestSizeOfPage[key] == null) {
            scope.async { probeSizeBytes(key, directBest) }
        }
        return links
    }
}
