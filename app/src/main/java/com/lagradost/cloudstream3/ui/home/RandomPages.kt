package com.lagradost.cloudstream3.ui.home

/** Picks the page that a random row starts on, but none of those it had just before */
class RandomPages(private val max: Int) {
    private class Row(var limit: Int) {
        val recent = ArrayDeque<Int>()
    }

    private val rows = HashMap<String, Row>()

    private fun row(label: String) = rows.getOrPut(label) { Row(max) }

    @Synchronized
    fun next(label: String): Int {
        val row = row(label)
        while (row.recent.size > row.limit / 2) row.recent.removeFirst()
        val page = ((1..row.limit) - row.recent.toSet()).random()
        row.recent.addLast(page)
        return page
    }

    /** The row does not have this page, or the site needs too long for it */
    @Synchronized
    fun fail(label: String, page: Int) {
        val row = row(label)
        row.limit = minOf(row.limit, (page / 2).coerceAtLeast(MIN_PAGES))
    }

    private companion object {
        const val MIN_PAGES = 4
    }
}
