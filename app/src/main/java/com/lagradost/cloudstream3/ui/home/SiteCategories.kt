package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.StopWords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** All categories of a site, not only those that its plugin has. This is only a guess and does not
 * work on every site. */
object SiteCategories {
    class Videos(val items: List<SearchResponse>, val isHorizontal: Boolean, val hasNext: Boolean)

    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    private const val FIND_TIMEOUT_MS = 60_000L
    private const val LOAD_TIMEOUT_MS = 25_000L

    private val memory = ConcurrentHashMap<String, List<SiteCategory>>()
    private val othersMemory = ConcurrentHashMap<String, List<SiteCategory>>()

    /** The plugin can not open these by itself */
    private val onlySearch: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private const val FOLDER = "site_categories"

    /** So many sites are asked at the same time while nobody waits for it */
    private const val AHEAD_AT_ONCE = 3
    private val isAhead = AtomicBoolean(false)
    private val searches = ConcurrentHashMap<String, Mutex>()

    private fun file(site: String): File? = context?.let {
        File(File(it.filesDir, FOLDER).apply { mkdirs() }, "${site.hashCode()}.json")
    }

    private fun isOld(site: String): Boolean {
        val file = file(site) ?: return true
        return System.currentTimeMillis() - file.lastModified() > MAX_AGE_MS
    }

    /** Loads already-saved category JSON files from disk into RAM so My homepage opens with exact counts immediately */
    fun warmMemory(sites: List<MainAPI>) {
        for (api in sites) {
            if (memory.containsKey(api.name)) continue
            val saved = safe {
                file(api.name)?.takeIf { it.exists() }?.let { fromJson(it.readText()) }
            }.orEmpty()
            if (saved.isNotEmpty()) {
                memory[api.name] = saved
                othersMemory.remove(api.name)
            }
        }
    }

    /** So that they are there at once when somebody wants to see them */
    suspend fun loadAhead(sites: List<MainAPI>) {
        warmMemory(sites)
        if (isAhead.getAndSet(true)) return
        val limit = Semaphore(AHEAD_AT_ONCE)
        coroutineScope {
            for (api in sites) launch {
                limit.withPermit { if (isOld(api.name)) find(api) }
            }
        }
    }

    private fun filterOthers(api: MainAPI, all: List<SiteCategory>): List<SiteCategory> {
        val names = api.mainPage.map { it.name }
        val words = PluginExtras.userStopWords(api)
        val stopped = StopWords.commonFor(api) +
                StopWords.ofSite(api.name).of(words?.second.orEmpty())
        return CategoryParser.others(api.mainPage.map { it.data }, names, all)
            .filter { !HiddenVideos.hasStopWord(stopped, it.name, emptyList()) }
    }

    /** Zero-I/O synchronous lookup of cached extra categories for instant My homepage open (null if not in RAM yet) */
    fun cachedOthersOf(api: MainAPI): List<SiteCategory>? {
        othersMemory[api.name]?.let { return it }
        val all = memory[api.name] ?: return null
        return filterOthers(api, all).also { othersMemory[api.name] = it }
    }

    /** What a site has besides the rows of its plugin, sorted by name. Without everything that
     * the stop words leave out. */
    suspend fun othersOf(api: MainAPI): List<SiteCategory> {
        othersMemory[api.name]?.let { return it }
        val all = of(api)
        return filterOthers(api, all).also { othersMemory[api.name] = it }
    }

    /** Empty if none were found */
    suspend fun of(api: MainAPI): List<SiteCategory> {
        memory[api.name]?.let { return it }
        // Old ones are better than none, there are new ones soon
        val saved = safe {
            file(api.name)?.takeIf { it.exists() }?.let { fromJson(it.readText()) }
        }.orEmpty()
        if (saved.isNotEmpty()) {
            memory[api.name] = saved
            othersMemory.remove(api.name)
            return saved
        }
        // Only once, no matter who asks for it
        return searches.getOrPut(api.name) { Mutex() }.withLock { memory[api.name] ?: find(api) }
    }

    private suspend fun find(api: MainAPI): List<SiteCategory> {
        val found = withTimeoutOrNull(FIND_TIMEOUT_MS) {
            CategoryFinder.find(api.mainUrl, api.mainPage.map { it.data }) { document(it) }
        }.orEmpty()
        if (found.isNotEmpty()) {
            memory[api.name] = found
            othersMemory.remove(api.name)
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
