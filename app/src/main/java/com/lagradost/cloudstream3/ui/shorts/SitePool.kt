package com.lagradost.cloudstream3.ui.shorts

import kotlin.random.Random

/** Decides which site the feed asks next. Any of them at random, but those that have nothing do not
 * get in the way of the others.
 * @param share How many of the videos of a site fitted until now, null if it was never asked */
class SitePool(
    sites: List<String>,
    private val now: () -> Long = System::currentTimeMillis,
    private val isFast: (String) -> Boolean = { false },
    private val recycle: Boolean = false,
    private val speedWeight: (String) -> Double = { 1.0 },
    private val share: (String) -> Double?
) {
    enum class Answer {
        FOUND,

        /** There are videos, but none of those that were looked at fits */
        NOTHING,

        /** It does not answer, but may do so later */
        BROKEN,

        /** There are no more videos */
        DONE
    }

    private class Site(val name: String) {
        var isBusy = false
        var misses = 0
        var breaks = 0
        var last = 0

        /** It is not asked before this time */
        var restUntil = 0L
    }

    private val sites = sites.distinct().map { Site(it) }.toMutableList()
    private var turn = 0

    /** Dynamically adds newly loaded or fallback sites to the active pool. */
    @Synchronized
    fun addSites(names: Collection<String>): Int {
        val existing = sites.mapTo(HashSet()) { it.name }
        var added = 0
        for (name in names) {
            if (existing.add(name)) {
                sites.add(Site(name))
                added++
            }
        }
        return added
    }

    /** No site is left that could have something soon, not even one that is still busy */
    val isDone: Boolean
        @Synchronized get() = now().let { now ->
            if (recycle) sites.isEmpty() else
            sites.all { !it.isBusy && it.breaks > 0 && it.restUntil > now }
        }

    /** @return null if all of them are busy or done */
    @Synchronized
    fun take(preferFast: Boolean = false, fastOnly: Boolean = false): String? {
        if (fastOnly && sites.any { isFast(it.name) }) {
            return takeFrom(sites.filter { isFast(it.name) }, preferFast = true)
        }
        return takeFrom(sites, preferFast)
    }

    private fun takeFrom(sites: List<Site>, preferFast: Boolean): String? {
        val now = now()
        val ready = sites.filter { !it.isBusy && it.restUntil <= now }.ifEmpty {
            // Those that had nothing do not have to rest if there is no other
            if (recycle || sites.any { it.isBusy }) return null
            listOfNotNull(sites.filter { it.breaks == 0 }.minByOrNull { it.restUntil })
        }
        if (ready.isEmpty()) return null
        // When buffer is low, grab fast native Shorts sites first while other workers keep slow sites busy in parallel
        val pool = if (preferFast) ready.filter { isFast(it.name) }.ifEmpty { ready } else ready
        // Not the same site twice in a row if there is another one
        val choice = pool.filter { it.last == 0 || turn - it.last >= PAUSE }.ifEmpty { pool }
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

    /** Known good & fast sites come more often, and sites matching active global/pinned tags get strong priority */
    private fun weightOf(site: Site): Double {
        val priority = com.lagradost.cloudstream3.utils.PlusSettings.feedWeight(site.name).toDouble() / 5.0
        val tagBoost = ShortsShared.siteTagBoost(site.name)
        val speed = speedWeight(site.name).coerceIn(0.2, 3.0)
        val share = share(site.name) ?: return priority * tagBoost * speed
        // Not too much more often, so that one site with many vertical videos does not fill the feed
        return (0.5 + 2 * share) * priority * tagBoost * speed
    }

    @Synchronized
    fun give(name: String, answer: Answer) {
        val site = sites.firstOrNull { it.name == name } ?: return
        site.isBusy = false
        when (answer) {
            Answer.FOUND -> {
                site.misses = 0
                site.breaks = 0
            }

            Answer.NOTHING -> {
                site.breaks = 0
                if (recycle) {
                    site.misses++
                    if (site.misses >= MAX_MISSES) {
                        site.restUntil = now() + (site.misses * 500L).coerceAtMost(MAX_RECYCLE_REST_MS)
                    }
                } else if (++site.misses >= LAST_MISS) sites -= site
                // Comes again, but the more often it had nothing the later
                else if (site.misses >= MAX_MISSES) site.restUntil = now() + site.misses * REST_MS
            }

            Answer.BROKEN ->
                if (recycle) {
                    site.breaks++
                    site.restUntil = now() + ShortsFeedFlow.cooldownMs(
                        site.breaks, if (site.breaks >= LAST_BREAK) 5_000L else BROKEN_REST_MS / 9
                    )
                } else if (++site.breaks >= LAST_BREAK) sites -= site
                else site.restUntil = now() + BROKEN_REST_MS

            Answer.DONE -> {
                if (recycle) {
                    site.restUntil = now() + 1_000L
                } else {
                    sites -= site
                }
            }
        }
    }

    companion object {
        /** Everything until the current one stays */
        fun <T> keep(items: List<T>, position: Int, isKept: (T) -> Boolean): List<T> =
            items.filterIndexed { index, item -> index <= position || isKept(item) }

        const val MAX_MISSES = 2
        const val LAST_MISS = 12
        const val LAST_BREAK = 3
        const val REST_MS = 15_000L
        const val BROKEN_REST_MS = 45_000L
        // Avoid reusing a source for the next three picks whenever alternatives are ready.
        private const val PAUSE = 4
        const val MAX_RECYCLE_REST_MS = 5_000L
    }
}
