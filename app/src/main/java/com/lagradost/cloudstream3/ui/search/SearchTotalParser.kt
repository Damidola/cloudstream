package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.ui.home.CategoryParser
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Finds out how many results a search has, from the page that the site shows for it */
object SearchTotalParser {
    /** @param count Null if the site does not say it
     * @param pages The last page that is linked, null if there is none
     * @param isLastPage False if there could be more pages than those that are linked */
    class Info(
        val count: Int?, val pages: Int?, val isLastPage: Boolean, val isGuess: Boolean = false
    )

    private const val MAX_TEXT = 160
    private const val NUMBER =
        """(?<![\d.,])(\d{1,3}(?:[\s.,\u00a0]\d{3})+(?!\d)|\d+(?:[.,]\d{1,2})?)\s?([km](?!\p{L}))?"""
    private const val RESULTS = """(?:results?|matches|результат\p{L}*|совпадени\p{L}*|збіг\p{L}*)(?!\p{L})"""
    private const val VIDEOS =
        """(?:videos?|vids?|clips?|movies|films?|scenes?|видео|відео|ролик\p{L}*|фильм\p{L}*|фільм\p{L}*)(?!\p{L})"""

    private fun regex(text: String) = Regex(text, RegexOption.IGNORE_CASE)

    /** "1-32 of 4 000" */
    private val range =
        regex("""\d\s*(?:-|–|—|to|до|по)\s*\d[\d.,]*\s+(?:of|из|із|з)\s+(?:about\s+|over\s+)?$NUMBER""")

    /** "4,000 video results" */
    private val before = regex("""$NUMBER\+?\s+(?:\p{L}+\s+){0,2}$RESULTS""")

    /** "Found: 4000", but not "Results 1 - 32" */
    private val after = regex(
        """(?:found|total|найдено|знайдено|всего|всього|$RESULTS)\s*:?\s*\(?\s*$NUMBER(?!\s*(?:-|–|—|\d))"""
    )

    /** "4000 videos", this is also written next to categories and the names of people */
    private val videos = regex("""$NUMBER\+?\s+(?:\p{L}+\s+){0,2}$VIDEOS""")

    private fun numberIn(regex: Regex, text: String): Int? {
        val match = regex.find(text) ?: return null
        return CategoryParser.count(match.groupValues[1] + match.groupValues[2])
            ?.takeIf { it > 1 }
    }

    private fun isIgnored(element: Element) = element.closest(
        "a, option, select, button, label, script, style, nav, footer"
    ) != null

    fun parse(document: Document, words: List<String>): Info {
        val texts = LinkedHashSet<String>()
        fun add(element: Element) {
            if (element.childrenSize() > 6 || isIgnored(element)) return
            val text = element.text()
            if (text.length <= MAX_TEXT && text.any { it.isDigit() }) texts += text
        }
        for (element in document.body().select("*")) {
            // Everything else can not have a number, reading all of it takes long
            if (element.ownText().none { it.isDigit() }) continue
            add(element)
            // The number often has its own style
            if (!element.isBlock) element.parent()?.let { add(it) }
        }
        texts += document.title().take(MAX_TEXT)

        val count = texts.firstNotNullOfOrNull { numberIn(range, it) }
            ?: texts.firstNotNullOfOrNull { numberIn(before, it) }
            ?: texts.firstNotNullOfOrNull { numberIn(after, it) }
            ?: texts.filter { text -> words.all { text.contains(it, ignoreCase = true) } }
                .firstNotNullOfOrNull { numberIn(videos, it) }

        val pages = CategoryParser.lastPage(document)
        val linked = CategoryParser.linkedPages(document)
        // "1 2 3 … 40" or a link to the last page
        val isLast = pages != null && (linked.size < 2 || pages != linked.last() ||
                linked.last() - linked[linked.size - 2] > 1)
        return Info(count, pages, isLast && !(linked.size == 1 && pages == linked.last()))
    }
}
