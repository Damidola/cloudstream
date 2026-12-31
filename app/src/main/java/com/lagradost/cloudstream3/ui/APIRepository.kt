package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.APIHolder.unixTime
import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.pluginDispatcher
import android.util.LruCache
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class APIRepository(val api: MainAPI) {
    companion object {
        private const val FEW_RELATED = "few-related"
        private const val QUICK = "#few"

        // 2 minute timeout to prevent bad extensions/extractors from hogging the resources
        // No real provider should take longer, so we hard kill them.
        private const val DEFAULT_TIMEOUT = 120_000L
        private const val MAX_TIMEOUT = 4 * DEFAULT_TIMEOUT
        private const val MIN_TIMEOUT = 5_000L

        var dubStatusActive = HashSet<DubStatus>()

        val noneApi = object : MainAPI() {
            override var name = "None"
            override val supportedTypes = emptySet<TvType>()
            override var lang = ""
        }
        val randomApi = object : MainAPI() {
            override var name = "Random"
            override val supportedTypes = emptySet<TvType>()
            override var lang = ""
        }

        fun isInvalidData(data: String): Boolean {
            return data.isEmpty() || data == "[]" || data == "about:blank"
        }

        data class SavedLoadResponse(
            val unixTime: Long,
            val response: LoadResponse,
            val hash: Pair<String, String>
        )

        private val cache = atomicListOf<SavedLoadResponse>()
        private val plainCache = LruCache<Pair<String, String>, SavedLoadResponse>(60)

        init {
            afterPluginsLoadedEvent += { forceReload ->
                if (forceReload) {
                    cache.clear()
                    plainCache.evictAll()
                }
            }
        }

        /** Remembers a plain page already loaded elsewhere (e.g. Shorts feed) so opening its card is instant */
        fun rememberPlain(api: MainAPI, url: String, response: LoadResponse) {
            if (isInvalidData(url)) return
            response.tags = response.tags?.filter { it.isNotBlank() }
            val key = Pair(api.name, api.fixUrl(url))
            plainCache.put(key, SavedLoadResponse(unixTime, response, key))
        }

        /** Length of a video whose page is already known, without loading anything */
        fun cachedDuration(card: com.lagradost.cloudstream3.SearchResponse): Int? {
            val api = getApiFromNameNull(card.apiName) ?: return null
            val key = Pair(api.name, api.fixUrl(card.url))
            val full = cache.withLock {
                cache.firstOrNull {
                    (it.hash == key || it.hash == key.copy(second = key.second + QUICK)) &&
                            unixTime - it.unixTime < 60 * 10
                }?.response
            }
            return (full ?: plainCache[key]?.response)?.duration?.takeIf { it > 0 }
        }

        private const val PLAIN_TIMEOUT = 25_000L

        /** The page that was touched, see [open] */
        private class Opening(
            val key: Pair<String, String>, val page: Deferred<Resource<LoadResponse>>
        ) {
            private val time = unixTime

            /** The page is loading or it is there, so there is no reason to ask again */
            val isGood: Boolean
                get() = unixTime - time < OPENING_AGE && !page.isCancelled && (!page.isCompleted ||
                        runCatching { page.getCompleted() }.getOrNull() is Resource.Success)
        }

        private const val OPENING_AGE = 60 * 5
        private val opening = AtomicReference<Opening?>()

        /** Pages with their first related videos that are loading right now, see [loadFirst] */
        private val firsts = HashMap<Pair<String, String>, Deferred<Resource<LoadResponse>>>()
        private val openingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Begins while the finger is still on the card, the views of the page need a moment too */
        fun startOpening(apiName: String, url: String) {
            val api = getApiFromNameNull(apiName) ?: return
            if (isInvalidData(url)) return
            val repo = APIRepository(api)
            val key = repo.keyOf(url)
            if (opening.get()?.let { it.key == key && it.isGood } == true) {
                openingScope.launch {
                    val page = opening.get()?.takeIf { it.key == key }?.page?.await()
                    (page as? Resource.Success)?.value?.let {
                        com.lagradost.cloudstream3.ui.result.RelatedPreview.start(repo.relatedOf(url, it))
                    }
                }
                return
            }
            val page = openingScope.async { repo.openNow(url) }
            opening.set(Opening(key, page))
            openingScope.launch {
                (page.await() as? Resource.Success)?.value?.let {
                    com.lagradost.cloudstream3.ui.result.RelatedPreview.start(repo.relatedOf(url, it))
                }
            }
            // Its related videos belong to it, so they do not wait for the page
            if (PlusSettings.firstRelated > 0 && PluginExtras.isOurs(api)) {
                openingScope.launch { repo.prepareRelated(url) }
            }
        }

        private var cacheIndex: Int = 0
        const val CACHE_SIZE = 80

        fun getTimeout(desired: Long?): Long {
            return (desired ?: DEFAULT_TIMEOUT).coerceIn(MIN_TIMEOUT, MAX_TIMEOUT)
        }
    }

    val hasMainPage = api.hasMainPage
    val providerType = api.providerType
    val name = api.name
    val mainUrl = api.mainUrl
    val mainPage = api.mainPage
    val hasQuickSearch = api.hasQuickSearch
    val vpnStatus = api.vpnStatus

    private suspend fun <T> pluginCall(block: suspend () -> T): Resource<T> =
        safeApiCall { withContext(pluginDispatcher) {
            StopWords.tell(api)
            block()
        } }

    /** Only what is needed to play it, without related videos, see PlainPage in our plugins */
    private suspend fun loadPlain(url: String): Resource<LoadResponse> = safeApiCall {
        withContext(pluginDispatcher + CoroutineName("plain-page")) {
            StopWords.tell(api)
            KnownTitles.tell(api, url)
            withTimeout(PLAIN_TIMEOUT) { api.load(api.fixUrl(url)) ?: throw ErrorLoadingException() }
        }
    }

    private fun saved(hashes: List<Pair<String, String>>): LoadResponse? = cache.withLock {
        // 10 min save
        cache.firstOrNull { it.hash in hashes && (unixTime - it.unixTime) < 60 * 10 }?.response
    }

    private fun keyOf(url: String) = Pair(api.name, api.fixUrl(url))

    /** The page in memory, without suspending or asking the network */
    fun cachedPage(url: String): LoadResponse? {
        val key = keyOf(url)
        return saved(listOf(key, key.copy(second = key.second + QUICK)))
            ?: plainCache[key]?.takeIf { unixTime - it.unixTime < 60 * 10 }?.response
    }

    /** As fast as possible for a page that opens, our plugins do not look for related videos then */
    suspend fun open(url: String): Resource<LoadResponse> {
        cachedPage(url)?.let {
            val started = opening.get()
            if (started?.key == keyOf(url)) opening.compareAndSet(started, null)
            return Resource.Success(it)
        }
        val started = opening.getAndSet(null)?.takeIf { it.key == keyOf(url) && it.isGood }?.page
        return (started?.await() ?: openNow(url)).also { noteRefused(url, it) }
    }

    /** For something else than the page itself, which can still be opened after it */
    suspend fun peek(url: String): Resource<LoadResponse> =
        opening.get()?.takeIf { it.key == keyOf(url) && it.isGood }?.page?.await()
            ?: openNow(url).also { noteRefused(url, it, isAhead = true) }

    /** The page with its first related videos, only once at a time no matter who asks for it
     * @param isAhead Nobody has opened it yet, so its card must not go away because of it */
    suspend fun loadFirst(url: String, isAhead: Boolean = false): Resource<LoadResponse> {
        val key = keyOf(url)
        val job = synchronized(firsts) {
            firsts.getOrPut(key) {
                openingScope.async(start = CoroutineStart.LAZY) {
                    try {
                        load(url, isQuick = true, isAhead = isAhead)
                    } finally {
                        synchronized(firsts) { firsts.remove(key) }
                    }
                }
            }
        }
        job.start()
        return job.await()
    }

    /** Related videos that are already known for this page */
    fun relatedOf(url: String, page: LoadResponse): List<com.lagradost.cloudstream3.SearchResponse> {
        page.recommendations?.takeIf { it.isNotEmpty() }?.let { return it }
        val key = keyOf(url)
        return saved(listOf(key, key.copy(second = key.second + QUICK)))?.recommendations.orEmpty()
    }

    /** Only what is already in the memory */
    fun cachedRelated(url: String): List<com.lagradost.cloudstream3.SearchResponse> {
        val key = keyOf(url)
        return saved(listOf(key, key.copy(second = key.second + QUICK)))?.recommendations
            ?.takeIf { it.isNotEmpty() }
            ?: plainCache[key]?.takeIf { unixTime - it.unixTime < 60 * 10 }
                ?.response?.recommendations.orEmpty()
    }

    /** The first related videos of the video that plays in the feed, so its page opens with them */
    suspend fun prepareRelated(url: String) {
        if (PlusSettings.firstRelated == 0 || !PluginExtras.isOurs(api)) return
        val result = loadFirst(url, isAhead = true)
        (result as? Resource.Success)?.value?.recommendations?.let {
            com.lagradost.cloudstream3.ui.result.RelatedPreview.start(it)
        }
    }

    private suspend fun openNow(url: String): Resource<LoadResponse> {
        val key = keyOf(url)
        saved(listOf(key, key.copy(second = key.second + QUICK)))?.let { return Resource.Success(it) }
        plainCache[key]?.takeIf { unixTime - it.unixTime < 60 * 10 }?.let {
            return Resource.Success(it.response)
        }
        if (!PluginExtras.isOurs(api)) return load(url, isQuick = true, isAhead = true)
        return loadPlain(url).also { result ->
            val page = (result as? Resource.Success)?.value ?: return@also
            rememberPlain(api, url, page)
        }
    }

    /** The page has told that it is something the plugin leaves out, so its card goes as well */
    private fun noteRefused(url: String, result: Resource<LoadResponse>, isAhead: Boolean = false) {
        val error = (result as? Resource.Failure)?.errorString ?: return
        if (HiddenVideos.isRefusal(error)) HiddenVideos.refuse(api.name, url, isAhead)
    }

    /** The next [load] asks the plugin again */
    fun forget(url: String) {
        val hash = Pair(api.name, api.fixUrl(url))
        val quick = Pair(api.name, api.fixUrl(url) + QUICK)
        opening.set(null)
        plainCache.remove(hash)
        cache.withLock { cache.removeAll { it.hash == hash || it.hash == quick } }
    }

    /** @param isQuick Our plugins only look for the first recommendations then, see PlainPage there */
    suspend fun load(
        url: String, isQuick: Boolean = false, isAhead: Boolean = false
    ): Resource<LoadResponse> {
        return safeApiCall { withContext(
            if (isQuick) pluginDispatcher + CoroutineName(
                if (PlusSettings.firstRelatedAuto)
                    "$FEW_RELATED:" + PlusSettings.publishRelatedCount()
                else FEW_RELATED
            ) else pluginDispatcher
        ) {
            withTimeout(getTimeout(api.loadTimeoutMs)) {
                if (isInvalidData(url)) throw ErrorLoadingException()
                val fixedUrl = api.fixUrl(url)
                val lookingForHash = Pair(api.name, fixedUrl)
                // The whole page is even better
                val hashes = listOfNotNull(
                    lookingForHash, if (isQuick) Pair(api.name, fixedUrl + QUICK) else null
                )

                val cached = cache.withLock {
                    var found: LoadResponse? = null
                    for (item in cache) {
                        // 10 min save
                        if (item.hash in hashes && (unixTime - item.unixTime) < 60 * 10) {
                            found = item.response
                            break
                        }
                    }
                    found
                }

                if (cached != null) return@withTimeout cached
                StopWords.tell(api)
                KnownTitles.tell(api, url)
                api.load(fixedUrl)?.also { response ->
                    // Remove all blank tags as early as possible
                    response.tags = response.tags?.filter { it.isNotBlank() }
                    val add = SavedLoadResponse(unixTime, response, hashes.last())

                    if (!isAhead) response.recommendations?.takeIf { it.isNotEmpty() }?.let {
                        com.lagradost.cloudstream3.ui.result.RelatedPreview.start(it)
                    }
                    cache.withLock {
                        if (cache.size > CACHE_SIZE) {
                            cache[cacheIndex] = add // rolling cache
                            cacheIndex = (cacheIndex + 1) % CACHE_SIZE
                        } else {
                            cache.add(add)
                        }
                    }
                } ?: throw ErrorLoadingException()
            }
        } }.also { noteRefused(url, it, isAhead) }
    }

    suspend fun search(query: String, page: Int): Resource<SearchResponseList> {
        if (query.isEmpty())
            return Resource.Success(newSearchResponseList(emptyList()))

        return pluginCall {
            withTimeout(getTimeout(api.searchTimeoutMs)) {
                (api.search(query, page)
                    ?: throw ErrorLoadingException())
                //                .filter { typesActive.contains(it.type) }
            }
        }
    }

    suspend fun searchRecommendations(query: String, page: Int): Resource<SearchResponseList> {
        if (query.isEmpty())
            return Resource.Success(newSearchResponseList(emptyList()))
        return safeApiCall {
            withContext(com.lagradost.cloudstream3.utils.recommendationDispatcher) {
                withTimeout(minOf(getTimeout(api.searchTimeoutMs), 20_000L)) {
                    StopWords.tell(api)
                    api.search(query, page) ?: throw ErrorLoadingException()
                }
            }
        }
    }

    suspend fun quickSearch(query: String): Resource<SearchResponseList> {
        if (query.isEmpty())
            return Resource.Success(newSearchResponseList(emptyList()))

        return pluginCall {
            withTimeout(getTimeout(api.quickSearchTimeoutMs)) {
                newSearchResponseList(
                    api.quickSearch(query) ?: throw ErrorLoadingException(),
                    false
                )
            }
        }
    }

    suspend fun waitForHomeDelay() {
        val delta = api.sequentialMainPageScrollDelay + api.lastHomepageRequest - unixTimeMS
        if (delta < 0) return
        delay(delta)
    }

    suspend fun getMainPage(page: Int, nameIndex: Int? = null): Resource<List<HomePageResponse?>> {
        return pluginCall {
            withTimeout(getTimeout(api.getMainPageTimeoutMs)) {
                api.lastHomepageRequest = unixTimeMS

                nameIndex?.let { api.mainPage.getOrNull(it) }?.let { data ->
                    listOf(
                        api.getMainPage(
                            page,
                            MainPageRequest(data.name, data.data, data.horizontalImages)
                        )
                    )
                } ?: run {
                    if (api.sequentialMainPage) {
                        var first = true
                        api.mainPage.map { data ->
                            if (!first) // dont want to sleep on first request
                                delay(api.sequentialMainPageDelay)
                            first = false

                            api.getMainPage(
                                page,
                                MainPageRequest(data.name, data.data, data.horizontalImages)
                            )
                        }
                    } else {
                        with(CoroutineScope(coroutineContext)) {
                            api.mainPage.map { data ->
                                async {
                                    api.getMainPage(
                                        page,
                                        MainPageRequest(data.name, data.data, data.horizontalImages)
                                    )
                                }
                            }.map { it.await() }
                        }
                    }
                }
            }
        }
    }

    suspend fun extractorVerifierJob(extractorData: String?) {
        safeApiCall {
            api.extractorVerifierJob(extractorData)
        }
    }

    suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (isInvalidData(data)) return false // this makes providers cleaner
        return try {
            withTimeout(getTimeout(api.loadLinksTimeoutMs)) {
                api.loadLinks(data, isCasting, subtitleCallback, callback)
            }
        } catch (throwable: Throwable) {
            logError(throwable)
            return false
        }
    }
}
