package com.lagradost.cloudstream3.plugins

import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.logError
import kotlinx.coroutines.CancellationException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.withContext

/** What our plugins know in addition to the normal interface. All others do not have these methods,
 * so they are found by their name. */
object PluginExtras {
    private val methods = ConcurrentHashMap<Pair<Class<*>, String>, List<Method>>()

    private fun method(api: MainAPI, name: String, vararg types: Class<*>): Method? =
        methods.getOrPut(api.javaClass to name) {
            listOfNotNull(runCatching { api.javaClass.getMethod(name, *types) }.getOrNull())
        }.firstOrNull()

    /** Seconds, if the site has shown the length next to the video */
    fun lengthOf(apiName: String, url: String): Int? {
        val api = getApiFromNameNull(apiName) ?: return null
        val method = method(api, "videoLength", String::class.java) ?: return null
        return runCatching { method.invoke(api, url) as? Int }.getOrNull()?.takeIf { it > 0 }
    }

    /** What the page of the video says, only known after it was loaded */
    fun isVertical(api: MainAPI, url: String): Boolean? {
        val method = method(api, "isVideoVertical", String::class.java) ?: return null
        return runCatching { method.invoke(api, url) as? Boolean }.getOrNull()
    }

    /** How many videos are on the first page of a search, see [firstCards] */
    fun listedCount(api: MainAPI, query: String): Int? {
        val method = method(api, "videosListed", String::class.java) ?: return null
        return runCatching { method.invoke(api, query) as? Int }.getOrNull()?.takeIf { it > 0 }
    }

    /** Not every page has the title, see [com.lagradost.cloudstream3.ui.KnownTitles] */
    fun rememberTitle(api: MainAPI, url: String, title: String) {
        val method = method(api, "rememberTitle", String::class.java, String::class.java) ?: return
        runCatching { method.invoke(api, url, title) }
    }

    /** Milliseconds with nothing but the logo of the site, known after the page was loaded */
    fun introOf(api: MainAPI, url: String): Long {
        val method = method(api, "introOf", String::class.java) ?: return 0
        return runCatching { method.invoke(api, url) as? Long }.getOrNull() ?: 0
    }

    private val checking = ConcurrentHashMap<String, Boolean>()

    /** If the homepage can have videos that are only refused when their page is opened */
    fun hasUnchecked(api: MainAPI): Boolean = checking.getOrPut(api.name) {
        val method = method(api, "checksListings") ?: return@getOrPut false
        runCatching { method.invoke(api) as? Boolean }.getOrNull() == false
    }

    /** Its page is asked for another cover then */
    fun coverFailed(api: MainAPI, url: String, cover: String) {
        val method = method(api, "coverFailed", String::class.java, String::class.java) ?: return
        runCatching { method.invoke(api, url, cover) }
    }

    /** If it knows everything that is asked for here */
    fun isOurs(api: MainAPI) =
        method(api, "videoTotal", String::class.java, Continuation::class.java) != null

    /** Everything a plugin would leave out is shown, until the app is started again */
    fun useFilters(use: Boolean) {
        for (api in apis.withLock { apis.toList() }) {
            val method = method(api, "useFilters", Boolean::class.javaPrimitiveType!!) ?: continue
            runCatching { method.invoke(api, use) }
        }
    }

    /** The words a plugin leaves out by itself: those of all sites and its own, null if it has none */
    /** What the user sees and what the app applies. Shorts plugins have no default stop words,
     * also not the ones that were installed before this changed. */
    fun userStopWords(api: MainAPI): Pair<List<String>, List<String>>? =
        if (isShortsSource(api)) emptyList<String>() to emptyList<String>() else stopWords(api)

    fun stopWords(api: MainAPI): Pair<List<String>, List<String>>? {
        val method = method(api, "stopWords") ?: return null
        val lists = runCatching { method.invoke(api) as? List<*> }.getOrNull() ?: return null
        val (all, own) = List(2) { index ->
            (lists.getOrNull(index) as? List<*>).orEmpty().filterIsInstance<String>()
        }
        return all to own
    }

