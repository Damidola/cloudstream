package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType

/**
 * In-memory LRU cache for fast in-site plugin searches (0ms on repeat queries).
 */
object SiteSearchCache {
    const val MAX_ENTRIES = 64
    const val TTL_MS = 5 * 60 * 1000L

    data class Entry(
        val items: List<SearchResponse>,
        val lastPage: Int,
        val hasNext: Boolean,
        val savedAtMs: Long,
    )

    private val entries = LinkedHashMap<String, Entry>(MAX_ENTRIES, 0.75f, true)

    internal fun keyOf(siteName: String, query: String): String =
        siteName.trim().lowercase() + "|" + query.trim().lowercase()

    @Synchronized
    fun get(
        siteName: String,
        query: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Entry? {
        if (query.isBlank()) return null
        val key = keyOf(siteName, query)
        val entry = entries[key] ?: return null
        if (nowMs - entry.savedAtMs > TTL_MS) {
            entries.remove(key)
            return null
        }
        return entry
    }

    @Synchronized
    fun put(
        siteName: String,
        query: String,
        items: List<SearchResponse>,
        lastPage: Int,
        hasNext: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (query.isBlank() || items.isEmpty()) return
        val key = keyOf(siteName, query)
        entries[key] = Entry(
            items = items.toList(),
            lastPage = lastPage,
            hasNext = hasNext,
            savedAtMs = nowMs,
        )
        while (entries.size > MAX_ENTRIES) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size
}

/**
 * Lightweight gray skeleton placeholder card so plugin tabs and pagination
 * show instant subtle dark-gray cards instead of a black empty screen.
 */
object SiteSkeletonCard {
    const val SKELETON_URL_PREFIX = "__plus_skeleton__://"
    const val SKELETON_COLOR: Int = 0xFF2E2E36.toInt()
    const val SKELETON_STROKE_COLOR: Int = 0xFF42424D.toInt()
    const val INITIAL_SKELETON_COUNT = 12

    private class Placeholder(index: Int) : SearchResponse {
        override var name: String = ""
        override var url: String = SKELETON_URL_PREFIX + index
        override var apiName: String = ""
        override var type: TvType? = TvType.Others
        override var posterUrl: String? = null
        override var posterHeaders: Map<String, String>? = null
        override var id: Int? = null
        override var quality: SearchQuality? = null
        override var score: com.lagradost.cloudstream3.Score? = null
    }

    private val pool: List<SearchResponse> = List(24) { Placeholder(it) }

    fun isSkeleton(item: SearchResponse): Boolean =
        item.url.startsWith(SKELETON_URL_PREFIX)

    fun batch(count: Int): List<SearchResponse> {
        val safe = count.coerceIn(0, pool.size)
        return pool.subList(0, safe)
    }
}
