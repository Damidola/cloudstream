package com.cloudextensions.sites

import com.cloudextensions.russian.ContentPolicy
import com.cloudextensions.russian.Metadata
import com.cloudextensions.russian.Network
import com.cloudextensions.russian.OfflineCatalogue
import com.cloudextensions.russian.PageRequest
import com.cloudextensions.russian.Playback
import com.cloudextensions.russian.RECOMMENDATION_LIMIT
import com.cloudextensions.russian.RequestLimits
import com.cloudextensions.russian.RussianProvider
import com.cloudextensions.russian.SearchIndex
import com.cloudextensions.russian.SearchIndexCache
import com.cloudextensions.russian.SearchListingEvidence
import com.cloudextensions.russian.Section
import com.cloudextensions.russian.SiteSpec
import com.cloudextensions.russian.VideoCard
import com.cloudextensions.russian.VideoDetail
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private const val FIRST_PAGE_REVIEW_TARGET = 12
private const val OFFLINE_PAGE_SIZE = 24
private const val RELATED_LIMIT = 4

private const val SEARCH_TIMEOUT_MS = 20_000L
private const val SEARCH_INDEX_TIMEOUT_MS = 11_000L
private const val SEARCH_INDEX_LIMIT = 100
private const val HOME_FIRST_PAGE_TIMEOUT_MS = 12_000L
private const val HOME_NEXT_PAGE_TIMEOUT_MS = 6_000L
private val searchFeed = Section("Подборка", "/videos/feed")
private const val NATIVE_RESULTS = ".search-result-native"
private val SITE_HOSTS = setOf("bdsm-porn.cc", "ru.bdsm-porn.cc", "www.bdsm-porn.cc")
private const val RENDERED_SEARCH_TIMEOUT_MS = 7_000L
private val SEARCH_VIDEO_PATH = Regex("""/video/[^/]+(?:/.*)?""")

