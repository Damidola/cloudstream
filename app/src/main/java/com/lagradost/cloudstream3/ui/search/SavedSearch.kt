package com.lagradost.cloudstream3.ui.search

import android.content.Context
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.ui.KnownTitles
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The search as it was when the app was left, to continue at the same place after a restart */
data class SavedSearch(
    val query: String?,
    val filters: SearchFilters,
    /** Only this site is shown, null for all */
    val selectedSite: String?,
    val sites: Set<String>,
    /** Sites that had not answered yet */
    val pending: Set<String>,
    val results: Map<String, ExpandableSearchList>,
    /** First visible item */
    val position: Int,
    /** How many sites there are, also those that are turned off */
    val installed: Int? = null,
    /** See [SearchTotals.toJson] */
    val totals: JSONObject = JSONObject(),
    /** See [SiteSpeed.lastTimes] */
    val times: Map<String, Long> = emptyMap(),
) {
    private fun toJson(): JSONObject {
        val sitesJson = JSONArray()
        for ((name, data) in results) {
            val items = data.list.take(MAX_ITEMS)
            sitesJson.put(
                JSONObject()
                    .put("name", name)
                    .put("page", data.currentPage)
                    // The pages after the removed ones would leave a hole
                    .put("hasNext", data.hasNext && items.size == data.list.size)
                    .put("items", JSONArray(items.map { itemToJson(it) }))
            )
        }
        return JSONObject()
            .put("query", query)
            .put("filters", filtersToJson(filters))
            .put("selectedSite", selectedSite)
            .put("sites", JSONArray(sites))
            .put("pending", JSONArray(pending))
            .put("results", sitesJson)
            .put("position", position)
            .put("installed", installed)
            .put("totals", totals)
            .put("times", JSONObject(times))
    }

    /** Only used for its name, as plugins may not be loaded yet */
    /** Stands for a plugin that is not loaded yet */
    class SavedApi(override var name: String) : MainAPI()

    companion object {
        private const val MAX_ITEMS = 300
        private const val FILE = "plus_search.json"
        private val lock = Any()

        fun save(context: Context, search: SavedSearch) = synchronized(lock) {
            try {
                val file = File(context.filesDir, FILE)
                val temp = File(context.filesDir, "$FILE.tmp")
                temp.writeText(search.toJson().toString())
                if (!temp.renameTo(file)) temp.delete()
            } catch (e: Exception) {
                logError(e)
            }
        }

        fun load(context: Context): SavedSearch? = synchronized(lock) {
            try {
                val file = File(context.filesDir, FILE)
                if (file.exists()) fromJson(JSONObject(file.readText())) else null
            } catch (e: Exception) {
                logError(e)
                null
            }
        }

        /** For when its plugin may not be loaded yet */
        fun cardOf(site: String, name: String, url: String, poster: String?): SearchResponse =
            SavedApi(site).newMovieSearchResponse(name, url, TvType.Movie, false) {
                posterUrl = poster
            }

        /** @return null if there are none */
        fun cardsToJson(cards: List<SearchResponse>): JSONObject? {
            val site = cards.firstOrNull()?.apiName ?: return null
            return JSONObject().put("name", site)
                .put("items", JSONArray(cards.filter { it.apiName == site }.map { itemToJson(it) }))
        }

        fun cardsFromJson(json: JSONObject): List<SearchResponse> {
            val api = SavedApi(json.getString("name"))
            return json.optJSONArray("items").objects().map { itemFromJson(api, it) }
        }

        private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key)
        private fun JSONObject.int(key: String) = if (isNull(key)) null else optInt(key)
        private fun JSONObject.double(key: String) =
            if (isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }

        private fun JSONArray?.strings(): List<String> =
            if (this == null) emptyList() else (0 until length()).map { getString(it) }

        private fun JSONArray?.objects(): List<JSONObject> =
            if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

        private fun fromJson(json: JSONObject) = SavedSearch(
            query = json.text("query"),
            filters = json.optJSONObject("filters")?.let { filtersFromJson(it) } ?: SearchFilters(),
            selectedSite = json.text("selectedSite"),
            sites = json.optJSONArray("sites").strings().toSet(),
            pending = json.optJSONArray("pending").strings().toSet(),
            results = json.optJSONArray("results").objects().associate { site ->
                val name = site.getString("name")
                val api = SavedApi(name)
                name to ExpandableSearchList(
                    site.optJSONArray("items").objects().map { itemFromJson(api, it) },
                    site.optInt("page", 1), site.optBoolean("hasNext")
                )
            },
            position = json.optInt("position"),
            installed = json.int("installed"),
            totals = json.optJSONObject("totals") ?: JSONObject(),
            times = json.optJSONObject("times")?.let { times ->
                times.keys().asSequence().associateWith { times.getLong(it) }
            }.orEmpty(),
        )

        private fun filtersToJson(filters: SearchFilters) = JSONObject()
            .put("sort", filters.sort.name)
            .put("minSeconds", filters.minSeconds)
            .put("maxSeconds", filters.maxSeconds)
            .put("minRating", filters.minRating)
            .put("genres", JSONArray(filters.genres))
            .put("hideCam", filters.hideCam)
            .put("showUnknown", filters.showUnknown)

        private fun filtersFromJson(json: JSONObject) = SearchFilters(
            sort = SearchSort.entries.firstOrNull { it.name == json.text("sort") }
                ?: SearchSort.DEFAULT,
            minSeconds = json.length("min"),
            maxSeconds = json.length("max"),
            minRating = json.int("minRating"),
            genres = json.optJSONArray("genres").strings().toSet(),
            hideCam = json.optBoolean("hideCam"),
            showUnknown = json.optBoolean("showUnknown", true),
        )

        private fun itemToJson(item: SearchResponse): JSONObject {
            val meta = SearchMetaStore[item]
            val year = when (item) {
                is MovieSearchResponse -> item.year
                is TvSeriesSearchResponse -> item.year
                is AnimeSearchResponse -> item.year
                else -> null
            }
            return JSONObject()
                .put("name", item.name)
                .put("url", item.url)
                .put("type", item.type?.name)
                .put("poster", item.posterUrl)
                .put("headers", item.posterHeaders?.let { JSONObject(it) })
                .put("quality", item.quality?.name)
                .put("year", year ?: meta?.year)
                .put("score", item.score?.toDouble(10) ?: meta?.rating)
                .put("seconds", meta?.durationSeconds)
                .put("exact", meta?.exact)
                .put("tags", meta?.tags?.let { JSONArray(it) })
        }

        private fun itemFromJson(api: MainAPI, json: JSONObject): SearchResponse {
            val savedYear = json.int("year")
            val savedType = TvType.entries.firstOrNull { it.name == json.text("type") }
            KnownTitles.put(json.getString("url"), json.getString("name"))
            val item = api.newMovieSearchResponse(
                json.getString("name"), json.getString("url"), fix = false
            ) {
                type = savedType
                posterUrl = json.text("poster")
                posterHeaders = json.optJSONObject("headers")?.let { headers ->
                    headers.keys().asSequence().associateWith { headers.getString(it) }
                }
                quality = SearchQuality.entries.firstOrNull { it.name == json.text("quality") }
                year = savedYear
                score = Score.from10(json.double("score"))
            }
            val tags = json.optJSONArray("tags").strings()
            val seconds = json.int("seconds")
            if (seconds != null || tags.isNotEmpty()) {
                SearchMetaStore.put(
                    item, SearchMeta(
                        durationSeconds = seconds, exact = json.optBoolean("exact"),
                        tags = tags, year = savedYear
                    )
                )
            }
            return item
        }
    }
}
