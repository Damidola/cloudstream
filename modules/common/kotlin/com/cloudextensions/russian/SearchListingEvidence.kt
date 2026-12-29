package com.cloudextensions.russian

import java.util.Locale
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private const val MIN_SAMPLE = 12
private const val OVERLAP_DENOMINATOR = 4
private const val OVERLAP_NUMERATOR = 3
private const val XHAMSTER_FALLBACK_TOTAL = 100L
private const val SHORT_STEM = 3
private const val LONG_STEM = 5

object SearchListingEvidence {
    fun bdsmPornSearchGrid(page: Document): Element? =
        page
            .select(".search-page > .videos-page")
            .filter { grid ->
                grid.closest(
                    ".related, .recommendations, .trending, .popular, .suggestions, #feed, #related, " +
                        "#trending, #popular, aside"
                ) == null
            }
            .singleOrNull()

    fun literalCatalogueResult(
        document: Document,
        spec: SiteSpec,
        searchUrl: String,
        term: String,
    ): Document? {
        val listing = document.select(spec.cards)
        if (listing.isEmpty()) return null
        val result = Document.createShell(searchUrl)
        val grid =
            result.body().appendElement("div").attr("id", spec.searchContainer.removePrefix("#"))
        val query = term.replace('ё', 'е', ignoreCase = true)
        val attributes =
            listOf("href", "src", "data-src", "data-original", "data-lazy-src", "data-thumb")
        val mediaSelector = attributes.joinToString(", ") { "[$it]" }
        for (card in listing) {
            val title =
                card
                    .selectFirst(spec.titleSelector)
                    ?.text()
                    .orEmpty()
                    .replace('ё', 'е', ignoreCase = true)
            if (!matchesTitle(title, query)) continue
            // Preserve the actual mirror for relative video and image addresses.
            val clone = card.clone()
            for (element in clone.select(mediaSelector)) {
                for (attribute in attributes) {
                    if (element.hasAttr(attribute)) {
                        element.absUrl(attribute).takeIf(String::isNotBlank)?.let {
                            element.attr(attribute, it)
                        }
                    }
                }
            }
            grid.appendChild(clone)
        }
        // An empty catalogue sample cannot establish that the actual search has no matches.
        return result.takeIf { grid.selectFirst(spec.cards) != null }
    }

    fun matchesBdsmListing(title: String, url: String, matches: (String) -> Boolean): Boolean =
        matches(title) || Metadata.cardTags(url).any(matches)

    fun xHamsterSearchRoute(requested: HttpUrl, actual: HttpUrl): Boolean {
        val hosts = setOf("ru.xhamster.com", "xhamster.com", "www.xhamster.com")
        val original = requested.pathSegments.dropLastWhile(String::isEmpty)
        val destination = actual.pathSegments.dropLastWhile(String::isEmpty)
        return requested.host in hosts &&
            actual.host in hosts &&
            original.size == 2 &&
            original.first() == "search" &&
            destination.size == 2 &&
            destination.first() == "search" &&
            original.last().equals(destination.last(), ignoreCase = true)
    }

    /**
     * The search entity identifies the query and counts its matches independently of page widgets.
     */
    fun xHamsterResults(
        state: JSONObject,
        requestedQuery: String,
        responseCode: String = "",
    ): JSONArray? {
        if (
            responseCode.isNotEmpty() &&
                responseCode.toIntOrNull() !in HttpStatus.OK..HttpStatus.SUCCESS_END
        )
            return null
        fun normalize(query: String) = Metadata.clean(query.replace('+', ' '))
        val term = normalize(requestedQuery)
        val entity = state.optJSONObject("entity") ?: return null
        if (
            state.optString("searchScope") != "video" ||
                term.isBlank() ||
                entity.optLong("total") <= 0
        )
            return null
        val query = normalize(entity.optString("queryOrig"))
        val uncorrected = normalize(entity.optString("queryUncorrected"))
        if (
            !query.equals(term, ignoreCase = true) ||
                uncorrected.isNotBlank() && !uncorrected.equals(term, ignoreCase = true)
        )
            return null
        val items =
            state.optJSONObject("searchResult")?.optJSONArray("videoThumbProps")?.takeIf {
                it.length() > 0
            } ?: return null
        // Without any match the site shows exactly this many random videos
        val isFallback =
            entity.optLong("total") == XHAMSTER_FALLBACK_TOTAL &&
                (entity.isNull("matchedType") || entity.optString("matchedType").isBlank())
        if (isFallback) {
            val titles =
                (0 until items.length()).map { items.optJSONObject(it)?.optString("title").orEmpty() }
            if (isUnrelated(titles, term)) return null
        }
        return items
    }

