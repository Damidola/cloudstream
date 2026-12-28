package com.lagradost.cloudstream3.ui.home

/** Finds out how many videos a list has if the site does not say it, by looking for its last page.
 * That takes about ten to twenty pages and not all of them. */
object PageCounter {
    /** @param isLimit There are more than that */
    data class Result(val count: Int, val isLimit: Boolean)

    private const val MAX_PAGE = 2048

    /** No site has less on a page if there are more pages */
    private const val FULL_PAGE = 20

    /** @param load The links on a page, empty if there is no such page
     * @return null if there is nothing at all, or no way to tell how much */
    suspend fun count(load: suspend (Int) -> Set<String>): Result? {
        val first = load(1)
        if (first.isEmpty()) return null
        val pages = sortedMapOf(1 to first)
        // Some sites show the last page again for everything after it, others the first one
        var last: Set<String>? = null

        var low = 1
        var high = 2
        while (true) {
            if (high > MAX_PAGE) return Result(low * first.size, true)
            val links = load(high)
            if (links.isEmpty() || first.containsAll(links)) break
            val same = pages.entries.firstOrNull { it.value == links }?.key
            if (same != null) {
                last = links
                high = same
                low = pages.headMap(same).lastKey()
                break
            }
            pages[high] = links
            low = high
            high *= 2
        }
        // It is a guess anyway, so a few pages more or less do not matter
        while (high - low > maxOf(1, low / 50)) {
            val middle = (low + high) / 2
            val links = load(middle)
            if (links.isEmpty() || links == last || first.containsAll(links)) high = middle
            else {
                pages[middle] = links
                low = middle
            }
        }
        // The same full page after the end is most likely something else, like popular videos
        val isLast = last != null && last.size < first.size
        val end = if (isLast) last.orEmpty().size else pages[low].orEmpty().size
        val full = if (isLast) low else low - 1
        // Either the site or its plugin has no pages here, so nothing is known about the rest
        if (low == 1 && !isLast && first.size >= FULL_PAGE && load(2).isNotEmpty()) return null
        return Result(full * first.size + end, false)
    }
}
