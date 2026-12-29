package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** A site only names a few similar videos, so the others are searched by the tags of the video
 * while its page is scrolled */
class MoreRecommendations(
    private val url: String,
    known: List<SearchResponse>,
    tags: List<String>,
    title: String,
    private val search: suspend (query: String, page: Int) -> SearchResponseList?,
    ) {
    var parallel: Int = 5
    var loadSite: (suspend () -> List<SearchResponse>)? = null
    @Volatile
    var loading = false
    var scrollPending = false

    fun include(cards: List<SearchResponse>): Boolean {
        if (list.size >= LIMIT) return false
        val added = cards.filter { urls.add(it.url) }.take(LIMIT - list.size)
        if (added.isEmpty()) return false
        list = list + added
        return true
    }
    companion object {
        const val LIMIT = 50

        /** Our plugins usually find so many of the site itself */
        const val FEW = 12

        /** So many new ones are enough for now */
        const val WANTED = 20
        private const val TERMS = 4

        /** One call does not ask the site any longer than this */
        private const val ROUNDS = 3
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
    suspend fun next(wanted: Int = WANTED, maxParallel: Int = 12): Boolean = coroutineScope {
        val before = list.size
        for (round in 0 until ROUNDS) {
            if (isDone || list.size - before >= wanted) break
            val count = parallel.coerceIn(1, 12).coerceAtMost(maxParallel.coerceAtLeast(1))
            val batch = ArrayList<Pair<String, Int>>()
            while (terms.isNotEmpty() && batch.size < count) batch += terms.removeFirst()

            // Few tags with pages that are known to go on: ask for some of their next pages too
            val queued = HashMap<Pair<String, Int>, Int>()
            if (batch.size < 3) {
                val original = batch.toList().filter { it.second > 1 }
                var extra = 1
                while (original.isNotEmpty() && batch.size < minOf(count, 3) && extra <= 2) {
                    for ((term, page) in original) {
                        if (batch.size >= minOf(count, 3)) break
                        batch += term to page + extra
                        queued[term to page + extra] = page
                    }
                    extra++
                }
            }

            val results = try {
                batch.map { (term, page) -> async { search(term, page) } }.awaitAll()
            } catch (e: Throwable) {
                // The pages that were not merged can be asked for again
                for (i in batch.indices.reversed()) {
                    if (batch[i] !in queued) terms.addFirst(batch[i])
                }
                throw e
            }

            val ended = HashSet<String>()
            val added = ArrayList<SearchResponse>()
            val latest = LinkedHashMap<String, Int>()
            for ((index, item) in batch.withIndex()) {
                val (term, page) = item
                if (term in ended) continue
                val found = results[index]
                if (found == null) {
                    ended += term
                    continue
                }
                for (card in found.items) if (urls.add(card.url)) added += card
                if (found.hasNext && found.items.isNotEmpty()) latest[term] = page + 1
                else {
                    latest.remove(term)
                    ended += term
                }
            }
            // Every tag has its turn before the second page of the first one
            for ((term, page) in latest) terms.addLast(term to page)
            if (added.isNotEmpty()) list = (list + added).take(LIMIT)
        }
        list.size > before
    }
}