class BdsmPornProvider :
    RussianProvider(
        SiteSpec(
            id = "BdsmPorn",
            title = "1. BDSM-Porn.cc",
            origin = "https://ru.bdsm-porn.cc",
            cards = ".video:has(> a[href*=/video/])",
            link = "a[href*=/video/]",
            titleSelector = "h3 .title",
            searchContainer = NATIVE_RESULTS,
            detailTitleSelector = ".video-header h1",
            titleLanguage = "ru",
            tagSelector = ".description .tags a[href], .description .tags-alt a[href]",
            related = ".video-page .videos-page",
            sections =
                listOf(
                    Section("Новинки", "/videos"),
                    Section("В тренде", "/videos/trending"),
                    Section("БДСМ", "/bdsm"),
                    Section("Порка", "/spanking"),
                    Section("Связывание", "/bondage"),
                    Section("Садомазо", "/sadomaso"),
                ),
            searchSections =
                listOf(
                    Section("Фистинг", "/fisting"),
                    Section("Групповое", "/group"),
                    Section("Секс-игрушки", "/sex-toys"),
                ),
        )
    ),
    OfflineCatalogue {
    override val firstPageReviewTarget = FIRST_PAGE_REVIEW_TARGET
    override val requiresListingReview = true

    private fun searchRoots(): List<String> {
        // Local fixture servers are used by the offline tests.
        val local = mainUrl.toHttpUrlOrNull()
        if (local?.host == "127.0.0.1") return listOf(mainUrl.trimEnd('/'))
        // The homepage may have moved to the other address of the site; search there first.
        val current = local?.takeIf { it.host in SITE_HOSTS }?.let { "https://" + it.host }
        return (listOfNotNull(current) + listOf(spec.origin, "https://bdsm-porn.cc")).distinct()
    }

    private fun searchRoot(): String = searchRoots().first()

    override suspend fun searchRequest(term: String): PageRequest {
        val root = searchRoot()
        return PageRequest(
            root + "/search?q=" + URLEncoder.encode(term, "UTF-8"),
            headers = Network.headers(root + "/"),
        )
    }

    private val categories by lazy {
        val rows = JSONArray(BdsmOfflineData.categories)
        (0 until rows.length()).associate {
            val row = rows.getJSONArray(it)
            row.getString(0) to row.getString(1)
        }
    }
    private val offlineListings by lazy { JSONObject(BdsmOfflineData.listings) }
    private val offlineVideoRecords by lazy { JSONArray(BdsmOfflineData.videos) }
    private val homeSections = spec.sections + searchFeed
    private val archivedHomeSections = ConcurrentHashMap.newKeySet<String>()
    override val mainPage =
        homeSections.map { MainPageData(it.name, it.path) } +
            MainPageData("Все категории", "/categories")

    private fun categoryAddress(path: String) =
        mainUrl
            .toHttpUrl()
            .newBuilder()
            .encodedPath("/categories")
            .addQueryParameter("offline", path)
            .build()
            .toString()

    private fun categoryPath(url: String): String? =
        url.toHttpUrlOrNull()?.let { address ->
            if (address.host != mainUrl.toHttpUrl().host || address.encodedPath != "/categories")
                null
            else address.queryParameter("offline")?.takeIf(categories::containsKey)
        }

    override fun isOfflineCategory(url: String): Boolean = categoryPath(url) != null

    private fun categoryCard(path: String) =
        newMovieSearchResponse(categories.getValue(path), categoryAddress(path), TvType.NSFW)

    private fun offlineVideos(path: String): List<SearchResponse> {
        val rows = offlineListings.optJSONArray(path) ?: return emptyList()
        return (0 until rows.length()).mapNotNull {
            val row = offlineVideoRecords.getJSONArray(rows.getInt(it))
            val title = row.getString(1)
            val labels = row.getJSONArray(2)
            val tags = (0 until labels.length()).map(labels::getString)
            if (
                !ContentPolicy.accepts(
                    title,
                    tags + listOfNotNull(categories[path]),
                    source = spec.id,
                )
            )
                null
            else newMovieSearchResponse(title, mainUrl + row.getString(0), TvType.NSFW)
        }
    }

    override suspend fun savedVideo(url: String): LoadResponse? {
        val index =
            (0 until offlineVideoRecords.length()).firstOrNull {
                mainUrl + offlineVideoRecords.getJSONArray(it).getString(0) == url
            } ?: return null
        val row = offlineVideoRecords.getJSONArray(index)
        val title = row.getString(1)
        val labels = row.getJSONArray(2)
        val tags = (0 until labels.length()).map(labels::getString)
        if (!ContentPolicy.accepts(title, tags, source = spec.id)) return null
        val related =
            offlineListings
                .keys()
                .asSequence()
                .filter { path ->
                    val ids = offlineListings.getJSONArray(path)
                    (0 until ids.length()).any { ids.getInt(it) == index }
                }
                .flatMap { offlineVideos(it).asSequence() }
                .filter { it.url != url }
                .distinctBy { Metadata.catalogueKey(spec.id, it.url) }
                .take(com.cloudextensions.russian.PlainPage.catalogueLimit())
                .toList()
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.tags = tags
            plot =
                "Карточка из сохранённого каталога. Сайт ограничил доступ, воспроизведение не подтверждено."
            recommendations = related
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page < 1) return newHomePageResponse(emptyList(), false)
        if (request.data == "/categories") {
            if (page != 1) return newHomePageResponse(emptyList(), false)
            val items = categories.keys.map(::categoryCard)
            return newHomePageResponse(request.name, items, hasNext = false)
        }
        val section = request.data
        if (homeSections.any { it.path == section }) {
            if (page == 1) {
                val live =
                    RequestLimits.optional(HOME_FIRST_PAGE_TIMEOUT_MS) {
                        super.getMainPage(page, request)
                    }
                if (live != null && live.items.any { it.list.isNotEmpty() }) {
                    archivedHomeSections.remove(section)
                    return live
                }
                archivedHomeSections.add(section)
            } else if (section !in archivedHomeSections) {
                return RequestLimits.required("Главная", HOME_NEXT_PAGE_TIMEOUT_MS) {
                    super.getMainPage(page, request)
                }
            }
        }
        val path = categoryPath(section) ?: section
        val all = offlineVideos(path)
        if (all.isEmpty() && page == 1 && path in categories) {
            return newHomePageResponse(request.name, listOf(categoryCard(path)), hasNext = false)
        }
        val offset = (page - 1L) * OFFLINE_PAGE_SIZE
        if (offset >= all.size) return newHomePageResponse(emptyList(), false)
        return newHomePageResponse(
            request.name,
            all.drop(offset.toInt()).take(OFFLINE_PAGE_SIZE),
            hasNext = offset + 24 < all.size,
        )
    }

    override suspend fun load(url: String): LoadResponse {
        val path = categoryPath(url) ?: return super.load(url)
        val items = offlineVideos(path)
        return newMovieLoadResponse(categories.getValue(path), url, TvType.NSFW, url) {
            plot =
                if (items.isEmpty()) "В сохранённой категории нет доступных карточек."
                else "Сохранённые карточки категории доступны в разделе «Похожие»."
            recommendations = items
        }
    }

    private val searchIndexCache = SearchIndexCache<List<SearchIndex.Entry>>()
    private class SeenVideo(val path: String, val poster: String?)
    private val seenVideos: MutableMap<String, SeenVideo> =
        java.util.Collections.synchronizedMap(com.cloudextensions.russian.BoundedMap(500))

    private fun rememberSeenVideos(document: Document) {
        for (card in document.select(".video > a[href*=/video/]")) {
            val url = card.absUrl("href").toHttpUrlOrNull() ?: continue
            if (
                url.host !in
                    setOf(
                        document.baseUri().toHttpUrlOrNull()?.host,
                        "bdsm-porn.cc",
                        "ru.bdsm-porn.cc",
                    )
            )
                continue
            val slug = url.pathSegments.getOrNull(1) ?: continue
            val id =
                Regex("""^([0-9]+)(?:-|$)""").find(slug)?.groupValues?.get(1)
                    ?: Regex("""-([0-9]+)$""").find(slug)?.groupValues?.get(1)
                    ?: continue
            val poster = Metadata.poster(card, document.baseUri())
            if (poster != null || seenVideos[id] == null)
                seenVideos[id] = SeenVideo(url.encodedPath, poster)
        }
    }

    private val offlinePathsById by lazy {
        val paths = HashMap<String, String>()
        val ambiguous = HashSet<String>()
        for (i in 0 until offlineVideoRecords.length()) {
            val path = offlineVideoRecords.getJSONArray(i).getString(0)
            val slug = path.removePrefix("/video/").trim('/')
            val id =
                Regex("""^([0-9]+)(?:-|$)""").find(slug)?.groupValues?.get(1)
                    ?: Regex("""-([0-9]+)$""").find(slug)?.groupValues?.get(1)
                    ?: continue
            val previous = paths.put(id, path)
            if (previous != null && previous != path) ambiguous += id
        }
        ambiguous.forEach { paths.remove(it) }
        paths
    }

    private class LiveSearch(val cards: List<VideoCard>, val problem: String?)

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val term = query.trim()
        if (page != 1 || term.isEmpty()) return newSearchResponseList(emptyList(), false)
        val problems = mutableListOf<String>()
        var cards: List<VideoCard> = emptyList()
        try {
            cards =
                RequestLimits.required("Поиск", SEARCH_TIMEOUT_MS) {
                    for (root in searchRoots()) {
                        val live =
                            try {
                                Network.onSearchHost(root) { liveSearch(term, root) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                LiveSearch(emptyList(), e.message ?: e.javaClass.simpleName)
                            }
                        if (live.cards.isNotEmpty()) return@required live.cards
                        live.problem?.let { problems += root.toHttpUrl().host + ": " + it }
                    }
                    emptyList()
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problems += e.message ?: "поиск не ответил вовремя"
        }
        if (cards.isEmpty()) {
            // Last resort: the bundled catalogue, so a failed live search still shows something.
            cards = offlineSearch(term)
            if (cards.isEmpty() && problems.isNotEmpty())
                throw ErrorLoadingException(
                    "BDSM-Porn.cc: поиск не удался (" + problems.distinct().joinToString("; ") + ")"
                )
        }
        return newSearchResponseList(cards.map(::response), false)
    }

    /** Server-rendered results, then the rendered page, then the site index, then plain HTML. */
    private suspend fun liveSearch(term: String, root: String): LiveSearch {
        val route =
            PageRequest(
                root + "/search?q=" + URLEncoder.encode(term, "UTF-8"),
                headers = Network.headers(root + "/"),
            )
        var shell: Document? = null
        var problem: String? = null
        try {
            val document = page(route.copy(allowNotFound = true))
            checkSearchAccess(document)
            val actual = document.baseUri().toHttpUrlOrNull()
            if (actual == null || actual.host !in SITE_HOSTS + root.toHttpUrl().host)
                throw ErrorLoadingException("поиск перенаправлен на другой сайт")
            shell = document
            if (document.attr("data-response-code") !in setOf("404", "410")) {
                val native = nativeSearchCards(document, route)
                if (native.isNotEmpty()) return LiveSearch(native.map { onSearchRoot(it, root) }, null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = if (SearchIndex.isAccessError(e)) "Cloudflare HTTP 403" else e.message
        }

        // The results may be drawn by the page scripts; the standard CloudStream WebView runs them.
        if (shell != null && root.toHttpUrl().host != "127.0.0.1") {
            val rendered = renderedSearch(route)
            if (rendered != null) {
                val native = nativeSearchCards(rendered, route)
                val cards = native.ifEmpty { readSearch(route, rendered).cards }
                if (cards.isNotEmpty()) return LiveSearch(cards.map { onSearchRoot(it, root) }, null)
            }
        }

        // If the initial response is only a JavaScript shell, read the site index.
        val indexed =
            try {
                withTimeoutOrNull(SEARCH_INDEX_TIMEOUT_MS) { indexSearch(term, root, route, shell) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (problem == null)
                    problem = if (SearchIndex.isAccessError(e)) "Cloudflare HTTP 403" else e.message
                null
            }
        if (!indexed.isNullOrEmpty()) return LiveSearch(indexed, null)

        if (shell != null) {
            try {
                val fallback = readSearch(route, shell).cards.map { onSearchRoot(it, root) }
                if (fallback.isNotEmpty()) return LiveSearch(fallback, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (problem == null)
                    problem = if (SearchIndex.isAccessError(e)) "Cloudflare HTTP 403" else e.message
            }
        }
        // A page that loaded without results is an empty answer, not a failure.
        val blocked = problem?.contains("Cloudflare") == true
        return LiveSearch(emptyList(), if (shell != null && !blocked) null else problem)
    }

    private suspend fun indexSearch(
        term: String,
        root: String,
        route: PageRequest,
        shell: Document?,
    ): List<VideoCard> {
        val entries =
            searchIndexCache.get(root) {
                shell?.let { checkSearchAccess(it) }
                val script =
                    SearchIndex.scriptUrl(shell, root, flexible = true)
                        ?: throw ErrorLoadingException("поисковый индекс не найден")
                val (response, text) =
                    Network.searchText(
                        PageRequest(
                            script,
                            headers =
                                Network.headers(route.url) +
                                    ("Accept-Language" to Network.RUSSIAN_LANGUAGE),
                        ),
                        route.url,
                    )
                if (response.attr("data-response-code") == "403") throw SearchIndex.accessError()
                val actual = response.baseUri().toHttpUrlOrNull()
                if (actual == null || actual.host !in SITE_HOSTS + root.toHttpUrl().host)
                    throw ErrorLoadingException("поиск перенаправлен на другой сайт")
                val code = response.attr("data-response-code").toIntOrNull()
                if (code == null || code !in 200..299) {
                    SearchIndex.checkText(text)
                    throw ErrorLoadingException("не удалось прочитать поисковый индекс")
                }
                withContext(com.cloudextensions.russian.Work.dispatcher) {
                    val parsed =
                        SearchIndex.parse(text, flexible = true)?.let {
                            SearchIndex.entries(it, root)
                        }
                    if (parsed == null) {
                        SearchIndex.checkText(text)
                        throw ErrorLoadingException("не удалось прочитать поисковый индекс")
                    }
                    parsed
                }
            }
        return withContext(com.cloudextensions.russian.Work.dispatcher) {
            val matches = SearchIndex.matcher(term)
            val found = LinkedHashMap<String, VideoCard>()
            for (entry in entries) {
                if (!matches(entry.title) && !(entry.extra.isNotBlank() && matches(entry.extra)))
                    continue
                val seen = seenVideos[entry.id]
                val known = seen?.path ?: offlinePathsById[entry.id]
                val entryUrl = entry.url.toHttpUrl()
                val url =
                    if (known != null && entryUrl.encodedPath == "/video/" + entry.id) root + known
                    else entry.url
                val poster = entry.poster ?: seen?.poster ?: Metadata.savedPoster(url)
                val title =
                    Metadata.title(url, listOf(entry.title), language = spec.titleLanguage)
                        .ifBlank { entry.title }
                val key = searchKey(url)
                if (key !in found) found[key] = VideoCard(title, url, poster, "", emptyList())
                if (found.size >= SEARCH_INDEX_LIMIT) break
            }
            found.values.toList()
        }
    }

    private suspend fun renderedSearch(route: PageRequest): Document? {
        val html = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val script =
            "(function(){try{var n=document.querySelectorAll('.search-result-native a[href*=\"/video/\"]');" +
                "if(!n.length)return '';return document.documentElement.outerHTML;}catch(e){return '';}})()"
        return try {
            withTimeoutOrNull(RENDERED_SEARCH_TIMEOUT_MS) {
                val resolver =
                    WebViewResolver(
                        interceptUrl = Regex(".^"),
                        additionalUrls = listOf(Regex(".")),
                        userAgent = null,
                        useOkhttp = false,
                        script = script,
                        scriptCallback = { payload ->
                            val text =
                                runCatching {
                                        org.json.JSONTokener(payload).nextValue() as? String
                                    }
                                    .getOrNull()
                            if (!text.isNullOrBlank() && text.contains("/video/")) html.set(text)
                        },
                        timeout = RENDERED_SEARCH_TIMEOUT_MS,
                    )
                // The page is left open until results appear or the short timeout ends.
                val waiter =
                    async {
                        while (html.get() == null) kotlinx.coroutines.delay(150)
                    }
                try {
                    resolver.resolveUsingWebView(route.url, referer = route.url.substringBefore("/search")) {
                        html.get() != null
                    }
                } finally {
                    waiter.cancel()
                }
                html.get()?.let { Jsoup.parse(it, route.url) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }

    private fun offlineSearch(term: String): List<VideoCard> {
        val matches = SearchIndex.matcher(term)
        val found = mutableListOf<VideoCard>()
        for (i in 0 until offlineVideoRecords.length()) {
            val row = offlineVideoRecords.getJSONArray(i)
            val title = row.getString(1)
            val labels = row.getJSONArray(2)
            val tags = (0 until labels.length()).joinToString(" ", transform = labels::getString)
            val slug = row.getString(0).substringAfter("/video/").replace('-', ' ')
            if (matches(title) || matches(tags) || matches(slug))
                found += VideoCard(title, mainUrl.trimEnd('/') + row.getString(0), null, "", emptyList())
            if (found.size >= SEARCH_INDEX_LIMIT) break
        }
        return found
    }

    private fun onSearchRoot(card: VideoCard, root: String): VideoCard {
        val url = card.url.toHttpUrlOrNull() ?: return card
        val base = root.toHttpUrl()
        if (
            base.host == "ru.bdsm-porn.cc" &&
                url.host in setOf("bdsm-porn.cc", "www.bdsm-porn.cc")
        )
            return card.copy(
                url =
                    base
                        .newBuilder()
                        .encodedPath(url.encodedPath)
                        .encodedQuery(url.encodedQuery)
                        .build()
                        .toString()
            )
        return card
    }

    /** All native results are shown, regardless of whether the title repeats the query. */
    private fun nativeSearchCards(document: Document, route: PageRequest): List<VideoCard> {
        val hosts = setOf(route.url.toHttpUrl().host, "bdsm-porn.cc", "ru.bdsm-porn.cc")
        val normalized = Document.createShell(document.baseUri())
        for (container in document.select(NATIVE_RESULTS)) {
            if (container.hasAttr("data-inferred-search-grid")) continue
            for (card in container.select(".video")) {
                val link =
                    card.select("a[href*=/video/]").firstOrNull {
                        searchVideoUrl(it, hosts) != null
                    } ?: continue
                val url = searchVideoUrl(link, hosts) ?: continue
                val image =
                    link.selectFirst("img.image")
                        ?: card.selectFirst("img.image")
                        ?: card.selectFirst("img")
                val heading = card.selectFirst(".title")
                val title =
                    listOf(
                            heading?.attr("title").orEmpty(),
                            image?.attr("alt").orEmpty(),
                            heading?.text().orEmpty(),
                            link.attr("alt"),
                            link.attr("title"),
                        )
                        .map(Metadata::clean)
                        .firstOrNull(String::isNotBlank)
                        ?: continue
                val poster =
                    image?.let { Metadata.poster(it, document.baseUri()) }
                        ?: listingPoster(card, document.baseUri())
                val duration =
                    (card.selectFirst(".column-time span") ?: card.selectFirst(".column-time"))
                        ?.text()
                        ?.trim()
                        .orEmpty()
                val wrapper = normalized.body().appendElement("div").addClass("video")
                val anchor = wrapper.appendElement("a").attr("href", url.toString())
                anchor.attr("data-full-title", title)
                anchor.appendElement("h3").appendElement("span").addClass("title").text(title)
                if (poster != null) anchor.appendElement("img").attr("src", poster)
                if (duration.isNotEmpty()) wrapper.appendElement("span").addClass("duration").text(duration)
                for (tag in (listOf(card) + card.select("[rel=tag], [data-tag], [data-orientation]"))) {
                    if (tag.hasAttr("data-tag"))
                        wrapper.appendElement("span").attr("data-tag", tag.attr("data-tag"))
                    if (tag.attr("rel") == "tag")
                        wrapper.appendElement("span").attr("rel", "tag").text(tag.text())
                    if (tag.hasAttr("data-orientation"))
                        wrapper
                            .appendElement("span")
                            .attr("data-orientation", tag.attr("data-orientation"))
                }
            }
        }
        return Metadata.cards(normalized, spec, applyContentFilter = false).distinctBy { searchKey(it.url) }
    }

    private class SearchCards(val cards: List<VideoCard>, val retryOnHomepageHost: Boolean = false)

    private suspend fun readSearch(
        route: PageRequest,
        fetched: Document? = null,
    ): SearchCards {
        val document =
            try {
                fetched ?: page(route.copy(allowNotFound = true))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (SearchIndex.isAccessError(e)) throw SearchIndex.accessError(e)
                throw e
            }
        checkSearchAccess(document)
        if (document.attr("data-response-code") in setOf("404", "410"))
            return SearchCards(emptyList(), retryOnHomepageHost = true)

        val hosts = setOf(route.url.toHttpUrl().host, "bdsm-porn.cc", "ru.bdsm-porn.cc")
        val actual = document.baseUri().toHttpUrlOrNull()
        if (actual == null || actual.host !in hosts)
            throw ErrorLoadingException("BDSM-Porn.cc: поиск перенаправлен на другой сайт")

        val groups = LinkedHashMap<String, MutableList<Element>>()
        for (link in document.select("a[href]")) {
            val url = searchVideoUrl(link, hosts) ?: continue
            groups.getOrPut(searchKey(url.toString())) { mutableListOf() }.add(link)
        }
        val generic by lazy {
            genericSearchCards(document, groups, hosts).associateBy { searchKey(it.url) }
        }

        fun parse(scope: Element): List<VideoCard> {
            val found = LinkedHashMap<String, VideoCard>()
            for (card in Metadata.cards(scope, spec, applyContentFilter = false)) {
                val key = searchKey(card.url)
                if (key !in found) found[key] = card
            }
            // Add video links in the same block that use a different card markup.
            for (link in scope.select("a[href]")) {
                val url = searchVideoUrl(link, hosts) ?: continue
                val key = searchKey(url.toString())
                if (key !in found) generic[key]?.let { found[key] = it }
            }
            val ordered = mutableListOf<VideoCard>()
            for (key in groups.keys) found.remove(key)?.let(ordered::add)
            ordered.addAll(found.values)
            return ordered
        }

        fun containsVideos(scope: Element): Boolean =
            scope.select("a[href]").any { searchVideoUrl(it, hosts) != null }

        val native =
            document.select(NATIVE_RESULTS).firstOrNull {
                !it.hasAttr("data-inferred-search-grid") && containsVideos(it)
            }
        val grid =
            native
                ?: SearchListingEvidence.bdsmPornSearchGrid(document)?.takeIf(::containsVideos)
        val cards =
            when {
                grid != null && Metadata.cards(grid, spec, applyContentFilter = false).isNotEmpty() -> parse(grid)
                Metadata.cards(document, spec, applyContentFilter = false).isNotEmpty() ->
                    // Same card selector and parser as the homepage and category pages.
                    parse(document)
                else -> grid?.let { parse(it) }.orEmpty().ifEmpty { generic.values.toList() }
            }
        val confirmedEmpty =
            document.select(".no-results, .search-empty, .not-found").any { !it.hasAttr("hidden") }
        return SearchCards(
            cards.distinctBy { searchKey(it.url) },
            retryOnHomepageHost = groups.isEmpty() && !confirmedEmpty,
        )
    }

    private fun searchKey(url: String): String =
        url.toHttpUrlOrNull()?.encodedPath?.trimEnd('/') ?: url

    private fun searchVideoUrl(link: Element, hosts: Set<String>): HttpUrl? {
        if (link.attr("href").isBlank()) return null
        val url = link.absUrl("href").toHttpUrlOrNull() ?: return null
        return url.takeIf { it.host in hosts && SEARCH_VIDEO_PATH.matches(it.encodedPath) }
    }

    private fun genericSearchCards(
        document: Document,
        groups: Map<String, List<Element>>,
        hosts: Set<String>,
    ): List<VideoCard> {
        val normalized = Document.createShell(document.baseUri())
        for (links in groups.values) {
            val first = links.first()
            val url = searchVideoUrl(first, hosts) ?: continue
            var card: Element = first
            val video = first.closest(".video") ?: first.closest("article, li")
            if (video != null) {
                val keys =
                    video
                        .select("a[href]")
                        .mapNotNull { searchVideoUrl(it, hosts) }
                        .map { searchKey(it.toString()) }
                        .distinct()
                if (keys.size == 1) card = video
            } else {
                val parent = first.parent()
                if (
                    parent != null &&
                        parent.tagName() !in setOf("body", "html", "main") &&
                        parent.select("a[href]").mapNotNull { searchVideoUrl(it, hosts) }
                            .map { searchKey(it.toString()) }.distinct().size == 1 &&
                        parent.selectFirst("h2, h3, h4, .title") != null
                )
                    card = parent
            }
            val containers = (links + card).distinct()
            val images = containers.flatMap { it.select("img") }.distinct()
            val heading = card.selectFirst("h3 .title, h2, h3, h4, .title")?.text().orEmpty()
            val candidates =
                links.map { it.attr("data-full-title") } +
                    listOf(card.attr("data-full-title"), heading) +
                    links.flatMap { listOf(it.attr("title"), it.attr("aria-label")) } +
                    images.flatMap { listOf(it.attr("alt"), it.attr("title")) } +
                    links.map { link ->
                        val text = link.text().trim()
                        if (text.matches(Regex("""(?:[0-9]+:)?[0-9]{1,2}:[0-9]{2}"""))) "" else text
                    }
            val slug =
                try {
                    java.net.URLDecoder.decode(
                        url.encodedPath.removePrefix("/video/").trim('/').replace("+", "%2B"),
                        "UTF-8",
                    )
                } catch (_: IllegalArgumentException) {
                    url.encodedPath.removePrefix("/video/")
                }
                    .replace('-', ' ')
                    .replace('_', ' ')
                    .trim()
            val title =
                candidates.map(Metadata::clean).firstOrNull { Metadata.sourceValue(it) }
                    ?: slug.ifBlank { url.encodedPath }
            val preferredTitle =
                Metadata.title(url.toString(), listOf(title), language = spec.titleLanguage)
                    .ifBlank { title }
            val poster =
                images.firstNotNullOfOrNull { image ->
                    listOf("data-src", "data-original", "data-lazy-src", "src")
                        .firstNotNullOfOrNull {
                            Metadata.imageUrl(document.baseUri(), image.attr(it))
                        }
                }
                    ?: containers.firstNotNullOfOrNull { listingPoster(it, document.baseUri()) }

            val wrapper = normalized.body().appendElement("div").addClass("video")
            val anchor = wrapper.appendElement("a").attr("href", url.toString())
            anchor.appendElement("h3").appendElement("span").addClass("title").text(preferredTitle)
            anchor.attr("title", preferredTitle)
            if (poster != null) anchor.appendElement("img").attr("src", poster)
            for (container in containers) {
                val tagged = listOf(container) + container.select("[rel=tag], [data-tag], [data-orientation]")
                for (tag in tagged) {
                    if (tag.hasAttr("data-tag"))
                        wrapper.appendElement("span").attr("data-tag", tag.attr("data-tag"))
                    if (tag.attr("rel") == "tag")
                        wrapper.appendElement("span").attr("rel", "tag").text(tag.text())
                    if (tag.hasAttr("data-orientation"))
                        wrapper
                            .appendElement("span")
                            .attr("data-orientation", tag.attr("data-orientation"))
                }
            }
        }
        return Metadata.cards(normalized, spec, applyContentFilter = false)
    }

    private fun checkSearchAccess(document: Document) = SearchIndex.checkDocument(document)

    private fun listingPoster(card: Element, base: String): String? {
        Metadata.poster(card, base)?.let {
            return it
        }
        val labels = "[data-poster], [data-thumbnail], [data-thumb]"
        return (sequenceOf(card) + card.select(labels).asSequence()).firstNotNullOfOrNull { element
            ->
            listOf("data-poster", "data-thumbnail", "data-thumb").firstNotNullOfOrNull {
                Metadata.imageUrl(base, element.attr(it))
            }
        }
    }

    override suspend fun page(request: PageRequest): Document {
        val localized =
            request.copy(
                headers = request.headers + ("Accept-Language" to Network.RUSSIAN_LANGUAGE)
            )
        val document = super.page(localized)
        val requested = request.url.toHttpUrl()
        val isSearch = requested.encodedPath.trimEnd('/') == "/search"
        return document.clone().apply {
            if (isSearch) {
                // The search shell includes a hidden empty-state message before JS finishes.
                select(".search-page .no-results")
                    .filter { marker ->
                        marker.hasAttr("hidden") ||
                            marker.attr("style").split(';').any { declaration ->
                                declaration
                                    .substringBefore(':')
                                    .trim()
                                    .equals("display", ignoreCase = true) &&
                                    declaration
                                        .substringAfter(':')
                                        .trim()
                                        .equals("none", ignoreCase = true)
                            }
                    }
                    .forEach { it.remove() }
                if (isSearchResult(this, request) && selectFirst(NATIVE_RESULTS) == null) {
                    (SearchListingEvidence.bdsmPornSearchGrid(this) ?: searchGridFallback(this))
                        ?.addClass(NATIVE_RESULTS.removePrefix("."))
                        ?.attr("data-inferred-search-grid", "true")
                }
            }
            selectFirst(".video-header h1")?.children()?.remove()
            val publishers = setOf(requested.host, "bdsm-porn.cc", "ru.bdsm-porn.cc")
            select(".video a[href*=/video/]").forEach { link ->
                val target = link.absUrl("href").toHttpUrlOrNull()
                if (
                    target == null ||
                        target.host !in publishers ||
                        !target.encodedPath.startsWith("/video/")
                )
                    link.removeAttr("href")
            }
            for (card in select(spec.cards)) {
                if (Metadata.poster(card, baseUri()) != null) continue
                val poster = listingPoster(card, baseUri()) ?: continue
                card.selectFirst(spec.link)?.appendElement("img")?.attr("src", poster)
            }
            nextPage(this)?.let { (anchor, next) ->
                anchor.attr("rel", "next").attr("href", next.toString())
            }
            rememberSeenVideos(this)
        }
    }

    /**
     * When the result grid is laid out differently, the block of the search page that holds the
     * video cards, without recommendations, trends and other side lists.
     */
    private fun searchGridFallback(document: Document): Element? {
        val scope = document.selectFirst(".search-page") ?: document.selectFirst("main") ?: return null
        val side =
            ".related, .recommendations, .trending, .popular, .suggestions, #feed, #related, " +
                "#trending, #popular, aside, header, footer, nav"
        val links =
            scope.select("a[href*=/video/]").filter { link ->
                link.closest(side) == null && link.closest(NATIVE_RESULTS) == null
            }
        if (links.isEmpty()) return null
        val parents = links.mapNotNull { it.closest(".video")?.parent() ?: it.parent() }
        val grid = parents.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: return null
        // Use the outermost block that still holds most of the cards and none of the side lists.
        var best = grid
        var parent = grid.parent()
        while (parent != null && parent != scope.parent() && parent.select("a[href*=/video/]").size == grid.select("a[href*=/video/]").size + parent.select(side).select("a[href*=/video/]").size) {
            best = parent
            parent = parent.parent()
        }
        return best.takeIf { it.select("a[href*=/video/]").isNotEmpty() }
    }

    override fun isSearchResult(document: Document, route: PageRequest): Boolean {
        val requested = route.url.toHttpUrl()
        if (requested.encodedPath.trimEnd('/') != "/search") return true
        val actual = document.baseUri().toHttpUrlOrNull() ?: return false
        return actual.host in setOf(requested.host, "bdsm-porn.cc", "ru.bdsm-porn.cc") &&
            actual.encodedPath.trimEnd('/') == "/search" &&
            (actual.queryParameter("q") == null ||
                actual.queryParameter("q").equals(requested.queryParameter("q"), ignoreCase = true))
    }

    override fun nextSearchPage(
        document: Document,
        results: Element,
        route: PageRequest,
    ): PageRequest? = null

    private fun nextPage(document: Document): Pair<Element, HttpUrl>? {
        val address = document.baseUri().toHttpUrl()
        val current = address.queryParameter("page")?.toIntOrNull() ?: 1
        val query = address.queryParameter("q")
        return document
            .select("a.pagenav[href], a[rel=next][href], link[rel=next][href]")
            .firstNotNullOfOrNull { anchor ->
                val next =
                    anchor.absUrl("href").toHttpUrlOrNull() ?: return@firstNotNullOfOrNull null
                if (
                    next.host != address.host ||
                        next.encodedPath.trimEnd('/') != address.encodedPath.trimEnd('/') ||
                        next.queryParameter("page")?.toIntOrNull() != current + 1
                )
                    return@firstNotNullOfOrNull null
                val outgoingQuery = next.queryParameter("q")
                if (outgoingQuery != null && outgoingQuery != query)
                    return@firstNotNullOfOrNull null
                val resolved =
                    if (query != null && outgoingQuery == null) {
                        next.newBuilder().addQueryParameter("q", query).build()
                    } else next
                anchor to resolved
            }
    }

    override fun readMetadata(document: Document): VideoDetail {
        val detail = super.readMetadata(document)
        val description =
            document.selectFirst("meta[property=og:description]")?.attr("content").orEmpty()
        val summary =
            description.takeUnless { it.startsWith("Сочное видео с тегами", ignoreCase = true) }
        val player = document.selectFirst("video#player")
        val poster = player?.let { Metadata.poster(it, document.baseUri()) }
        return detail.copy(
            poster = poster ?: detail.poster,
            description = detail.description.ifBlank { Metadata.description(summary, detail.title) },
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean = coroutineScope {
        if (isOfflineCategory(data)) return@coroutineScope false
        val document = page(PageRequest(data))
        val referer = document.baseUri()
        val pageHost = referer.toHttpUrl().host
        val publisherHosts = setOf(pageHost, "bdsm-porn.cc", "ru.bdsm-porn.cc")
        val sources =
            document
                .select("video#player, video#player source")
                .asSequence()
                .flatMap { node ->
                    val type = node.attr("type").ifBlank { node.attr("data-type") }
                    sequenceOf("src", "data-src").mapNotNull { attribute ->
                        val source =
                            node.absUrl(attribute).toHttpUrlOrNull() ?: return@mapNotNull null
                        val mediaPath =
                            source.encodedPath.endsWith(".mp4", true) ||
                                source.encodedPath.endsWith(".m3u8", true)
                        val mediaType =
                            type.startsWith("video/", true) || type.contains("mpegurl", true)
                        val supported =
                            if (source.host in publisherHosts) {
                                mediaPath || mediaType || source.encodedPath.startsWith("/link_cs/")
                            } else source.isHttps && (mediaPath || mediaType)
                        if (supported) source.toString() to type else null
                    }
                }
                .distinctBy { it.first }
                .take(RELATED_LIMIT)
                .toList()

        val links =
            sources
                .map { (url, type) ->
                    async {
                        val link =
                            newExtractorLink(name, name, url, Playback.streamType(url, type)) {
                                this.referer = referer
                                headers =
                                    Network.headers(referer) +
                                        ("Accept-Language" to Network.RUSSIAN_LANGUAGE)
                            }
                        link.takeIf { Playback.checkDirectLink(it) == true }
                    }
                }
                .awaitAll()
                .filterNotNull()
        links.forEach(callback)
        links.isNotEmpty() ||
            Playback.linksFromPage(
                name,
                mainUrl,
                referer,
                document,
                emptyList(),
                subtitleCallback,
                callback,
            )
    }
}
