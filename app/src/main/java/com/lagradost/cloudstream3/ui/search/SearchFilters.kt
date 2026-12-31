package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.utils.alive
import android.content.Context
import android.view.View
import androidx.annotation.StringRes
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.clips.LengthFinder
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.Coroutines.main
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

enum class SearchSort(@StringRes val label: Int, private val symbol: String) {
    DEFAULT(R.string.search_sort_default, "☰"),
    LONGEST(R.string.search_sort_longest, "▇▅▂"),
    SHORTEST(R.string.search_sort_shortest, "▂▅▇"),
    NEWEST(R.string.search_sort_newest, "🆕"),
    POPULAR(R.string.search_sort_popular, "🔥"),
    RATING(R.string.search_sort_rating, "⭐"),
    NAME(R.string.search_sort_name, "🔤");

    /** With a symbol that shows what it does */
    fun getName(context: Context): String = "$symbol  ${context.getString(label)}"
}

data class SearchFilters(
    val sort: SearchSort = SearchSort.DEFAULT,
    /** Length in seconds, both ends inclusive */
    val minSeconds: Int? = null,
    val maxSeconds: Int? = null,
    /** 0-10 */
    val minRating: Int? = null,
    /** Normalized with [SearchFilterEngine.normalizeGenre], an item matches if it has any of them */
    val genres: Set<String> = emptySet(),
    val hideCam: Boolean = false,
    /** Keep items where the site has not told us what we filter on */
    val showUnknown: Boolean = true,
) {
    val hidesItems: Boolean
        get() = minSeconds != null || maxSeconds != null ||
                minRating != null || genres.isNotEmpty() || hideCam

    /** If the result depends on data that is only found by opening the page of the video */
    val dependsOnMeta: Boolean
        get() = minSeconds != null || maxSeconds != null || genres.isNotEmpty() ||
                sort != SearchSort.DEFAULT || minRating != null

    /** If more than the length has to be known */
    val needsPage: Boolean
        get() = minRating != null || genres.isNotEmpty() || (sort != SearchSort.DEFAULT &&
                sort != SearchSort.LONGEST && sort != SearchSort.SHORTEST)

    /** Uses the sorting and the length set for the plugin if none is selected in the search */
    fun withDefaultsOf(plugin: PluginSearchSettings): SearchFilters {
        if (isUnfiltered) return this
        val hasLength = minSeconds != null || maxSeconds != null
        return copy(
            sort = if (sort == SearchSort.DEFAULT) plugin.sort else sort,
            minSeconds = if (hasLength) minSeconds else plugin.minSeconds,
            maxSeconds = if (hasLength) maxSeconds else plugin.maxSeconds,
        )
    }

    companion object {
        /** To see how fast the search is without any filter, never kept for the next start */
        @Volatile
        var isUnfiltered = false
    }

    /** If a site that does its own filtering would answer the same for both filters */
    fun sameForSite(other: SearchFilters) =
        sort == other.sort && minSeconds == other.minSeconds && maxSeconds == other.maxSeconds &&
                genres == other.genres
}

/** A provider that can hand the filters over to the site, so they apply to the entire catalog. */
interface SiteFilterProvider {
    /** Display names of the categories the site can filter on */
    val siteCategories: List<String>

    suspend fun searchFiltered(
        query: String,
        page: Int,
        filters: SearchFilters
    ): SearchResponseList
}

/** What is known about a video beyond its [SearchResponse] */
data class SearchMeta(
    val durationSeconds: Int? = null,
    /** False if the site only gave us whole minutes */
    val exact: Boolean = false,
    val tags: List<String> = emptyList(),
    val year: Int? = null,
    val rating: Double? = null,
    /** Only the length is known, as the page of the video was not opened */
    val fromList: Boolean = false,
)

object SearchMetaStore {
    private const val MAX_SIZE = 5000
    private val store = ConcurrentHashMap<String, SearchMeta>()

    /** Cards on screen, only used on the main thread. Weak so that it never keeps a view alive. */
    private val cards = WeakHashMap<View, String>()

    private fun key(item: SearchResponse) = "${item.apiName}|${item.url}"

    operator fun get(item: SearchResponse): SearchMeta? = get(key(item))

    /** Only what is already in memory */
    internal fun cached(item: SearchResponse): SearchMeta? = store[key(item)]
    internal fun cached(apiName: String, url: String): SearchMeta? = store[apiName + "|" + url]

    internal fun get(key: String): SearchMeta? {
        val meta = store[key]
        if (meta?.durationSeconds != null) return meta
        // The page of the video does not always tell the length, but a list may have it
        val length = lengthOf(key.substringBefore('|'), key.substringAfter('|')) ?: return meta
        return meta?.copy(durationSeconds = length.seconds, exact = length.exact)
            ?: SearchMeta(durationSeconds = length.seconds, exact = length.exact, fromList = true)
    }

