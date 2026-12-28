package com.lagradost.cloudstream3.ui.home

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder

/** @param count How many videos it has, null if the site does not say it */
data class SiteCategory(
    val name: String,
    val url: String,
    val count: Int? = null,
    val image: String? = null,
)

/** Reads the page on which a site lists all of its categories. Plugins only know those that their
 * author has picked, so this has to work without knowing anything about the site. */
object CategoryParser {
    private const val MIN_CATEGORIES = 5

    private val listPage = Regex(
        """^(?:[a-z]{2}/)?(categor(?:y|ies|ias)|kategor\w*|genres?|niches|tags)(?:\.(?:php|html?))?$""",
        RegexOption.IGNORE_CASE
    )
    private val keyword =
        Regex("""(categor|kategor|genre|niche|(^|/)(cat|tags?)(/|\?|$))""", RegexOption.IGNORE_CASE)
    private val query = Regex("""^(c|cat|category|genre|tag)=([^&]+)$""", RegexOption.IGNORE_CASE)
    private val number = Regex("""\d+""")
    private const val WORDS =
        "videos?|vids?|clips?|movies|films?|scenes?|видео|відео|роликов|роликів|фильмов|фільмів"
    private val countText = Regex(
        """^[(\[]?\s*(?:(\d{1,3}(?:[\s.,\u00a0]\d{3})+)|(\d+(?:[.,]\d+)?))\s*([km])?\+?\s*(?:$WORDS)?\s*[)\]]?$""",
        RegexOption.IGNORE_CASE
    )
    private val nameAndCount = Regex(
        """^(.*?\S)\s*(?:[(\[]\s*([\d\s.,\u00a0]+[km]?)\s*(?:$WORDS)?\s*[)\]]|\s([\d\s.,\u00a0]+[km]?)\+?\s*(?:$WORDS))$""",
        RegexOption.IGNORE_CASE
    )
    private val onlyWord = Regex("^(?:$WORDS)$", RegexOption.IGNORE_CASE)

    private class Link(val url: String, val group: String, val slug: String, val element: Element)

    private fun host(url: String) = url.substringAfter("://").substringBefore('/')
        .split('.').takeLast(2).joinToString(".").lowercase()

    /** Without slashes around it */
    fun path(url: String): String =
        url.substringAfter("://").substringAfter('/', "").substringBefore('#').trim('/')

    /** Pages that could list all categories, the best one first */
    fun listPages(document: Document): List<String> = document.select("a[href]").mapNotNull { a ->
        val url = a.absUrl("href")
        val name = listPage.find(path(url))?.groupValues?.get(1)?.lowercase()
        if (name == null || host(url) != host(document.location())) null
        else url to when {
            "ategor" in name -> 0
            name == "tags" -> 2
            else -> 1
        }
    }.distinctBy { it.first.trimEnd('/') }.sortedBy { it.second }.map { it.first }

    private fun linkOf(a: Element, site: String): Link? {
        val url = a.absUrl("href").substringBefore('#')
        if (!url.startsWith("http") || host(url) != site) return null
        val path = path(url).substringBefore('?').trimEnd('/')
        query.find(url.substringAfter('?', ""))?.let {
            return Link(url, "$path?${it.groupValues[1]}", it.groupValues[2], a)
        }
        val slug = path.substringAfterLast('/')
        // The next page of the list
        if (slug.isBlank() || slug.all { it.isDigit() } || listPage.matches(path)) return null
        return Link(url, path.substringBeforeLast('/', "").replace(number, "#"), slug, a)
    }

    /** @param isListPage False if it could be any page, then only obvious categories are used */
    fun parse(document: Document, isListPage: Boolean = true): List<SiteCategory> {
        val site = host(document.location())
        val groups = document.select("a[href]").mapNotNull { linkOf(it, site) }.groupBy { it.group }
        val best = groups.entries.map { (group, links) ->
            val size = links.distinctBy { it.url }.size
            val score = when {
                size < MIN_CATEGORIES -> 0
                keyword.containsMatchIn(group) -> size * 10
                !isListPage || group.isEmpty() -> 0
                else -> size
            }
            links to score
        }.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first ?: return emptyList()

        return best.groupBy { it.url }.mapNotNull { (url, links) -> categoryOf(url, links) }
            .distinctBy { it.name.lowercase() }
    }

    private class Texts(val name: String?, val count: Int?)

    private fun textsOf(element: Element): Texts {
        var name = element.selectFirst("[class*=title], [class*=name], h2, h3, h4, strong")
            ?.ownText()?.trim()?.takeIf { text -> text.any { it.isLetter() } }
        var count: Int? = null
        for (part in element.select("*").flatMap { it.textNodes() }) {
            val text = part.text().trim()
            if (text.isEmpty() || onlyWord.matches(text)) continue
            val onlyCount = count(text)
            if (onlyCount != null) {
                count = count ?: onlyCount
                continue
            }
            val both = nameAndCount.find(text)
            if (both != null) {
                count = count ?: count(both.groupValues[2].ifEmpty { both.groupValues[3] }.trim())
                if (name == null || name == text) name = both.groupValues[1]
            } else if (name == null && text.any { it.isLetter() }) name = text
        }
        return Texts(name, count)
    }