    /** No title has even the beginning of a word of the query, so it was not found at all */
    fun isUnrelated(titles: List<String>, query: String): Boolean {
        val stems =
            word
                .findAll(query.lowercase(Locale.ROOT))
                .map { it.value }
                .filter { it.length >= SHORT_STEM }
                .map { it.take((it.length - 1).coerceIn(SHORT_STEM, LONG_STEM)) }
                .toList()
        if (stems.isEmpty()) return false
        return titles.none { title ->
            val text = title.lowercase(Locale.ROOT)
            stems.any { it in text }
        }
    }

    fun xHamsterCategoryResults(state: JSONObject, slug: String): JSONArray? {
        val category = state.optJSONObject("channelInfo") ?: return null
        if (category.optString("type") != "video" || category.optString("slug") != slug) return null
        return state
            .optJSONObject("layoutPage")
            ?.optJSONObject("trendingVideoListProps")
            ?.optJSONArray("videoThumbProps")
    }

    /** HeavyR can swap ads and reorder a latest-uploads grid between two requests. */
    fun heavyRIsFallback(ids: Set<String>, reference: Set<String>): Boolean {
        if (ids.size < MIN_SAMPLE || reference.size < MIN_SAMPLE) return false
        val overlap = ids.count { it in reference }
        return overlap * OVERLAP_DENOMINATOR >= maxOf(ids.size, reference.size) * OVERLAP_NUMERATOR
    }

    private val word = Regex("""[\p{L}\p{N}]+""")

    fun matchesTitle(title: String, query: String): Boolean {
        val terms = word.findAll(query.lowercase()).map { it.value }.toList()
        val titleWords = word.findAll(title.lowercase()).map { it.value }.toSet()
        return terms.isNotEmpty() && terms.all { it in titleWords }
    }

    private val bdsmPornGuy = Regex("""пар(?:ень|ня|ню|нем|не|ни|ней|ням|нями|нях)|guys?""")
    private val bdsmPornSlave = Regex("""рабын(?:я|и|ю|ей|ь|ям|ями|ях)|slaves?""")
    private val bdsmPornRussian = Regex("""русск(?:ая|ую|ой|ие|их|ий|ое|ого|им|ими|ом)|russian""")
    private val bdsmPornHumiliation = Regex("""униж\p{L}+|униз\p{L}+|humiliat\p{L}+""")
    private val bdsmPornSlut = Regex("""шлюх(?:а|и|у|е|ой|ою|ам|ами|ах)?|sluts?|whores?""")
    private val bdsmPornNudity =
        Regex(
            """гол(?:ая|ую|ой|ою|ые|ых|ыми|ым|ому|ого|ый|ое|ом)|наг(?:ая|ую|ой|ие|их|ими|ый|ое)|""" +
                """обнаж[её]нн(?:ая|ую|ой|ые|ых|ыми|ый|ое)|naked|nudes?"""
        )
    private val bdsmPornSpanking =
        Regex(
            """порк(?:а|и|е|у|ой|ою|ам|ами|ах)|(?:вы)?пор(?:оть|ол[аио]?|от[аоы]?)|порют|spank(?:s|""" +
                """ed|ing)?|whip(?:s|ped|ping)?"""
        )

    /**
     * Russian titles use other forms of the same word (медсестра / медсестру / медсестрой), so a
     * long word also matches a title word that starts the same way, up to its last two letters.
     */
    private fun sameBdsmWord(titleWord: String, wanted: String): Boolean {
        if (titleWord == wanted) return true
        val length = minOf(titleWord.length, wanted.length)
        if (length < 5) return false
        val stem = maxOf(4, minOf(wanted.length - 2, length))
        return titleWord.regionMatches(0, wanted, 0, stem)
    }

    fun bdsmPornTitleMatcher(query: String): (String) -> Boolean {
        val term = Metadata.clean(query).lowercase(Locale.ROOT)
        val aliases = Translation.searchAliases(term)
        val wordPattern =
            when {
                term in setOf("guy", "парень") -> bdsmPornGuy
                term in setOf("рабыня", "рабыни", "slave", "slaves") -> bdsmPornSlave
                term in setOf("русская", "русские", "russian") -> bdsmPornRussian
                term in Translation.bdsmPornHumiliationForms -> bdsmPornHumiliation
                "порка" in aliases || bdsmPornSpanking.matches(term) -> bdsmPornSpanking
                term in Translation.bdsmPornSlutForms -> bdsmPornSlut
                bdsmPornNudity.matches(term) -> bdsmPornNudity
                else -> null
            }
        val forms =
            if (term in Translation.bdsmPornPiperForms) Translation.bdsmPornPiperForms
            else setOf(term)
        val phrases =
            (forms + aliases)
                .map { text -> word.findAll(text).map { it.value }.toList() }
                .filter { it.isNotEmpty() }
        return { title ->
            val titleWords = word.findAll(title.lowercase(Locale.ROOT)).map { it.value }.toSet()
            if (wordPattern != null) titleWords.any(wordPattern::matches) || term in titleWords
            else
                phrases.any { phrase ->
                    phrase.all { wanted -> titleWords.any { sameBdsmWord(it, wanted) } }
                }
        }
    }
}
