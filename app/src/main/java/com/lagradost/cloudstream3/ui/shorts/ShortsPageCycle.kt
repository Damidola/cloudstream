package com.lagradost.cloudstream3.ui.shorts

/**
 * Pages requested by one site during a cycle. A source that used up its page budget while it still
 * had more pages continues with its deeper pages in the next cycle, so every cycle brings pages
 * nobody looked at yet. Only a source that ran out of pages goes back to its beginning, to find
 * newly published videos. ShortsDeduplicator still prevents showing a video twice.
 *
 * Going back to page 1 on every other cycle (v55) made fast Shorts plugins re-read their first
 * pages again and again while slower regular sites were still busy, so the feed filled up with
 * short videos from those plugins.
 */
internal class ShortsPageCycle(private val limit: Int) {
    private val visited = HashSet<Pair<String, Int>>()
    private val next = HashMap<String, Int>()

    fun nextCycle() {
        visited.clear()
    }

    fun start(key: String): Int = next[key] ?: 1

    fun claim(key: String, page: Int): Boolean = visited.add(key to page)

    fun finish(key: String, nextPage: Int, lastPage: Int, hasNext: Boolean, startedAt: Int = 1) {
        if (hasNext) {
            // More pages exist: go on after the last page looked at, never back to page 1
            next[key] = maxOf(next[key] ?: 1, nextPage, startedAt + 1)
        } else {
            // This source has no more pages: start again at the beginning next time
            next.remove(key)
        }
    }
}
