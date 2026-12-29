package com.lagradost.cloudstream3.ui.home

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jsoup.nodes.Document

/** Puts together all categories and tags of a site: from the pages that list them and from the
 * homepage. What the plugin uses for its own rows shows what a category looks like there. */
object CategoryFinder {
    private const val LIST_PAGES = 5
    private const val PARALLEL = 3

    /** Nobody looks through more */
    private const val MOST = 3_000

    /** @param known What the plugin uses for its rows
     * @param load Reads a page, null if that is not possible */
    suspend fun find(
        mainUrl: String, known: List<String>, load: suspend (String) -> Document?
    ): List<SiteCategory> = coroutineScope {
        val main = mainUrl.trimEnd('/')
        val shapes = CategoryParser.shapesOf(known)
        val limit = Semaphore(PARALLEL)
        suspend fun read(url: String) = limit.withPermit { load(url) }

        val home = read("$main/" + CategoryParser.languageOf(known))
        val linked = home?.let { CategoryParser.listPages(it) }.orEmpty()
        val lists = (linked + if (linked.any { "ategor" in it }) emptyList() else listOf("$main/categories/"))
            .take(LIST_PAGES)
        val found = lists.map { url ->
            async {
                val page = read(url) ?: return@async emptyList()
                val first = CategoryParser.parse(page, shapes = shapes)
                if (first.isEmpty()) return@async emptyList()
                val all = LinkedHashMap(first.associateBy { it.url })
                for (pages in CategoryParser.nextPages(page).chunked(PARALLEL)) {
                    val size = all.size
                    pages.map { next ->
                        async { read(next)?.let { CategoryParser.parse(it, shapes = shapes) }.orEmpty() }
                    }.awaitAll().flatten().forEach { all.putIfAbsent(it.url, it) }
                    // These were not its pages
                    if (all.size == size) break
                }
                all.values.toList()
            }
        }.awaitAll().flatten()
        val others = home?.let { CategoryParser.parse(it, isListPage = false, shapes = shapes) }.orEmpty()
        (found + others).distinctBy { CategoryParser.path(it.url).trimEnd('/').lowercase() }
            .distinctBy { it.name.lowercase() }.take(MOST)
    }
}