    class ShortsInfo(
        val tags: List<String> = emptyList(),
        val description: String? = null,
        val author: String? = null,
        /** The same for the same video, even if it was posted again under another id or title */
        val media: String? = null,
    ) {
        fun merge(other: ShortsInfo?): ShortsInfo = if (other == null) this else ShortsInfo(
            (tags + other.tags).map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() },
            description?.takeIf { it.isNotBlank() } ?: other.description,
            author?.takeIf { it.isNotBlank() } ?: other.author,
            media?.takeIf { it.isNotBlank() } ?: other.media,
        )
    }

    /** Tags, description and author that a shorts plugin already got with its listing */
    fun shortsInfo(apiName: String, url: String): ShortsInfo? =
        getApiFromNameNull(apiName)?.let { shortsInfo(it, url) }

    fun shortsInfo(api: MainAPI, url: String): ShortsInfo? {
        val method = method(api, "shortsInfo", String::class.java) ?: return null
        return runCatching {
            val raw = method.invoke(api, url) as? String ?: return@runCatching null
            val json = org.json.JSONObject(raw)
            val tags = json.optJSONArray("tags")
            ShortsInfo(
                if (tags == null) emptyList() else (0 until tags.length()).map { tags.optString(it) },
                json.optString("description").ifBlank { null },
                json.optString("author").ifBlank { null },
                json.optString("media").ifBlank { null },
            )
        }.getOrNull()
    }

    /** Default stop words of a shorts plugin that only count for tags */
    fun shortsTagStopWords(api: MainAPI): Map<String, com.lagradost.cloudstream3.ui.shorts.ShortsStopWords.Kind> {
        val method = method(api, "shortsTagStopWords") ?: return emptyMap()
        val words = runCatching { method.invoke(api) as? Array<*> }.getOrNull() ?: return emptyMap()
        val kind = com.lagradost.cloudstream3.ui.shorts.ShortsStopWords.Kind.TAG_ONLY
        val exact = com.lagradost.cloudstream3.ui.shorts.ShortsStopWords.Kind.EXACT_TAG
        return words.filterIsInstance<String>().associate {
            if (it.startsWith("=")) it.substring(1) to exact else it to kind
        }
    }

    fun changeStopWords(api: MainAPI, words: List<List<String>>) {
        val method = method(api, "changeStopWords", List::class.java) ?: return
        runCatching { method.invoke(api, words) }
    }

    private val shortsSources = ConcurrentHashMap<Class<*>, Boolean>()

    /** Plugins of the separate shorts group, which are only used by the feed */
    fun isShortsSource(api: MainAPI): Boolean = shortsSources.getOrPut(api.javaClass) {
        method(api, "isShortsSource") != null
    }

    fun isShortsSource(apiName: String): Boolean =
        getApiFromNameNull(apiName)?.let { isShortsSource(it) } == true

    /** "slug|Name" of the genres of a shorts plugin, empty for all others */
    fun shortsGenres(api: MainAPI): List<Pair<String, String>> {
        val method = method(api, "shortsGenres") ?: return emptyList()
        val array = runCatching { method.invoke(api) as? Array<*> }.getOrNull() ?: return emptyList()
        return array.filterIsInstance<String>().map { it.substringBefore('|') to it.substringAfter('|') }
    }

    /** Tells a shorts plugin which of its genres the feed wants, comma separated slugs */
    fun useShortsGenres(api: MainAPI, genres: List<String>) {
        val method = method(api, "useShortsGenres", String::class.java) ?: return
        runCatching { method.invoke(api, genres.joinToString(",")) }
    }

    /** Every plugin keeps the pages it has read for a while */
    fun freeMemory() {
        for (api in apis.withLock { apis.toList() }) {
            val method = method(api, "freeMemory") ?: continue
            runCatching { method.invoke(api) }
        }
    }

    private suspend fun call(api: MainAPI, name: String, text: String): Any? {
        val method = method(api, name, String::class.java, Continuation::class.java) ?: return null
        return try {
            suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
                try {
                    method.invoke(api, text, continuation)
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    /** How many videos a row of the homepage or a search has */
    suspend fun totalOf(api: MainAPI, query: String): Int? =
        (call(api, "videoTotal", query) as? Int)?.takeIf { it > 0 }

    /** The first videos of a search that is running, long before all of them are checked */
    suspend fun firstCards(api: MainAPI, query: String, count: Int): List<SearchResponse> =
        withContext(CoroutineName("cards-$count")) {
            (call(api, "firstCards", query) as? List<*>).orEmpty()
                .filterIsInstance<SearchResponse>()
        }
}
