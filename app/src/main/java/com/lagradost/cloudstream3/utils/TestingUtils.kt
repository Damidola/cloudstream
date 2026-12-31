package com.lagradost.cloudstream3.utils
import com.lagradost.cloudstream3.fixUrl

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.getStackTracePretty
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream4.state.Log
import com.lagradost.cloudstream4.state.LogItem
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random
import kotlinx.coroutines.withTimeoutOrNull

object TestingUtils {
    /** Our own plugins know these names and leave out what is not needed to see if they work: more
     * than a few videos, and those that are similar to the one that is opened */
    private const val FIRST_CARDS = "first-cards"
    private const val PLAIN_PAGE = "plain-page"

    open class TestResult(val success: Boolean) {
        companion object {
            val Pass = TestResult(true)
            val Fail = TestResult(false)
        }
    }

    data class Logger(
        var messageLog: PersistentList<LogItem> = persistentListOf<LogItem>()
    ) : Log {
        override fun log(item: LogItem) {
            messageLog = messageLog.adding(item)
        }
    }

    private fun fail(message: String): Nothing = throw AssertionError(message)
    private fun assertTrue(message: String, condition: Boolean) {
        if (!condition) fail(message)
    }

    private fun assertNotNull(message: String, value: Any?) {
        if (value == null) fail(message)
    }

    class TestResultList(val results: List<SearchResponse>) : TestResult(true)
    class TestResultLoad(val extractorData: String, val shouldLoadLinks: Boolean) : TestResult(true)

    /** What does not work, in the order it is tried */
    enum class Problem { HOME, SEARCH, PAGE, VIDEO, TIMEOUT, CLOSED }

    /** @param problem Also set if the videos play but something else does not work */
    class TestResultProvider(
        success: Boolean,
        val exception: Throwable?,
        val problem: Problem? = null,
        val seconds: Int = 0,
        val time: Long = System.currentTimeMillis()
    ) :
        TestResult(success)

    /** Longer than any of our plugins needs for a search */
    private const val SEARCH_TIMEOUT_MS = 20_000L
    private const val QUERIES = 4

    /** Nothing else is tried after this, a site that is closed would take forever */
    private const val SEARCH_TOTAL_MS = 25_000L

    private val word = Regex("\\p{L}{4,}")

