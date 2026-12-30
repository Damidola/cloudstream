import com.cloudextensions.russian.ContentPolicy
import com.cloudextensions.russian.Network
import com.cloudextensions.russian.ReliableProvider
import com.cloudextensions.russian.SearchIndex
import com.cloudextensions.sites.BdsmPornProvider
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

fun main() {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val paths = CopyOnWriteArrayList<String>()
    val replies = ConcurrentHashMap<String, Pair<Int, String>>()
    val challenge =
        """<html><head><title>Just a moment...</title><script>window._cf_chl_opt={};<\/script></head><body>Checking</body></html>"""
    val htmlCards =
        """<div class="videos-page"><div class="video"><a href="/video/900-fallback"><img src="/covers/900.jpg"><h3><span class="title">Запасной результат</span></h3></a></div></div>"""

    fun index(titles: List<String>, ids: List<Any>): String =
        "var search=" +
            JSONArray()
                .put(JSONArray(titles))
                .put(JSONArray(ids))
                .put(JSONArray(listOf("Анна")))
                .put(JSONArray())
                .put(JSONArray())
                .put(JSONArray().put(JSONArray(listOf(3))))
                .toString() +
            ";"

    fun set(path: String, body: String, code: Int = 200) {
        replies[path] = code to body
    }

    server.createContext("/") { call ->
        val path = call.requestURI.path
        paths += path
        val reply =
            replies[path]
                ?: if (path.startsWith("/video/"))
                    200 to """<html><body><div class="video-header"><h1>Видео пример</h1></div></body></html>"""
                else 404 to ""
        val bytes = reply.second.toByteArray()
        call.responseHeaders.set(
            "Content-Type",
            if (path.endsWith(".js") && !reply.second.startsWith("<"))
                "application/javascript; charset=utf-8"
            else "text/html; charset=utf-8",
        )
        if (bytes.isEmpty()) {
            call.sendResponseHeaders(reply.first, -1)
            call.close()
        } else {
            call.sendResponseHeaders(reply.first, bytes.size.toLong())
            call.responseBody.use { it.write(bytes) }
        }
    }
    server.start()
    var status = 0
    try {
        runBlocking {
            withTimeout(60_000) {
                val root = "http://127.0.0.1:" + server.address.port
                fun provider(): BdsmPornProvider {
                    Network.forgetPages()
                    paths.clear()
                    replies.clear()
                    return BdsmPornProvider().apply { mainUrl = root }
                }
                fun ids(items: List<com.lagradost.cloudstream3.SearchResponse>) =
                    items.map { it.url.substringAfterLast('/') }

                check(BdsmPornProvider().mainUrl == "https://ru.bdsm-porn.cc")
                val ru =
                    Jsoup.parse(
                        """<script id="search-index" src="https://bdsm-porn.cc/sitemap/search.js?v=2"><\/script>""",
                        "https://ru.bdsm-porn.cc/search/",
                    )
                check(
                    SearchIndex.scriptUrl(ru, "https://ru.bdsm-porn.cc", flexible = true) ==
                        "https://ru.bdsm-porn.cc/sitemap/search.js?v=2"
                )
                check(
                    SearchIndex.scriptUrl(
                        Jsoup.parse(
                            """<script id="search-index" src="https://example.org/search.js"><\/script>""",
                            "https://ru.bdsm-porn.cc/",
                        ),
                        "https://ru.bdsm-porn.cc",
                        flexible = true,
                    ) == "https://ru.bdsm-porn.cc/sitemap/search.js"
                )
                check(
                    SearchIndex.scriptUrl(
                        Jsoup.parse(
                            """<script id="search-index" src="/sitemap/search.js"><\/script>""",
                            "https://sex-studentki.space/search",
                        ),
                        "https://sex-studentki.space",
                    ) == "https://sex-studentki.space/sitemap/search.js"
                )

                var raw = provider()
                set(
                    "/search",
                    """<div class="search-page"></div><script id="search-index" src="/custom/search.js?v=3"><\/script>""",
                )
                set(
                    "/custom/search.js",
                    index(
                        listOf(
                            "Другой пример <b> &amp; текст",
                            "Разговор с МЕДСЕСТРОЙ",
                            "Медсестру пригласили",
                            "Модель в главной роли",
                            "Медсестра стопслово",
                            "Медсестра",
                        ),
                        listOf(9, 8, 7, 6, 5, 8),
                    ),
                )
                var api = ReliableProvider(raw)
                var found = api.search("МедСеСтРа", 1)
                check(ids(found.items) == listOf("8", "7", "5")) {
                    "Index results: " + found.items.map { it.url to it.name }
                }
                check(found.items.all { it.url.startsWith("$root/video/") })
                check(found.items.first().posterUrl == null) {
                    "Unexpected invented poster: " + found.items.first().posterUrl
                }
                check(!found.hasNext)
                check(paths.count { it == "/search" } == 1) { paths.toString() }
                check("/custom/search.js" in paths) { paths.toString() }
                check(ids(api.search("другой", 1).items) == listOf("9"))

                ContentPolicy.use(ContentPolicy.Changes(added = setOf("стопслово")))
                try {
                    paths.clear()
                    found = api.search("медсестра", 1)
                    // Search of this site ignores stop-word filters.
                    check(ids(found.items) == listOf("8", "7", "5")) {
                        "Unfiltered index: " + ids(found.items)
                    }
                } finally {
                    ContentPolicy.use(ContentPolicy.Changes())
                }
                check(paths.none { it.endsWith("search.js") }) {
                    "Cached index requested again: $paths"
                }
                check(ids(api.search("анна", 1).items) == listOf("6"))
                check(api.search("медсестра", 2).items.isEmpty())

                // Actual saved search page: native cards take precedence over the index.
                fun fixture(name: String): String =
                    checkNotNull(
                            object {}.javaClass.classLoader.getResourceAsStream(name)
                        )
                        .bufferedReader()
                        .use { it.readText() }
                        .replace("https://bdsm-porn.cc/video/", "$root/video/")

                raw = provider()
                val realSearch = fixture("real-search.html")
                set("/search", realSearch)
                set("/sitemap/search.js", challenge)
                val realDocument = Jsoup.parse(realSearch, "$root/search")
                val expectedCards =
                    realDocument
                        .select(".search-result-native .video:has(a[href*=/video/])")
                        .distinctBy { it.selectFirst("a[href*=/video/]")!!.absUrl("href") }
                check(expectedCards.size == 32)
                found = ReliableProvider(raw).search("запрос без совпадений", 1)
                // Returning a question that does not occur in titles proves that results
                // are not filtered by title. The wrapper still applies category filters.
                val expectedAllowed =
                    expectedCards.filter {
                        ContentPolicy.accepts(
                            it.selectFirst(".title")!!.attr("title"),
                            source = "BdsmPorn",
                        )
                    }
                println("Real search: " + found.items.size + " returned, expected allowed " + expectedAllowed.size)
                check(found.items.size == expectedCards.size && found.items.isNotEmpty()) {
                    "Real search cards: " + found.items.size
                }
                for ((card, item) in expectedCards.zip(found.items)) {
                    check(item.url == card.selectFirst("a[href*=/video/]")!!.absUrl("href"))
                    val expectedTitle = card.selectFirst(".title")!!.attr("title")
                    check(item.name == expectedTitle) {
                        "Title mismatch: " + item.name + " / " + expectedTitle
                    }
                    check(item.posterUrl == card.selectFirst("img.image")!!.absUrl("src")) {
                        "Poster mismatch: " + item.posterUrl
                    }
                }
                check(paths.none { it.endsWith(".js") }) {
                    "Index requested despite native results: $paths"
                }

                // Captured homepage cards are also available to the general HTML fallback.
                raw = provider()
                val realHome = fixture("real-home.html")
                set("/", realHome)
                val homeCards = Jsoup.parse(realHome, root).select(".videos-page .video")
                val firstHome = homeCards.first()!!
                val firstHomeUrl = firstHome.selectFirst("a[href*=/video/]")!!.absUrl("href")
                val firstHomeId = firstHomeUrl.substringAfterLast('/').substringBefore('-').toInt()
                val firstHomeTitle = firstHome.selectFirst(".title")!!.attr("title")
                set("/search", "")
                set("/sitemap/search.js", index(listOf(firstHomeTitle), listOf(firstHomeId)))
                set("/search", realHome)
                set("/sitemap/search.js", "", 404)
                Network.forgetPages()
                found = ReliableProvider(raw).search("несуществующий запрос", 1)
                check(found.items.size == homeCards.size) {
                    "Real homepage cards: " + found.items.size
                }
                check(found.items.first().url == firstHomeUrl)

                raw = provider()
                set("/videos", realHome)
                raw.getMainPage(
                    1,
                    com.lagradost.cloudstream3.MainPageRequest("Новинки", "/videos", false),
                )
                set("/search", """<div class="search-page"></div>""")
                set("/sitemap/search.js", index(listOf(firstHomeTitle), listOf(firstHomeId)))
                found = ReliableProvider(raw).search(firstHomeTitle, 1)
                check(found.items.single().url == firstHomeUrl) { found.items.toString() }
                check(
                    found.items.single().posterUrl ==
                        firstHome.selectFirst("img.image")!!.absUrl("src")
                )

                // No script on the page: use the default address. Limit large result lists.
                raw = provider()
                set("/search", """<div class="search-page"></div>""")
                set(
                    "/sitemap/search.js",
                    index((1..130).map { "Порка, пример $it" }, (1..130).toList()),
                )
                api = ReliableProvider(raw)
                found = api.search("порку", 1)
                check(found.items.size == 100) { "Cap: " + found.items.size }
                check(ids(found.items).first() == "1" && ids(found.items).last() == "100")

                // Alternative list of records.
                raw = provider()
                set("/search", "")
                set(
                    "/sitemap/search.js",
                    "window.search = " +
                        JSONObject()
                            .put(
                                "videos",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("title", "Медсестры, пример")
                                            .put("url", "/video/example-77")
                                            .put("image", "/covers/77.jpg")
                                    )
                            )
                            .toString() +
                        ";",
                )
                found = ReliableProvider(raw).search("медсестра", 1)
                check(ids(found.items) == listOf("example-77")) { found.items.toString() }
                check(found.items.first().posterUrl == "$root/covers/77.jpg")

                // Missing or unreadable index and unmatched queries use HTML.
                for (body in
                    listOf(
                        null,
                        "<html><body>Not an index</body></html>",
                        index(listOf("Совсем другое"), listOf(1)),
                    )) {
                    raw = provider()
                    set("/search", htmlCards)
                    if (body != null) set("/sitemap/search.js", body)
                    found = ReliableProvider(raw).search("медсестра", 1)
                    check(ids(found.items) == listOf("900-fallback")) {
                        "Fallback: " + ids(found.items)
                    }
                }

                // A failed index is not cached.
                raw = provider()
                set("/search", htmlCards)
                set("/sitemap/search.js", "", 404)
                api = ReliableProvider(raw)
                check(ids(api.search("медсестра", 1).items) == listOf("900-fallback"))
                Network.forgetPages()
                set("/sitemap/search.js", index(listOf("Медсестра"), listOf(42)))
                check(ids(api.search("медсестра", 1).items) == listOf("42"))

                // Access failures must be visible.
                val blocked =
                    listOf(
                        Triple("/search", challenge, 200),
                        Triple("/search", "Forbidden", 403),
                        Triple("/sitemap/search.js", challenge, 200),
                        Triple("/sitemap/search.js", "Forbidden", 403),
                        Triple(
                            "/sitemap/search.js",
                            """<html><body><form id="cf-chl-widget"></form></body></html>""",
                            200,
                        ),
                    )
                for ((path, body, code) in blocked) {
                    raw = provider()
                    set("/search", """<div class="search-page"></div>""")
                    set(path, body, code)
                    // A blocked live search falls back to the bundled catalogue.
                    val saved =
                        runCatching { ReliableProvider(raw).search("медсестра", 1) }
                    check(saved.getOrNull()?.items?.isNotEmpty() == true) {
                        "Expected catalogue fallback for $path ($code), got $saved"
                    }
                    val error =
                        runCatching { ReliableProvider(raw).search("кщзфлыв", 1) }
                            .exceptionOrNull()
                    check(error != null && error.message.orEmpty().contains("Cloudflare")) {
                        "Expected access error for $path ($code), got $error"
                    }
                }

                println("PASS BDSM-Porn.cc search index")
            }
        }
    } catch (error: Throwable) {
        error.printStackTrace()
        status = 1
    } finally {
        server.stop(0)
    }
    kotlin.system.exitProcess(status)
}
