package com.lagradost.cloudstream3.ui.shorts

/** Bounded queue of unseen videos whose first load failed temporarily. */
internal class ShortsRetryQueue<T>(
    private val capacity: Int = 200,
    private val delayMs: Long = 3_000L
) {
    private data class Entry<T>(val value: T, val site: String, val failedAt: Long)
    private val entries = ArrayList<Entry<T>>()

    /** Returns false if the queue is full, leaving the caller to allow rediscovery instead. */
    @Synchronized
    fun add(value: T, site: String, now: Long): Boolean {
        if (entries.size >= capacity) return false
        entries += Entry(value, site, now)
        return true
    }

    @Synchronized
    fun take(now: Long, available: (String) -> Boolean): T? {
        val index = entries.indexOfFirst {
            now - it.failedAt >= delayMs && available(it.site)
        }
        return if (index < 0) null else entries.removeAt(index).value
    }
}