    /** Uses the same feed categories, pages and video sources as the Shorts feed.
     * Dedicated Shorts plugins do not need a regular text search. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun testShorts(api: MainAPI, logger: Log): TestResultProvider {
        val tag = "Shorts"
        var error: Throwable? = null

        suspend fun <T> attempt(what: String, millis: Long = 15_000L, block: suspend () -> T): T? {
            return try {
                val value = withTimeoutOrNull(millis) { block() }
                if (value == null) logger.w(tag, what + " returned no result or timed out")
                value
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e
                logger.w(tag, what + " failed: " + e.javaClass.simpleName + ": " + (e.message ?: ""))
                null
            }
        }

        com.lagradost.cloudstream3.plugins.PluginExtras.useShortsGenres(
            api,
            com.lagradost.cloudstream3.ui.shorts.ShortsShared.genresFor(api.name, api)
                .filterNot { it.startsWith("tag:") }
        )
        logger.i(tag, "Testing the Shorts feed of " + api.name)

        val feeds = ArrayList<Pair<String, suspend () -> List<SearchResponse>>>()
        val sections = if (api.hasMainPage) api.mainPage.toList() else emptyList()
        for (section in sections.take(4)) {
            feeds += ("Feed " + section.name) to {
                withContext(CoroutineName(FIRST_CARDS)) {
                    api.getMainPage(1, MainPageRequest(section.name, section.data, section.horizontalImages))
                }?.items?.flatMap { it.list }.orEmpty()
            }
        }
        for (query in com.lagradost.cloudstream3.ui.shorts.ShortsWords.toCount(api.lang).take(3)) {
            feeds += ("Feed search " + query) to { api.search(query, 1)?.items.orEmpty() }
        }

        val seen = HashSet<String>()
        var hadFeed = false
        var hadPage = false
        val deadline = System.currentTimeMillis() + 75_000L
        for ((name, feed) in feeds) {
            if (System.currentTimeMillis() > deadline) break
            logger.i(tag, "Loading " + name)
            val cards = attempt(name) { feed() }.orEmpty()
                .filter { it.url.isNotBlank() && seen.add(it.url) }
            if (cards.isEmpty()) continue
            hadFeed = true

            for (card in cards.take(3)) {
                if (System.currentTimeMillis() > deadline) break
                val page = attempt("Opening " + card.url) {
                    withContext(CoroutineName(PLAIN_PAGE)) { api.load(api.fixUrl(card.url)) }
                } ?: continue
                val data = com.lagradost.cloudstream3.ui.shorts.ShortsViewModel.dataOf(page)
                if (data.isNullOrBlank()) {
                    logger.w(tag, "Shorts video has no playback data: " + card.url)
                    continue
                }
                hadPage = true
                val links = java.util.Collections.synchronizedList(
                    ArrayList<com.lagradost.cloudstream3.utils.ExtractorLink>()
                )
                attempt("Loading Shorts video links", 20_000L) {
                    // Some Shorts plugins deliver a usable link but return false;
                    // the feed itself uses the links that were delivered.
                    api.loadLinks(data, false, {}) { link -> links.add(link) }
                    true
                }
                val usable = synchronized(links) { links.toList() }.filter {
                    it.url.isNotBlank() &&
                        it !is com.lagradost.cloudstream3.utils.DrmExtractorLink &&
                        !com.lagradost.cloudstream3.ui.shorts.AdFilter.isAdLink(it.url)
                }
                for (link in usable.sortedBy { it.quality }.take(3)) {
                    val playable = attempt("Reading Shorts stream", 10_000L) {
                        kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
                            val source = com.lagradost.cloudstream3.ui.shorts.ShortsViewModel
                                .networkOf(api, link).createDataSource()
                            try {
                                source.open(
                                    androidx.media3.datasource.DataSpec(android.net.Uri.parse(link.url))
                                )
                                val buffer = ByteArray(512)
                                val count = source.read(buffer, 0, buffer.size)
                                if (count <= 0) throw java.io.IOException("Shorts stream is empty")
                                val start = String(buffer, 0, count, Charsets.UTF_8)
                                    .trimStart().lowercase()
                                val type = source.responseHeaders.entries
                                    .firstOrNull { it.key.equals("content-type", true) }
                                    ?.value?.firstOrNull().orEmpty().lowercase()
                                if (type.contains("text/html") || start.startsWith("<!doctype html") ||
                                    start.startsWith("<html")
                                ) throw java.io.IOException("Shorts stream returned an HTML page instead of video")
                                true
                            } finally {
                                runCatching { source.close() }
                            }
                        }
                    } == true
                    if (playable) {
                        logger.i(tag, "Shorts feed and video work: " + api.name + " (" + link.name + ")")
                        return TestResultProvider(true, null)
                    }
                }
                logger.w(tag, "No playable Shorts stream for " + card.url)
            }
        }
        val problem = when {
            hadPage -> Problem.VIDEO
            hadFeed -> Problem.PAGE
            System.currentTimeMillis() > deadline -> Problem.TIMEOUT
            else -> Problem.HOME
        }
        val message = when (problem) {
            Problem.VIDEO -> "Shorts feed loaded, but no Shorts video stream could be played"
            Problem.PAGE -> "Shorts feed loaded, but none of its video pages could be opened"
            Problem.TIMEOUT -> "Shorts test timed out"
            else -> "Shorts feed returned no videos"
        }
        logger.e(tag, message)
        return TestResultProvider(
            false,
            error?.let { Exception(message + ". " + it.javaClass.simpleName + ": " + (it.message ?: ""), it) }
                ?: Exception(message),
            problem
        )
    }

    /** Words that are really on the site. The first word of a title is often too short or a name. */
    fun queriesFrom(titles: List<String>, lang: String): List<String> =
        (titles.mapNotNull { title ->
            word.findAll(title).map { it.value.lowercase() }.maxByOrNull { it.length }
        }.distinct().take(2) +
                (if (lang == "ru") listOf("девушка", "дом") else listOf("girl", "over")))
            .distinct().take(QUERIES)

    @Throws(AssertionError::class, CancellationException::class)
    suspend fun testHomepage(
        api: MainAPI, logger: Log
    ): TestResult {
        val tag = "Homepage"
        if (api.hasMainPage) {
            try {
                logger.i(tag, "Loading the homepage")
                val f = api.mainPage.first()
                val homepage = withContext(CoroutineName(FIRST_CARDS)) {
                    api.getMainPage(1, MainPageRequest(f.name, f.data, f.horizontalImages))
                }
                when {
                    homepage == null -> {
                        logger.e(tag, "Provider ${api.name} did not correctly load homepage!")
                    }

                    homepage.items.isEmpty() -> {
                        logger.w(tag, "Provider ${api.name} does not contain any homepage rows!")
                    }

                    homepage.items.all { it.list.isEmpty() } -> {
                        logger.w(
                            tag,
                            "Provider ${api.name} does not have any items in a homepage row!"
                        )
                    }
                }
                val homePageList = homepage?.items?.flatMap { it.list } ?: emptyList()
                return TestResultList(homePageList)
            } catch (e: Throwable) {
                when (e) {
                    is NotImplementedError -> {
                        fail("Provider marked as hasMainPage, while in reality is has not been implemented")
                    }

                    is CancellationException -> {
                        throw e
                    }

                    else -> {
                        e.message?.let {
                            logger.w(
                                tag,
                                "Exception thrown when loading homepage: \"$it\""
                            )
                        }
                    }
                }
            }
        }
        return TestResult.Pass
    }

