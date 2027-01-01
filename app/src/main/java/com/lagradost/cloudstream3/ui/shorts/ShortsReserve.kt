package com.lagradost.cloudstream3.ui.shorts

/** Bounded rolling reserve. The oldest entry is discarded first. */
internal class ShortsReserve<T : Any>(
    private val key: (T) -> String,
    private val limit: Int = 50,
) {
    private val entries = LinkedHashMap<String, T>()

    @Synchronized
    fun put(item: T) {
        val k = key(item)
        entries.remove(k)
        entries[k] = item
        while (entries.size > limit) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun restore(items: List<T>) {
        val newer = entries.values.toList()
        entries.clear()
        items.forEach { put(it) }
        newer.forEach { put(it) }
    }

    @Synchronized
    fun remove(k: String) {
        entries.remove(k)
    }

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun snapshot(): List<T> = entries.values.toList()

    /** Return ONLY unseen clips (never replay already-shown or watched videos). */
    @Synchronized
    fun candidates(exclude: Set<String>, seen: Set<String>): List<T> {
        return entries
            .filterKeys { it !in exclude && it !in seen }
            .values
            .toList()
            .asReversed()
    }

    /** Atomically remove a served clip from the reserve so it is never re-served on future ticks. */
    @Synchronized
    fun consume(item: T): Boolean = entries.remove(key(item)) != null
}

internal class ShortsReserveTimer {
    private var nearSince: Long? = null

    fun shouldFill(ahead: Int, now: Long, lastFresh: Long, isEmpty: Boolean = false): Boolean {
        if (!isEmpty && ahead > 1) {
            nearSince = null
            return false
        }
        val since = nearSince ?: now.also { nearSince = it }
        val waitMs = if (isEmpty) ShortsFeedFlow.COLD_START_RESERVE_MS else ShortsFeedFlow.RESERVE_WAIT_MS
        return now - maxOf(since, lastFresh) >= waitMs
    }

    fun reset() {
        nearSince = null
    }
}
