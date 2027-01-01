package com.lagradost.cloudstream3.ui.shorts

/**
 * Pages requested by one site during a cycle. Later cycles revisit the beginning so newly
 * published videos can be found; ShortsDeduplicator still prevents showing a video twice.
 * Sources that actually exhausted their page budget can continue with their deeper pages.
 */
internal class ShortsPageCycle(private val limit: Int) {
    private val visited = HashSet<Pair<String, Int>>()
    private val deeper = HashMap<String, Int>()
    private var cycles = 0

    fun nextCycle() {
        cycles++
        visited.clear()
    }

    fun start(key: String): Int =
        if (cycles % 2 == 1) deeper[key] ?: 1 else 1

    fun claim(key: String, page: Int): Boolean = visited.add(key to page)

    fun finish(key: String, nextPage: Int, lastPage: Int, hasNext: Boolean, startedAt: Int = 1) {
        if (hasNext && nextPage > lastPage) {
            deeper[key] = maxOf(deeper[key] ?: (limit + 1), nextPage)
        } else if (startedAt > 1) {
            deeper.remove(key)
        }
    }
}
