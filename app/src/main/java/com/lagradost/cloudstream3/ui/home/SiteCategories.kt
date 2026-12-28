package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.APIRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** All categories of a site, not only those that its plugin has. This is only a guess and does not
 * work on every site. */
object SiteCategories {
    class Videos(val items: List<SearchResponse>, val isHorizontal: Boolean, val hasNext: Boolean)

    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    private const val FIND_TIMEOUT_MS = 60_000L
    private const val LOAD_TIMEOUT_MS = 25_000L

    private val memory = ConcurrentHashMap<String, List<SiteCategory>>()

    /** The plugin can not open these by itself */
    private val onlySearch: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun file(site: String): File? = context?.let {
        File(File(it.cacheDir, "categories").apply { mkdirs() }, "${site.hashCode()}.json")
    }

    /** Empty if none were found */
    suspend fun of(api: MainAPI): List<SiteCategory> {
        memory[api.name]?.let { return it }
        val saved = safe {
            file(api.name)?.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < MAX_AGE_MS }
                ?.let { fromJson(it.readText()) }
        }.orEmpty()
        if (saved.isNotEmpty()) {
            memory[api.name] = saved
            return saved
        }
        val found = withTimeoutOrNull(FIND_TIMEOUT_MS) { find(api.mainUrl) }.orEmpty()
        if (found.isNotEmpty()) {
            memory[api.name] = found
            safe { file(api.name)?.writeText(toJson(found)) }
        }
        return found
    }

    suspend fun document(url: String): Document? = try {
        val response = app.get(url, timeout = 15)
        if (response.isSuccessful) Jsoup.parse(response.text, response.url) else null
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        logError(t)
        null
    }

    private suspend fun find(mainUrl: String): List<SiteCategory> {
        val main = mainUrl.trimEnd('/')
        val home = document(main)
        val pages = (home?.let { CategoryParser.listPages(it) }.orEmpty() +
                listOf("$main/categories/", "$main/categories"))
            .distinctBy { it.trimEnd('/') }.take(4)
        for (url in pages) {
            val page = document(url) ?: continue
            val first = CategoryParser.parse(page)
            if (first.isEmpty()) continue
            val rest = CategoryParser.nextPages(page).take(20).amap { next ->
                document(next)?.let { CategoryParser.parse(it) }.orEmpty()
            }
            return (first + rest.flatten()).distinctBy { it.url }.distinctBy { it.name.lowercase() }
        }
        return home?.let { CategoryParser.parse(it, isListPage = false) }.orEmpty()
    }

    fun toJson(categories: List<SiteCategory>): String = JSONArray().apply {
        for (it in categories) put(
            JSONObject().put("name", it.name).put("url", it.url)
                .put("count", it.count).put("image", it.image)
        )
    }.toString()

    fun fromJson(text: String): List<SiteCategory> {
        val json = JSONArray(text)
        return (0 until json.length()).map { index ->
            val item = json.getJSONObject(index)
            SiteCategory(
                item.getString("name"), item.getString("url"),
                if (item.has("count")) item.getInt("count") else null,
                if (item.has("image")) item.getString("image") else null
            )
        }
    }

    /** @return null if nothing was found */
    suspend fun load(api: MainAPI, category: SiteCategory, page: Int): Videos? {
        val key = "${api.name} ${category.url}"
        if (key !in onlySearch) {
            val videos = loadPage(api, category, page)
            // Never continue one with the other
            if (videos != null || page > 1) return videos
            onlySearch += key
        }
        val result = APIRepository(api).search(category.name, page) as? Resource.Success
        val items = result?.value?.items.orEmpty()
        if (items.isEmpty()) return null
        return Videos(items, api.mainPage.any { it.horizontalImages }, result?.value?.hasNext == true)
    }

    private suspend fun loadPage(api: MainAPI, category: SiteCategory, page: Int): Videos? {
        val data = CategoryParser.requestData(api.mainPage.map { it.data }, of(api), category)
            ?: return null
        val isHorizontal = api.mainPage.any { it.horizontalImages }
        val response: HomePageResponse? = try {
            withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                api.getMainPage(page, MainPageRequest(category.name, data, isHorizontal))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logError(t)
            null
        }
        val lists = response?.items.orEmpty()
        val items = lists.flatMap { it.list }.distinctBy { it.url }
        if (items.isEmpty()) return null
        return Videos(items, lists.any { it.isHorizontalImages }, response?.hasNext == true)
    }

    fun format(count: Int): String = String.format(Locale.US, "%,d", count).replace(',', ' ')

    /** How many videos a row has, with "~" if it is only calculated from the number of pages
     * @param data What the plugin uses for this row, or a link
     * @param perPage How many videos the first page had */
    suspend fun totalOf(api: MainAPI, name: String, data: String, perPage: Int): String? {
        val path = CategoryParser.path(data)
        val category = of(api).firstOrNull { it.url == data }
            ?: of(api).firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: of(api).firstOrNull { path.isNotEmpty() && CategoryParser.path(it.url) == path }
        category?.count?.let { return format(it) }
        PluginExtras.totalOf(api, data)?.let { return "~" + format(it) }

        // Some plugins use anything but a link
        val url = category?.url ?: when {
            data.any { it in "{}%|, " } -> null
            data.startsWith("http") -> data
            '/' in data -> "${api.mainUrl.trimEnd('/')}/${data.trimStart('/')}"
            else -> null
        } ?: return null
        val pages = document(url)?.let { CategoryParser.lastPage(it) } ?: return null
        return "~" + format((pages.toLong() * perPage).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}
