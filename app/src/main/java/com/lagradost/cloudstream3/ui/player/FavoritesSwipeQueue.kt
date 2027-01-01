package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.SearchResponse
import kotlin.random.Random

/**
 * TikTok-style random shuffle + session-history queue for videos opened from Favorites.
 * Never immediately repeats the current video when more than one item exists, reshuffles
 * cleanly when the bag is exhausted, and supports swiping back through previously seen items.
 */
class FavoritesSwipeQueue<T>(
    pool: List<T>,
    initial: T,
    private val keyOf: (T) -> String,
    private val random: Random = Random.Default,
) {
    private val uniquePool: List<T> = buildList {
        val seen = LinkedHashSet<String>()
        if (seen.add(keyOf(initial))) add(initial)
        for (item in pool) {
            if (seen.add(keyOf(item))) add(item)
        }
    }

    private val history = mutableListOf(initial)
    private var historyIndex = 0
    private val bag = ArrayDeque<T>()

    init {
        refillBag(excludeKey = keyOf(initial))
    }

    val current: T get() = history[historyIndex]
    val size: Int get() = uniquePool.size
    val canSwipe: Boolean get() = uniquePool.size > 1

    private fun refillBag(excludeKey: String?) {
        bag.clear()
        if (uniquePool.size <= 1) return
        val candidates = uniquePool.filter { keyOf(it) != excludeKey }.toMutableList()
        candidates.shuffle(random)
        for (item in candidates) bag.addLast(item)
    }

    /** Peeks the next video that [nextRandom] will return (for background link pre-warming). */
    fun peekNext(): T? {
        if (uniquePool.size <= 1) return null
        if (historyIndex + 1 < history.size) return history[historyIndex + 1]
        if (bag.isEmpty()) refillBag(excludeKey = keyOf(current))
        return bag.firstOrNull()
    }

    /** Moves forward in history or draws the next random Favorite without immediate repeats. */
    fun nextRandom(): T? {
        if (uniquePool.size <= 1) return null
        if (historyIndex + 1 < history.size) {
            historyIndex++
            return history[historyIndex]
        }
        if (bag.isEmpty()) refillBag(excludeKey = keyOf(current))
        val next = bag.removeFirstOrNull() ?: return null
        history.add(next)
        historyIndex = history.lastIndex
        return next
    }

    /**
     * Moves back to the previous Favorite in session history; if already at the first video,
     * falls back to [nextRandom] so swiping in either vertical direction always works seamlessly.
     */
    fun prevOrRandom(): T? {
        if (uniquePool.size <= 1) return null
        if (historyIndex > 0) {
            historyIndex--
            return history[historyIndex]
        }
        return nextRandom()
    }
}

/** Process-scoped holder for the active Favorites swipe session in the regular phone player. */
internal object FavoritesPageMatch {
    fun matches(
        titleRes: Int?,
        legacyFavoritesRes: Int,
        phoneFavoritesRes: Int,
        phone: Boolean,
        local: Boolean,
    ): Boolean = titleRes != null &&
        (titleRes == legacyFavoritesRes || (phone && local && titleRes == phoneFavoritesRes))
}

object FavoritesSwipeSession {
    @Volatile
    private var queue: FavoritesSwipeQueue<SearchResponse>? = null

    fun start(current: SearchResponse, pool: List<SearchResponse>) {
        queue = if (pool.size > 1) {
            FavoritesSwipeQueue(pool = pool, initial = current, keyOf = { it.url })
        } else {
            null
        }
    }

    fun isActive(): Boolean = queue?.canSwipe == true

    fun peekNext(): SearchResponse? = queue?.peekNext()

    fun next(): SearchResponse? = queue?.nextRandom()

    fun prevOrRandom(): SearchResponse? = queue?.prevOrRandom()

    fun clear() {
        queue = null
    }
}
