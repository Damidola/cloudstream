package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList

/** A site only names a few similar videos, so the others are searched by the tags of the video
 * while its page is scrolled */
class MoreRecommendations(
    private val url: String,
    known: List<SearchResponse>,
    tags: List<String>,
    title: String,
    private val search: suspend (query: String, page: Int) -> SearchResponseList?
) {
    companion object {
        const val LIMIT = 50

        /** Our plugins usually find so many of the site itself */
        const val FEW = 12

        /** So many new ones are enough for now */
        private const val WANTED = 6
        private const val TERMS = 4

        /** One call does not ask the site any longer than this */
        private const val SEARCHES = 3
    }

    private val urls = known.mapTo(HashSet()) { it.url }.apply { add(url) }
    private val terms = ArrayDeque(
        (tags.map { it.trim() }.filter { it.length > 2 }.distinctBy { it.lowercase() }.take(TERMS) +
                title.trim()).filter { it.isNotEmpty() }.map { it to 1 }
    )

    @Volatile
    var list: List<SearchResponse> = known
        private set

    val isDone get() = list.size >= LIMIT || terms.isEmpty()

    /** @return if there are new ones in the [list] */
    suspend fun next(): Boolean {
        val before = list.size
        repeat(SEARCHES) {
            if (isDone || list.size - before >= WANTED) return@repeat
            val (term, page) = terms.removeFirst()
            val found = search(term, page) ?: return@repeat
            // Every tag has its turn before the second page of the first one
            if (found.hasNext && found.items.isNotEmpty()) terms.addLast(term to page + 1)
            list = (list + found.items.filter { urls.add(it.url) }).take(LIMIT)
        }
        return list.size > before
    }
}
