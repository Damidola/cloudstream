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
    private const val MAX_LIST_PAGES = 40

    private val listPage = Regex(
        """^(?:[\w-]+/)?(categor(?:y|ies|ias)|kategor\w*|genres?|niches|cats|tags)(?:\.(?:php|html?))?$""",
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

    /** Nobody looks for videos there */
    private val notCategory = Regex(
        """(?i)^(\w{2}|login|log-?in|sign-?(up|in)|register|registration|logout|upload|search|contacts?(-us)?|about(-us)?|dmca|2257|privacy.*|terms.*|rules|faq|help|support|feedback|rss|feed|sitemap.*|abuse|report|webmasters?|advertis\w*|partners?|friends|cookies?.*|legal|disclaimer|agreement|copyright\w*|members?|users?|channels?|models?|pornstars?|actors?|actress\w*|stars|studios?|sites?|playlists?|albums?|photos?|galler\w*|blogs?|forums?|community|live\w*|cams?|chat|games?|categor(y|ies)|tags|random|my|profile|settings|favou?rites?|history|premium|pravila|kontakty|obratnaya-svyaz|index|home|videos?|all|latest.*|newest|new|top.*|best|popular|most-.*|longest|trending|recommended|rating|\d+)$"""
    )

    private class Link(
        val url: String, val group: String, val ending: String, val slug: String,
        val element: Element
    ) {
        /** Links to the same kind of page look the same */
        val shape get() = group to ending
    }

    private fun host(url: String) = url.substringAfter("://").substringBefore('/')
        .split('.').takeLast(2).joinToString(".").lowercase()

    /** Without slashes around it */
    fun path(url: String): String =
        url.substringAfter("://").substringAfter('/', "").substringBefore('#').trim('/')

    /** Pages that could list all categories, the best one first */
    fun listPages(document: Document): List<String> = document.select("a[href]").mapNotNull { a ->
        val url = a.absUrl("href")
        val name = listPage.find(path(url))?.groupValues?.get(1)?.lowercase()
        if (name == null || host(url) != host(document.location()) ||
            otherKind.containsMatchIn(path(url))
        ) null
        else url to when {
            "ategor" in name -> 0
            name == "tags" -> 2
            else -> 1
        }
    }.distinctBy { it.first.trimEnd('/') }.sortedBy { it.second }.map { it.first }

    private val language = Regex("""^[a-z]{2}/""")

    /** The language that the plugin has picked, as "ru/" */
    fun languageOf(known: List<String>): String = known.filter { it.length > 1 }
        .map { language.find(it.trimStart('/'))?.value.orEmpty() }.distinct().singleOrNull().orEmpty()

    /** How a category is sorted, and its page */
    private val sorting = Regex("""(/(latest|newest|new|recent|popular|top|best|rating|\d+))+$""")

    /** Pictures and people are not videos */
    private val otherKind = Regex("""(^|/)(photos?|pics|pictures|galler\w*|albums?|users?|members)(/|$)""")

    private fun plain(path: String) =
        path.substringBefore('?').trimEnd('/').let { if (it.count { c -> c == '/' } > 2) it.replace(sorting, "") else it }

    private fun shapeOf(path: String): Triple<String, String, String> {
        val last = path.substringAfterLast('/')
        val ending = last.substringAfterLast('.', "").takeIf { it.length in 1..4 }.orEmpty()
        val group = path.substringBeforeLast('/', "").replace(language, "").replace(number, "#")
        return Triple(group, ending, last)
    }

    /** What the links look like that a plugin already uses for its rows */
    fun shapesOf(known: List<String>): Set<Pair<String, String>> = known.mapNotNull { data ->
        val path = if (data.startsWith("http")) path(data)
        else if ('/' !in data || ':' in data) return@mapNotNull null else data.trim('/')
        query.find(path.substringAfter('?', ""))?.let {
            return@mapNotNull path.substringBefore('?').trimEnd('/') + "?" + it.groupValues[1] to ""
        }
        val (group, ending, last) = shapeOf(plain(path))
        if (last.isBlank() || notCategory.matches(last)) null else group to ending
        // One of a kind is mostly something else, like the newest videos
    }.groupingBy { it }.eachCount().filterValues { it >= 3 }.keys

    private fun linkOf(a: Element, site: String): Link? {
        val url = a.absUrl("href").substringBefore('#')
        if (!url.startsWith("http") || host(url) != site) return null
        val path = plain(path(url))
        if (otherKind.containsMatchIn(path)) return null
        query.find(url.substringAfter('?', ""))?.let {
            return Link(url, "$path?${it.groupValues[1]}", "", it.groupValues[2], a)
        }
        val (group, ending, slug) = shapeOf(path)
        // The next page of the list
        if (slug.isBlank() || slug.all { it.isDigit() } || listPage.matches(path)) return null
        return Link(url, group, ending, slug, a)
    }

    /** @param isListPage False if it could be any page, then only obvious categories are used
     * @param shapes Of links that certainly are categories, see [shapesOf] */
    fun parse(
        document: Document, isListPage: Boolean = true,
        shapes: Set<Pair<String, String>> = emptySet()
    ): List<SiteCategory> {
        val site = host(document.location())
        val groups = document.select("a[href]").mapNotNull { linkOf(it, site) }.groupBy { it.shape }
        // "/video/categories/" lists "/video/one/" and "/video/one/two/"
        val parent = path(document.location()).substringBefore('?').trimEnd('/')
            .takeIf { isListPage && listPage.matches(it) }?.substringBeforeLast('/', "").orEmpty()
        val below = if (parent.isEmpty() || keyword.containsMatchIn(parent)) emptySet()
        else groups[parent to ""].orEmpty().map { "$parent/${it.slug}" }.toSet() + parent
        val sure = groups.filterKeys { it in shapes || it.first in below }.values.flatten()
            .filter { !notCategory.matches(it.slug.substringBeforeLast('.')) }
        val best = groups.entries.map { (shape, links) ->
            val group = shape.first
            val size = links.distinctBy { it.url }.size
            val score = when {
                shape in shapes || size < MIN_CATEGORIES -> 0
                keyword.containsMatchIn(group) -> size * 10
                // The others on this page are something else
                sure.isNotEmpty() || !isListPage || group.isEmpty() -> 0
                else -> size
            }
            links to score
        }.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first.orEmpty()

        return (sure + best).groupBy { it.url }.mapNotNull { (url, links) -> categoryOf(url, links) }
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

    /** The other pages of the list of categories, also those between them without a link */
    fun nextPages(document: Document): List<String> {
        val start = path(document.location()).substringBefore('?').substringBefore('.')
        val links = pageLinks(document).filter { path(it.second).startsWith(start) }
        if (links.firstOrNull()?.first != 2) return emptyList()
        val (last, url) = links.last()
        val index = url.lastIndexOf(last.toString())
        val linked = links.toMap()
        return (2..last.coerceAtMost(MAX_LIST_PAGES)).map { page ->
            linked[page] ?: url.replaceRange(index, index + last.toString().length, page.toString())
        }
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

        // The same kind of link that it already uses
        val shape = shapeOf(plain(path(category.url)))
        if ('?' !in category.url) known.firstOrNull { data ->
            val path = if (data.startsWith("http")) path(data) else data.trim('/')
            val other = shapeOf(plain(path))
            '?' !in data && ':' !in data.substringAfter("://") && other.third.isNotBlank() &&
                    other.first == shape.first && other.second == shape.second
        }?.let { data ->
            val path = path(category.url).trimEnd('/')
            val start = if (data.startsWith("http")) data.substringBefore("://") + "://" +
                    data.substringAfter("://").substringBefore('/') + "/"
            else if (data.startsWith('/')) "/" else ""
            return start + path + if (data.endsWith('/')) "/" else ""
        }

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

    /** Those that a plugin does not have yet, by their names
     * @param known What the plugin uses for its rows
     * @param names How it calls them */
    fun others(
        known: List<String>, names: List<String>, all: List<SiteCategory>
    ): List<SiteCategory> {
        fun clean(path: String) = path.substringBefore('?').trim('/').lowercase()
        val paths = known.map { clean(if (it.startsWith("http")) path(it) else it) }
            .filter { it.isNotEmpty() }.toSet()
        val knownNames = names.map { it.trim().lowercase() }.toSet()
        return all.filter { category ->
            val path = clean(path(category.url))
            category.name.trim().lowercase() !in knownNames && ('?' in category.url ||
                    path !in paths && path.substringAfterLast('/') !in paths)
        }.sortedBy { it.name.lowercase() }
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