    private fun categoryOf(url: String, links: List<Link>): SiteCategory? {
        val texts = links.map { textsOf(it.element) }
        var name = texts.firstNotNullOfOrNull { it.name }
        var count = texts.firstNotNullOfOrNull { it.count }

        // Often the count is not a part of the link but next to it
        var parent = links.first().element.parent()
        repeat(2) {
            val around = parent ?: return@repeat
            val isAlone = around.select("a[href]")
                .all { it.absUrl("href").substringBefore('#') == url }
            if (count == null && isAlone) {
                val found = textsOf(around)
                count = found.count
                name = name ?: found.name
            }
            parent = around.parent()
        }

        val image = links.firstNotNullOfOrNull { it.element.selectFirst("img") }
        val fallbacks = sequence {
            yield(image?.attr("alt"))
            yield(links.first().element.attr("title"))
            yield(runCatching { URLDecoder.decode(links.first().slug, "UTF-8") }.getOrNull()
                ?.substringBeforeLast('.')?.replace('-', ' ')?.replace('_', ' ')
                ?.replaceFirstChar { it.uppercase() })
        }
        val label = (name ?: fallbacks.firstOrNull { !it.isNullOrBlank() })?.trim() ?: return null
        if (label.length !in 2..60) return null

        val picture = image?.let { img ->
            listOf("data-original", "data-src", "data-lazy-src", "src")
                .map { img.absUrl(it) }.firstOrNull { it.startsWith("http") }
        }
        return SiteCategory(label, url, count, picture)
    }

    /** "1 234 videos", "(12,345)", "12.3K" */
    fun count(text: String): Int? {
        val match = countText.find(text.trim()) ?: return null
        val (grouped, plain, unit) = match.destructured
        val factor = when (unit.lowercase()) {
            "k" -> 1_000
            "m" -> 1_000_000
            else -> 1
        }
        val value = if (grouped.isNotEmpty()) grouped.filter { it.isDigit() }.toDoubleOrNull()
        else plain.replace(',', '.').toDoubleOrNull()
        return value?.times(factor)?.takeIf { it < Int.MAX_VALUE }?.toInt()
    }

    private fun pageLinks(document: Document): List<Pair<Int, String>> =
        document.select("a[href]").mapNotNull { a ->
            val page = a.text().trim().toIntOrNull() ?: return@mapNotNull null
            val url = a.absUrl("href")
            // The rest are other numbers
            if (page < 2 || !Regex("(?<!\\d)0*$page(?!\\d)").containsMatchIn(path(url))) null
            else page to url
        }.distinctBy { it.first }.sortedBy { it.first }

    /** The other pages of the list of categories */
    fun nextPages(document: Document): List<String> {
        val start = path(document.location()).substringBefore('?').substringBefore('.')
        return pageLinks(document).filter { path(it.second).startsWith(start) }.map { it.second }
    }

    /** The numbers of the other pages that this one has links to */
    fun linkedPages(document: Document): List<Int> = pageLinks(document).map { it.first }

    /** How many pages of videos there are, null if it is not known */
    fun lastPage(document: Document): Int? {
        val last = document.select("a[href]").mapNotNull { a ->
            val isLast = "last" in a.className().lowercase() || "last" in a.text().lowercase() ||
                    a.parent()?.className()?.lowercase()?.contains("last") == true
            if (!isLast) null
            else number.findAll(path(a.absUrl("href"))).lastOrNull()?.value?.toIntOrNull()
        }.maxOrNull()
        val listed = pageLinks(document).lastOrNull()?.first
        return listOfNotNull(last, listed).maxOrNull()?.takeIf { it < 100_000 }
    }

    /** What a plugin has to be asked for to get [category]. This is found out by looking at how
     * it asks for any category that it already has. */
    fun requestData(
        known: List<String>, categories: List<SiteCategory>, category: SiteCategory
    ): String? {
        fun clean(url: String) = path(url).substringBefore('?').trimEnd('/')

        val newPath = clean(category.url)
        for (other in categories) {
            val path = clean(other.url)
            if ('/' !in path) continue
            known.firstNotNullOfOrNull { replacePart(it, path, newPath) }?.let { return it }
        }
        for (other in categories) {
            val slug = clean(other.url).substringAfterLast('/')
            if (slug.length < 3) continue
            known.firstNotNullOfOrNull { replacePart(it, slug, newPath.substringAfterLast('/')) }
                ?.let { return it }
        }
        // It at least uses links
        val link = known.firstOrNull { it.startsWith("http") && host(it) == host(category.url) }
            ?: return null
        val url = category.url.trimEnd('/')
        return if (link.endsWith('/') && '?' !in url) "$url/" else url
    }

    private fun replacePart(text: String, old: String, new: String): String? {
        fun isPart(char: Char?) = char != null && (char.isLetterOrDigit() || char == '-' || char == '_')

        var index = text.indexOf(old)
        while (index >= 0) {
            val end = index + old.length
            if (!isPart(text.getOrNull(index - 1)) && !isPart(text.getOrNull(end)))
                return text.replaceRange(index, end, new)
            index = text.indexOf(old, index + 1)
        }
        return null
    }
}
