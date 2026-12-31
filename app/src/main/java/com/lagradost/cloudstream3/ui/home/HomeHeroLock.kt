package com.lagradost.cloudstream3.ui.home

/** One random Home hero for each explicit refresh or source change. */
internal class HomeHeroLock {
    var lockedUrl: String? = null
        private set
    var previousUrl: String? = null
        private set
    var epoch: Int = 0
        private set
    private var source: String? = null

    val isLocked get() = lockedUrl != null

    fun begin(source: String, reset: Boolean): Int {
        epoch++
        if (reset || this.source != source) {
            lockedUrl?.let { previousUrl = it }
            // A cold start has no in-memory hero, so avoid the one shown last time
            if (previousUrl == null) previousUrl = HomeStart.lastHeroUrl()
            lockedUrl = null
        }
        this.source = source
        return epoch
    }

    fun clear() {
        lockedUrl?.let { previousUrl = it }
        lockedUrl = null
    }

    fun <T> order(list: List<T>, url: (T) -> String): List<T> {
        if (list.isEmpty()) return list
        val current = lockedUrl
        val index = if (current != null) {
            list.indexOfFirst { url(it) == current }
        } else {
            list.indexOfFirst { previousUrl == null || url(it) != previousUrl }
        }
        if (index <= 0) return list
        val copy = ArrayList(list)
        copy.add(0, copy.removeAt(index))
        return copy
    }

    fun lock(url: String): Boolean {
        if (isLocked) return false
        lockedUrl = url
        HomeStart.rememberHeroUrl(url)
        return true
    }
}