    @Throws(AssertionError::class, CancellationException::class)
    private suspend fun testSearch(
        api: MainAPI,
        testQueries: List<String>,
        logger: Log,
    ): TestResult {
        val started = System.currentTimeMillis()
        val searchResults = testQueries.firstNotNullOfOrNull { query ->
            if (System.currentTimeMillis() - started > SEARCH_TOTAL_MS) {
                return@firstNotNullOfOrNull null
            }
            try {
                logger.i("Search", "Searching for: $query")
                val found = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                    api.search(query, 1)?.items.orEmpty()
                }
                if (found == null) logger.i("Search", "No answer in time")
                found?.takeIf { it.isNotEmpty() }
            } catch (e: Throwable) {
                if (e is NotImplementedError) {
                    fail("Provider has not implemented search()")
                } else if (e is CancellationException) {
                    throw e
                }
                logError(e)
                logger.i("Search", "Failed: ${e.message ?: e}")
                null
            }
        }

        return if (searchResults.isNullOrEmpty()) {
            fail("Api ${api.name} did not return any search responses")
            TestResult.Fail // Should not be reached
        } else {
            TestResultList(searchResults)
        }
    }


    @Throws(AssertionError::class, CancellationException::class)
    private suspend fun testLoad(
        api: MainAPI,
        result: SearchResponse,
        logger: Log
    ): TestResult {
        val tag = "load"
        try {
            if (result.apiName != api.name) {
                logger.w(tag, "Wrong apiName on SearchResponse: ${api.name} != ${result.apiName}")
            }

            logger.i(tag, "Opening ${result.url}")
            val loadResponse = withContext(CoroutineName(PLAIN_PAGE)) { api.load(result.url) }

            if (loadResponse == null) {
                logger.e(tag, "Returned null loadResponse on ${result.url} on ${api.name}")
                return TestResult.Fail
            }

            if (loadResponse.apiName != api.name) {
                logger.w(
                    tag,
                    "Wrong apiName on LoadResponse: ${api.name} != ${loadResponse.apiName}"
                )
            }

            if (!api.supportedTypes.contains(loadResponse.type)) {
                logger.w(
                    tag,
                    "Api ${api.name} on load does not contain any of the supportedTypes: ${loadResponse.type}"
                )
            }

            val url = when (loadResponse) {
                is AnimeLoadResponse -> {
                    val gotNoEpisodes =
                        loadResponse.episodes.keys.isEmpty() || loadResponse.episodes.keys.any { loadResponse.episodes[it].isNullOrEmpty() }

                    if (gotNoEpisodes) {
                        logger.e(tag, "Api ${api.name} got no episodes on ${loadResponse.url}")
                        return TestResult.Fail
                    }

                    (loadResponse.episodes[loadResponse.episodes.keys.firstOrNull()])?.firstOrNull()?.data
                }

                is MovieLoadResponse -> {
                    val gotNoEpisodes = loadResponse.dataUrl.isBlank()
                    if (gotNoEpisodes) {
                        logger.e(tag, "Api ${api.name} got no movie on ${loadResponse.url}")
                        return TestResult.Fail
                    }

                    loadResponse.dataUrl
                }

                is TvSeriesLoadResponse -> {
                    val gotNoEpisodes = loadResponse.episodes.isEmpty()
                    if (gotNoEpisodes) {
                        logger.e(tag, "Api ${api.name} got no episodes on ${loadResponse.url}")
                        return TestResult.Fail
                    }
                    loadResponse.episodes.firstOrNull()?.data
                }

                is LiveStreamLoadResponse -> {
                    loadResponse.dataUrl
                }

                else -> {
                    logger.e(tag, "Unknown load response: ${loadResponse::class.qualifiedName}")
                    return TestResult.Fail
                }
            } ?: return TestResult.Fail

            return TestResultLoad(url, loadResponse.type != TvType.CustomMedia)

//            val loadTest = testLoadResponse(api, load, logger)
//            if (loadTest is TestResultLoad) {
//                testLinkLoading(api, loadTest.extractorData, logger).success
//            } else {
//                false
//            }
//            if (!validResults) {
//                logger("Api ${api.name} did not load on the first search results: ${smallSearchResults.map { it.name }}")
//            }

//            return TestResult(validResults)
        } catch (e: Throwable) {
            if (e is NotImplementedError) {
                fail("Provider has not implemented load()")
            }
            throw e
        }
    }

    @Throws(AssertionError::class, CancellationException::class)
    private suspend fun testLinkLoading(
        api: MainAPI,
        url: String?,
        logger: Log
    ): TestResult {
        val tag = "Link"
        assertNotNull("Api ${api.name} has invalid url on episode", url)
        if (url == null) return TestResult.Fail // Should never trigger

        var linksLoaded = 0
        try {
            logger.i(tag, "Looking for the video")
            val success = api.loadLinks(url, false, {}) { link ->
                logger.i(tag, "Video loaded: ${link.name}")
                assertTrue(
                    "Api ${api.name} returns link with invalid url ${link.url}",
                    link.url.length > 4
                )
                linksLoaded++
            }
            if (success) {
                logger.i(tag, "Links loaded: $linksLoaded")
                return TestResult(linksLoaded > 0)
            } else {
                fail("Api ${api.name} returns false on loadLinks() with $linksLoaded links loaded")
            }
        } catch (e: Throwable) {
            when (e) {
                is NotImplementedError -> {
                    fail("Provider has not implemented loadLinks()")
                }

                else -> {
                    logger.e(tag, "Failed link loading on ${api.name} using data: $url")
                    throw e
                }
            }
        }
        return TestResult.Pass
    }

    fun getDeferredProviderTests(
        scope: CoroutineScope,
        providers: Array<MainAPI>,
        callback: (MainAPI, TestResultProvider, Logger) -> Unit,
    ) {
        providers.forEach { api ->
            scope.launch {
                val logger = Logger()
                val result = runSingleProviderTest(api, logger)
                callback.invoke(api, result, logger)
            }
        }
    }

    suspend fun runSingleProviderTest(api: MainAPI, logger: Log): TestResultProvider {
        val tag = "Test"
        val started = System.currentTimeMillis()
        fun result(success: Boolean, problem: Problem?, exception: Throwable? = null) =
            TestResultProvider(
                success, exception, problem,
                ((System.currentTimeMillis() - started + 500) / 1000).toInt()
            )

        var problem: Problem? = null
        try {
            logger.i(tag, "Trying ${api.name}")

            if (com.lagradost.cloudstream3.plugins.PluginExtras.isShortsSource(api)) {
                val shorts = testShorts(api, logger)
                return result(shorts.success, shorts.problem, shorts.exception)
            }

            val homepage = try {
                (testHomepage(api, logger) as? TestResultList)?.results.orEmpty()
            } catch (e: AssertionError) {
                logger.w("Homepage", e.message ?: e.toString())
                emptyList()
            }
            if (api.hasMainPage && homepage.isEmpty()) problem = Problem.HOME

            var searchError: Throwable? = null
            val found = try {
                val queries = queriesFrom(homepage.shuffled(Random).map { it.name }, api.lang)
                (testSearch(api, queries, logger) as? TestResultList)?.results.orEmpty()
            } catch (e: AssertionError) {
                logger.w("Search", e.message ?: e.toString())
                searchError = e
                emptyList()
            }
            if (found.isEmpty()) {
                problem = Problem.SEARCH
                if (homepage.isEmpty()) return result(false, problem, searchError)
            }

            // One video may be deleted, so a few are tried
            var error: Throwable? = null
            var isPageOpen = false
            for (card in (found.take(3) + homepage.take(2)).distinctBy { it.url }) {
                try {
                    val page = testLoad(api, card, logger) as? TestResultLoad ?: continue
                    isPageOpen = true
                    if (!page.shouldLoadLinks ||
                        testLinkLoading(api, page.extractorData, logger).success
                    ) {
                        logger.i(tag, "Success ${api.name}")
                        return result(true, problem)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logger.i(tag, e.getStackTracePretty().trim())
                    error = e
                }
            }
            logger.e(tag, if (isPageOpen) "No video could be played" else "No page could be opened")
            return result(false, if (isPageOpen) Problem.VIDEO else Problem.PAGE, error)
        } catch (e: CancellationException) {
            logger.e(tag, "Testing of ${api.name} was cancelled")
            return result(false, Problem.TIMEOUT, e)
        } catch (e: Throwable) {
            logger.e(tag, e.getStackTracePretty().trim())
            return result(false, problem ?: Problem.HOME, e)
        }
    }
}