    private fun lengthOf(site: String, url: String): LengthStore.Length? {
        val known = LengthStore[url]
        // Asking the plugin takes much longer
        if (known?.exact == true) return known
        val listed = LengthFinder.secondsOf(url) ?: PluginExtras.lengthOf(site, url) ?: return known
        LengthStore.put(url, listed, exact = true)
        return LengthStore.Length(listed, exact = true)
    }

    /** Shows the length on the cards that did not have one */
    fun refresh() = main {
        for ((view, key) in cards.alive()) {
            if (store[key]?.durationSeconds == null) SearchResultBuilder.bindDuration(view, get(key))
        }
    }

    fun put(item: SearchResponse, meta: SearchMeta) {
        // Never all at once, some of them are on screen
        if (store.size > MAX_SIZE) store.keys.take(MAX_SIZE / 4).forEach { store.remove(it) }
        meta.durationSeconds?.let { LengthStore.put(item.url, it, meta.exact) }
        val key = key(item)
        val old = get(key)
        store[key] = if (old == null) meta else SearchMeta(
            durationSeconds = if (old.exact) old.durationSeconds
            else meta.durationSeconds ?: old.durationSeconds,
            exact = old.exact || meta.exact,
            tags = (old.tags + meta.tags).distinct(),
            year = meta.year ?: old.year,
            rating = meta.rating ?: old.rating,
            fromList = old.fromList && meta.fromList,
        )
        // The tags are only known now
        if (HiddenVideos.isStopped(item.apiName, "", meta.tags)) HiddenVideos.changed()
        main {
            for ((view, viewKey) in cards.alive()) {
                if (viewKey == key) SearchResultBuilder.bindDuration(view, get(key))
            }
        }
    }

    /** Finds out more about a card on screen, only set while the search is open */
    var loader: ((SearchResponse) -> Unit)? = null

    /** Must be called on the main thread */
    fun attach(view: View, item: SearchResponse) {
        cards[view] = key(item)
        val meta = get(item)
        val loader = loader
        if (loader != null) {
            if (meta?.fromList != false) loader(item)
        } else if (isLayout(PHONE) &&
            (meta?.durationSeconds == null || MissingLengths.needsCheck(item))
        ) MissingLengths.find(item)
    }

    /** Must be called on the main thread */
    fun isShown(item: SearchResponse): Boolean {
        val key = key(item)
        return cards.alive().any { (view, viewKey) -> viewKey == key && view.isShown }
    }
}

object SearchFilterEngine {
    private val camQualities = setOf(
        SearchQuality.Cam, SearchQuality.CamRip, SearchQuality.HdCam,
        SearchQuality.Telesync, SearchQuality.Telecine, SearchQuality.WorkPrint
    )

    /** Sites name the same genre differently, this only covers the most common ones */
    private val genreAliases: Map<String, String> = mapOf(
        "action" to listOf("боевик", "боевики", "бойовик", "бойовики", "экшен", "екшн"),
        "comedy" to listOf("комедия", "комедии", "комедія", "комедії"),
        "drama" to listOf("драма", "драмы", "драми"),
        "horror" to listOf("ужасы", "ужас", "жахи", "хоррор"),
        "thriller" to listOf("триллер", "триллеры", "трилер", "трилери"),
        "fantasy" to listOf("фэнтези", "фентези", "фентезі"),
        "sci-fi" to listOf(
            "фантастика", "science fiction", "sci fi", "научная фантастика", "наукова фантастика"
        ),
        "romance" to listOf("мелодрама", "мелодрамы", "мелодрами", "романтика", "romantic"),
        "crime" to listOf("криминал", "кримінал"),
        "detective" to listOf("детектив", "детективы", "детективи"),
        "adventure" to listOf("приключения", "пригоди", "приключение"),
        "family" to listOf("семейный", "семейные", "сімейний", "сімейні"),
        "animation" to listOf("мультфильм", "мультфильмы", "анимация", "мультфільм", "анімація"),
        "documentary" to listOf("документальный", "документальные", "документальний"),
        "history" to listOf("исторический", "история", "історичний", "історія", "historical"),
        "war" to listOf("военный", "военные", "військовий", "воєнний"),
    ).flatMap { (key, names) -> names.map { it to key } }.toMap()

    fun normalizeGenre(genre: String): String {
        val clean = genre.trim().lowercase(Locale.ROOT)
        return genreAliases[clean] ?: clean
    }

