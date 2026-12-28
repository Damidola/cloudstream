package com.lagradost.cloudstream3.ui.shorts

import kotlin.random.Random

/** Decides which site the feed asks next. Any of them at random, but those that have nothing do not
 * get in the way of the others.
 * @param share How many of the videos of a site fitted until now, null if it was never asked */
class SitePool(sites: List<String>, private val share: (String) -> Double?) {
    enum class Answer {
        FOUND,

        /** There are videos, but none of those that were looked at fits */
        NOTHING,

        /** It does not answer, or there are no more videos */
        BROKEN
    }

    private class Site(val name: String) {
        var isBusy = false
        var misses = 0
        var last = 0
    }

    private val sites = sites.distinct().map { Site(it) }.toMutableList()
    private var turn = 0

    /** No site is left, not even one that is still busy */
    val isDone: Boolean @Synchronized get() = sites.isEmpty()

    /** @return null if all of them are busy or done */
    @Synchronized
    fun take(): String? {
        val idle = sites.filter { !it.isBusy }
        // Those that had nothing only get another chance when all others are done
        val good = idle.filter { it.misses < MAX_MISSES }
        if (good.isEmpty() && sites.any { it.misses < MAX_MISSES }) return null
        // Not the same site twice in a row if there is another one
        val choice = good.ifEmpty { idle }
            .let { all -> all.filter { it.last == 0 || turn - it.last >= PAUSE }.ifEmpty { all } }
        if (choice.isEmpty()) return null
        val weights = choice.map { weightOf(it) }
        var point = Random.nextDouble(weights.sum())
        val index = weights.indexOfFirst { weight ->
            point -= weight
            point < 0
        }
        val site = choice[if (index < 0) choice.lastIndex else index]
        site.isBusy = true
        site.last = ++turn
        return site.name
    }

    /** Known good sites come more often, so that the feed starts fast */
    private fun weightOf(site: Site): Double {
        val share = share(site.name) ?: return 1.0
        return 0.3 + 4 * share
    }

    @Synchronized
    fun give(name: String, answer: Answer) {
        val site = sites.firstOrNull { it.name == name } ?: return
        site.isBusy = false
        when (answer) {
            Answer.FOUND -> site.misses = 0
            Answer.NOTHING -> if (++site.misses >= LAST_MISS) sites -= site
            Answer.BROKEN -> sites -= site
        }
    }

    companion object {
        /** @return What stays and the place of the current one there, or of the next one that stays.
         * Null if nothing does. */
        fun <T> keep(items: List<T>, position: Int, isKept: (T) -> Boolean): Pair<List<T>, Int>? {
            val kept = items.filter(isKept).ifEmpty { return null }
            return kept to items.take(position).count(isKept).coerceAtMost(kept.lastIndex)
        }

        const val MAX_MISSES = 2
        const val LAST_MISS = 6
        private const val PAUSE = 3
    }
}
