package com.lagradost.cloudstream3.ui.home

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.ui.APIRepository
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** @param category Name of the row on the homepage of the site, empty if it has no names */
data class CustomHomeRow(val site: String, val category: String) {
    val label: String get() = if (category.isBlank()) site else "$site · $category"
}

/** A homepage made of rows from several sites */
object CustomHome {
    /** Used like the name of a site, must never be shown */
    const val NAME = "CustomHome"
    private const val KEY = "plus_custom_home"

    /** One dead site must not stop all others from being shown */
    private const val ROW_TIMEOUT_MS = 20_000L
    private const val PARALLEL = 6

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    var rows: List<CustomHomeRow>
        get() = safe { preferences?.getString(KEY, null)?.let { fromJson(it) } }.orEmpty()
        set(value) {
            preferences?.edit { putString(KEY, toJson(value)) }
        }

    val sites: List<String> get() = rows.map { it.site }.distinct()

    /** Plugins are loaded one by one after the start */
    val isLoaded: Boolean get() = sites.all { getApiFromNameNull(it) != null }

    fun toJson(rows: List<CustomHomeRow>): String = JSONArray().apply {
        rows.forEach { put(JSONObject().put("site", it.site).put("category", it.category)) }
    }.toString()

    fun fromJson(text: String): List<CustomHomeRow> {
        val json = JSONArray(text)
        return (0 until json.length()).mapNotNull { index ->
            val row = json.optJSONObject(index) ?: return@mapNotNull null
            val site = row.optString("site").ifBlank { return@mapNotNull null }
            CustomHomeRow(site, row.optString("category"))
        }.distinct()
    }

    fun rowsOf(site: String, categories: List<String>): List<CustomHomeRow> =
        categories.filter { it.isNotBlank() }.distinct().ifEmpty { listOf("") }
            .map { CustomHomeRow(site, it) }

    fun createApi(): MainAPI = CustomHomeApi(rows)

    private class CustomHomeApi(private val rows: List<CustomHomeRow>) : MainAPI() {
        override var name = NAME
        override var lang = ""
        override val hasMainPage = true
        override val supportedTypes = emptySet<TvType>()
        override val getMainPageTimeoutMs: Long? = 240_000L
        override val mainPage = rows.map { MainPageData(it.label, it.label) }
        private val limit = Semaphore(PARALLEL)

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
            val row = rows.firstOrNull { it.label == request.name } ?: return null
            val response = limit.withPermit {
                withTimeoutOrNull(ROW_TIMEOUT_MS) { loadRow(row, page) }
            }
            // Otherwise the end of the row would ask for the same page again and again
            if (response == null && page > 1)
                return newHomePageResponse(HomePageList(row.label, emptyList()), false)
            return response
        }

        private suspend fun loadRow(row: CustomHomeRow, page: Int): HomePageResponse? {
            val api = getApiFromNameNull(row.site) ?: return null
            val index = api.mainPage.indexOfFirst { it.name == row.category }
            // The site was changed and no longer has it
            if (index < 0) return null
            val result = APIRepository(api).getMainPage(page, index) as? Resource.Success
            val pages = result?.value?.filterNotNull() ?: return null
            val lists = pages.flatMap { it.items }
            val items = lists.flatMap { it.list }.distinctBy { it.url }
            if (items.isEmpty()) return null
            return newHomePageResponse(
                HomePageList(row.label, items, lists.any { it.isHorizontalImages }),
                pages.any { it.hasNext }
            )
        }
    }
}
