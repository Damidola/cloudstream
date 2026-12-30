import com.cloudextensions.russian.ContentPolicy
import com.cloudextensions.russian.ReliableProvider
import com.cloudextensions.sites.BdsmPornProvider
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

fun main() {
    val workers = Executors.newFixedThreadPool(12)
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.executor = workers
    fun homeCards(ids: Iterable<Int> = (1..36).toList() + 1) =
        ids.joinToString("") { id ->
            val title = if (id <= 15) "Медсестра, пример $id" else "Другой пример $id"
            """<div class="video"><a href="/video/$id-example">""" +
                """<img src="data:image/gif;base64,R0lGOD" data-src="/covers/$id.jpg" alt="$title">""" +
                """<h3><span class="title">$title</span></h3></a></div>"""
        }
    val navigation = """<nav><a href="/">Главная</a><a href="/videos">Видео</a></nav>"""
    server.createContext("/") { call ->
        val query =
            call.requestURI.rawQuery.orEmpty().split('&')
                .firstOrNull { it.startsWith("q=") }?.removePrefix("q=")
                ?.let { URLDecoder.decode(it, "UTF-8") }.orEmpty()
        var status = 200
        val path = call.requestURI.path
        val body =
            if (path == "/search") {
                when (query) {
                    "медсестра" -> navigation + """<div class="catalogue"><div class="videos-page">""" + homeCards() + "</div></div>"
                    "native" ->
                        """<div class="search-result-native">""" + homeCards(1..3) + "</div>" +
                            "<aside>" + homeCards(90..91) + "</aside>"
                    "empty-container" -> """<div class="search-result-native"></div>""" + homeCards(1..3)
                    "split" ->
                        "<main><section>" + homeCards(1..20) + "</section></main>" +
                            "<section>" + homeCards(21..36) + "</section>"
                    "generic" ->
                        navigation +
                            """<ul>""" +
                            """<li><a href="/video/101-first"><img src="/covers/101.jpg" alt="Первый пример"></a></li>""" +
                            """<li><a href="/video/102-second"><img data-original="/covers/102.jpg"><span>Второй пример</span></a></li>""" +
                            """<li><a href="/video/103-third" title="Третий пример"><img data-src="/covers/103.jpg"></a></li>""" +
                            """<li><a href="/video/101-first#comments"><span>Первый пример</span></a></li>""" +
                            """</ul><a href="https://example.org/video/999">External</a><a href="/video/">Index</a>"""
                    "filtered" ->
                        """<a href="/video/201-visible" title="Обычный пример">Обычный пример</a>""" +
                            """<a href="/video/202-hidden" title="Скрытое стопслово">Скрытое стопслово</a>"""
                    "empty" -> navigation + """<div class="search-page"><div class="no-results">Nothing found</div></div>"""
                    "forbidden" -> {
                        status = 403
                        "<html><title>Forbidden</title></html>"
                    }
                    "challenge" ->
                        """<html><head><title>Just a moment...</title>""" +
                            """<script>window._cf_chl_opt={};</script></head><body>Checking</body></html>"""
                    "browser-check-script" ->
                        """<script src="/cdn-cgi/challenge-platform/scripts/jsd/main.js"></script>""" +
                            homeCards(1..3)
                    else -> ""
                }
            } else if (path.startsWith("/video/")) {
                val id = path.substringAfterLast('/').substringBefore('-')
                """<div class="video-header"><h1>Видео пример $id</h1></div>"""
            } else ""
        val bytes =
            if (body.startsWith("<html>")) body.toByteArray()
            else ("<html><body>" + body + "</body></html>").toByteArray()
        call.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
        call.sendResponseHeaders(status, bytes.size.toLong())
        call.responseBody.use { it.write(bytes) }
    }
    server.start()
    var status = 0
    try {
        runBlocking {
            withTimeout(60_000) {
                val root = "http://127.0.0.1:" + server.address.port
                val raw = BdsmPornProvider().apply { mainUrl = root }
                val api = ReliableProvider(raw)
                fun ids(items: List<com.lagradost.cloudstream3.SearchResponse>) =
                    items.map { it.url.substringAfterLast('/').substringBefore('-').toInt() }

                val home = api.search("медсестра", 1)
                check(ids(home.items) == (1..36).toList()) { "Homepage cards: " + ids(home.items) }
                check(!home.hasNext)
                check(home.items.first().posterUrl == "$root/covers/1.jpg")
                check(api.search("медсестра", 2).items.isEmpty())

                check(ids(api.search("native", 1).items) == (1..3).toList())
                check(ids(api.search("empty-container", 1).items) == (1..3).toList())
                val split = api.search("split", 1)
                check(ids(split.items) == (1..36).toList()) { "Split cards: " + ids(split.items) }

                val generic = api.search("generic", 1).items
                check(ids(generic) == listOf(101, 102, 103)) { "Generic: " + ids(generic) }
                check(generic.map { it.name } == listOf("Первый пример", "Второй пример", "Третий пример")) {
                    generic.map { it.name }.toString()
                }
                check(generic.map { it.posterUrl } == (101..103).map { "$root/covers/$it.jpg" }) {
                    generic.map { it.posterUrl }.toString()
                }

                ContentPolicy.use(ContentPolicy.Changes(added = setOf("стопслово")))
                try {
                    val filtered = api.search("filtered", 1).items
                    // Search of this site ignores stop-word filters.
                    check(ids(filtered) == listOf(201, 202)) { "Unfiltered: " + ids(filtered) }
                } finally {
                    ContentPolicy.use(ContentPolicy.Changes())
                }

                check(api.search("empty", 1).items.isEmpty())
                val normal = runCatching { api.search("browser-check-script", 1) }
                check(normal.getOrNull()?.let { ids(it.items) } == (1..3).toList()) {
                    "Normal Cloudflare script: " + normal
                }
                for (query in listOf("forbidden", "challenge")) {
                    val error = runCatching { api.search(query, 1) }.exceptionOrNull()
                    check(error != null && error.message.orEmpty().contains("Cloudflare")) {
                        "Expected access error for $query, got $error"
                    }
                }
                println("PASS BDSM-Porn.cc search fallbacks")
            }
        }
    } catch (error: Throwable) {
        error.printStackTrace()
        status = 1
    } finally {
        server.stop(0)
        workers.shutdownNow()
    }
    kotlin.system.exitProcess(status)
}