    private fun yearOf(item: SearchResponse, meta: SearchMeta?): Int? = when (item) {
        is MovieSearchResponse -> item.year
        is TvSeriesSearchResponse -> item.year
        is AnimeSearchResponse -> item.year
        else -> null
    } ?: meta?.year

    private fun ratingOf(item: SearchResponse, meta: SearchMeta?): Double? =
        item.score?.toDouble(10) ?: meta?.rating

    fun isCam(item: SearchResponse) = item.quality in camQualities

    fun hasRating(item: SearchResponse) = ratingOf(item, SearchMetaStore[item]) != null

    /** One from each list at a time, so the most relevant results of every site come first */
    fun interleave(lists: List<List<SearchResponse>>): List<SearchResponse> {
        val out = ArrayList<SearchResponse>(lists.sumOf { it.size })
        for (index in 0 until (lists.maxOfOrNull { it.size } ?: 0)) {
            for (list in lists) list.getOrNull(index)?.let { out.add(it) }
        }
        return out
    }

    fun apply(
        items: List<SearchResponse>,
        filters: SearchFilters,
        metaOf: (SearchResponse) -> SearchMeta? = { SearchMetaStore[it] }
    ): List<SearchResponse> {
        if (!filters.hidesItems && filters.sort == SearchSort.DEFAULT) return items

        // Meta may change in the background, sorting needs a stable value
        val withMeta = items.map { it to metaOf(it) }.filter { (item, meta) ->
            matches(item, meta, filters)
        }

        // Items without the value we sort on are always last, equal items keep their order
        fun <T : Comparable<T>> sorted(
            descending: Boolean,
            value: (Pair<SearchResponse, SearchMeta?>) -> T?
        ): List<Pair<SearchResponse, SearchMeta?>> {
            val order = if (descending) reverseOrder<T>() else naturalOrder<T>()
            return withMeta.map { it to value(it) }
                .sortedWith(compareBy(nullsLast(order)) { it.second })
                .map { it.first }
        }

        return when (filters.sort) {
            // Popularity is only known by the site
            SearchSort.DEFAULT, SearchSort.POPULAR -> withMeta
            SearchSort.NEWEST -> sorted(true) { yearOf(it.first, it.second) }
            SearchSort.RATING -> sorted(true) { ratingOf(it.first, it.second) }
            SearchSort.LONGEST -> sorted(true) { it.second?.durationSeconds }
            SearchSort.SHORTEST -> sorted(false) { it.second?.durationSeconds }
            SearchSort.NAME -> sorted(false) { it.first.name.lowercase() }
        }.map { it.first }
    }

    private fun matches(item: SearchResponse, meta: SearchMeta?, filters: SearchFilters): Boolean {
        if (filters.hideCam && item.quality in camQualities) return false

        fun <T : Comparable<T>> inRange(value: T?, min: T?, max: T?): Boolean {
            if (min == null && max == null) return true
            if (value == null) return filters.showUnknown
            return (min == null || value >= min) && (max == null || value <= max)
        }

        if (!inRange(
                meta?.durationSeconds,
                filters.minSeconds,
                filters.maxSeconds
            )
        ) return false
        if (!inRange(ratingOf(item, meta), filters.minRating?.toDouble(), null)) return false

        if (filters.genres.isNotEmpty()) {
            val tags = meta?.tags.orEmpty()
            if (tags.isEmpty()) return filters.showUnknown
            if (tags.none { normalizeGenre(it) in filters.genres }) return false
        }
        return true
    }

    /** Normalized genre to its display name, most common first */
    fun genresOf(
        items: List<SearchResponse>,
        siteCategories: List<String>,
        limit: Int = 80,
        metaOf: (SearchResponse) -> SearchMeta? = { SearchMetaStore[it] }
    ): List<Pair<String, String>> {
        val names = LinkedHashMap<String, String>()
        siteCategories.forEach { names.putIfAbsent(normalizeGenre(it), it) }
        items.flatMap { metaOf(it)?.tags.orEmpty() }
            .groupBy { normalizeGenre(it) }
            .entries.sortedByDescending { it.value.size }
            .take(limit)
            .forEach { (key, tags) -> names.putIfAbsent(key, tags.first().trim()) }
        return names.toList()
    }

    /** 754 -> 12:34, 3661 -> 1:01:01 */
    fun formatClock(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds / 60 % 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.ROOT, "%d:%02d", m, s)
    }

    /** 12:34 -> 754, 1:01:01 -> 3661 */
    fun parseClock(text: String?): Int? {
        val parts = text?.trim()?.split(":")?.map { it.trim().toIntOrNull() ?: return null }
            ?: return null
        if (parts.size !in 2..3) return null
        return parts.fold(0) { acc, part -> acc * 60 + part }
    }
}
