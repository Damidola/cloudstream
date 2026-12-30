package com.lagradost.cloudstream3.ui.search

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.home.SiteCategories
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/** How many results the sites have, without loading all of them. For this the pages are used that
 * the plugins read anyway. */
object SearchTotals {
    /** @param isGuess Calculated from the number of pages
     * @param hasMore If there could be more */
    data class Count(val value: Int, val isGuess: Boolean = false, val hasMore: Boolean = false) {
        override fun toString() =
            (if (isGuess) "~" else "") + SiteCategories.format(value) + if (hasMore) "+" else ""

        /** To compare them, more than 25 is a bit more than 25 and still less than 26 */
        val rank: Long get() = value * 2L + if (hasMore) 1 else 0

        operator fun plus(other: Count) = Count(
            (value.toLong() + other.value).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            isGuess || other.isGuess, hasMore || other.hasMore
        )
    }

    private class Search(val query: String) {
        val words = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    }

    @Volatile
    private var search: Search? = null
    private val found = ConcurrentHashMap<String, SearchTotalParser.Info>()

    private val _version = MutableLiveData(0)

    /** Changes when something new is known */
    val version: LiveData<Int> get() = _version

    fun begin(query: String) {
        if (found.size > 500) found.clear()
        search = Search(query)
    }

    /** What is known about this search, to have the same numbers after a restart */
    fun toJson(query: String): JSONObject {
        val json = JSONObject()
        for ((key, info) in found) if (key.endsWith(" $query")) json.put(
            key, JSONObject().put("count", info.count).put("pages", info.pages)
                .put("last", info.isLastPage).put("guess", info.isGuess)
        )
        return json
    }

    fun restore(json: JSONObject) {
        for (key in json.keys()) {
            val info = json.getJSONObject(key)
            fun number(name: String) = if (info.has(name)) info.getInt(name) else null
            found.putIfAbsent(
                key, SearchTotalParser.Info(
                    number("count"), number("pages"), info.optBoolean("last"),
                    info.optBoolean("guess")
                )
            )
        }
    }

    private val shared = setOf("com", "co", "net", "org")

    /** The same for "www.example.com" and "m.example.com" */
    fun siteOf(url: String): String {
        val parts = url.substringAfter("://").substringBefore('/').substringBefore('?')
            .substringBefore(':').lowercase().split('.')
        val isShared = parts.size > 2 && parts[parts.size - 2] in shared
        return parts.takeLast(if (isShared) 3 else 2).joinToString(".")
    }

    private fun key(query: String, url: String) = "${siteOf(url)} $query"

    /** Only the first page with the results */
    fun isWanted(url: String): Boolean {
        val search = search ?: return false
        if (search.words.isEmpty() || found.containsKey(key(search.query, url))) return false
        val path = url.substringAfter("://").substringAfter('/', "")
        val text = runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path).lowercase()
        return search.words.all { it in text }
    }

    fun read(html: String, url: String) {
        val search = search ?: return
        if (!isWanted(url)) return
        val info = SearchTotalParser.parse(Jsoup.parse(html, url), search.words)
        if (info.count == null && info.pages == null) return
        if (found.putIfAbsent(key(search.query, url), info) == null)
            _version.postValue((0..Int.MAX_VALUE).random())
    }

    /** All sites at once would only slow down what is on screen */
    private val countLimit = Semaphore(3)

    /** For sites that do not show it, only some plugins can count */
    suspend fun count(api: MainAPI, query: String) {
        val total = countLimit.withPermit {
            if (search?.query != query) return
            PluginExtras.totalOf(api, query)
        } ?: return
        val info = SearchTotalParser.Info(total, null, false, isGuess = true)
        if (found.putIfAbsent(key(query, api.mainUrl), info) == null)
            _version.postValue((0..Int.MAX_VALUE).random())
    }

    private class Stable {
        var pageSize = 0
        var shown: Count? = null
        /** 0 unknown, 1 pages estimate, 2 plugin estimate, 3 site total, 4 finished */
        var kind = 0
    }

    private val stable = ConcurrentHashMap<String, Stable>()

    fun of(query: String?, mainUrl: String?, data: ExpandableSearchList): Count {
        if (query == null || mainUrl == null) return countOf(
            null,
            if (data.hasNext) maxOf(data.list.size, data.perPage) else data.list.size,
            data.hasNext, data.perPage
        )
        val k = key(query, mainUrl)
        val info = found[k]
        val loaded = data.list.size
        val st = stable.getOrPut(k) { Stable() }
        synchronized(st) {
            if (stable.size > 500) stable.clear()
            // The first page decides how many videos one page has. Later pages do not change it.
            if (data.currentPage <= 1) {
                val size = if (data.hasNext) maxOf(data.list.size, data.perPage) else data.list.size
                if (size > st.pageSize) st.pageSize = size
            } else if (st.pageSize <= 0) {
                st.pageSize = data.perPage.coerceAtLeast(1)
            }
            val pageSize = st.pageSize.coerceAtLeast(1)
            val (candidate, kind) = candidate(info, loaded, data.hasNext, pageSize, data.currentPage)
            val old = st.shown
            if (old == null) {
                st.shown = candidate
                st.kind = kind
                return candidate
            }
            if (!data.hasNext) {
                if (loaded > old.value) {
                    st.shown = Count(loaded)
                } else if (st.kind != 4 && loaded < old.value && (old.isGuess || old.hasMore)) {
                    // Filters and a partial last page often leave a small difference
                    val largeGap = old.value - loaded > pageSize &&
                        loaded.toLong() * 2 < old.value.toLong()
                    if (largeGap) st.shown = Count(loaded)
                }
                st.kind = 4
                return st.shown ?: old
            }
            if (loaded > old.value) {
                // Keep the same number and only mark that there is more
                val next = Count(old.value, isGuess = false, hasMore = true)
                st.shown = next
                return next
            }
            if (st.kind == 4) return old
            if (kind > st.kind && candidate.value >= loaded) {
                st.shown = candidate
                st.kind = kind
                return candidate
            }
            // The first page can still fill up before any later page is loaded
            if (st.kind == 0 && kind == 0 && data.currentPage <= 1 && candidate.value > old.value) {
                st.shown = candidate
                return candidate
            }
            return old
        }
    }

    private fun candidate(
        info: SearchTotalParser.Info?, loaded: Int, hasNext: Boolean, pageSize: Int, currentPage: Int
    ): Pair<Count, Int> {
        if (!hasNext) return Count(loaded) to 4
        info?.count?.takeIf { it >= loaded }?.let {
            return Count(it, isGuess = info.isGuess) to if (info.isGuess) 2 else 3
        }
        val pages = info?.pages
        if (pages != null) {
            val guess = (pages.toLong() * pageSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            if (guess > loaded) return Count(
                guess, isGuess = true, hasMore = !info.isLastPage
            ) to 1
        }
        val base = if (currentPage <= 1) maxOf(pageSize, loaded) else pageSize
        return Count(base.coerceAtLeast(loaded), hasMore = true) to 0
    }

    /** @param loaded How many there are already */
    fun countOf(
        info: SearchTotalParser.Info?, loaded: Int, hasNext: Boolean, perPage: Int
    ): Count {
        if (!hasNext) return Count(loaded)
        info?.count?.takeIf { it >= loaded }?.let { return Count(it, isGuess = info.isGuess) }
        val pages = info?.pages ?: return Count(loaded, hasMore = true)
        val guess = (pages.toLong() * perPage).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return if (guess <= loaded) Count(loaded, hasMore = true)
        else Count(guess, isGuess = info.isLastPage, hasMore = !info.isLastPage)
    }
}
