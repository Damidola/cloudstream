package com.streambundleextra

import com.cloudextensions.russian.Network
import com.cloudextensions.russian.PageRequest
import com.cloudextensions.russian.RussianProvider
import com.cloudextensions.russian.Section
import com.cloudextensions.russian.SiteSpec
import com.cloudextensions.russian.VideoDetail
import com.lagradost.cloudstream3.ErrorLoadingException
import java.net.UnknownHostException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document

private val promoTitle =
    Regex(
        """^[\s\p{Z}]*лучшие[\s\p{Z}]+модели""" +
            """(?:[^\p{L}\p{N}]+miss[\s\p{Z}]+russian[\s\p{Z}]+night\b.*)?[!.…\s\p{Z}]*$""",
        RegexOption.IGNORE_CASE,
    )
/**
 * The site answers on m.perdol.net and x.perdol.net now; w.perdol.net sends to m, a.perdol.net to x.
 * The old address perdol.net is closed by Cloudflare.
 */
private val LIVE_HOSTS = listOf("m.perdol.net", "x.perdol.net")
private val MIRRORS =
    listOf("m", "x", "a", "w", "", "www", "b", "c", "d").map { "$it.perdol.net".removePrefix(".") }
private const val VIDEO_CARDS = "a.card[data-ajax=video][href]:has(.card__title)"

class PerdolProvider :
    RussianProvider(
        SiteSpec(
            id = "Perdol",
            title = "Perdol.net",
            origin = "https://m.perdol.net",
            cards = VIDEO_CARDS,
            link = "a[href]",
            titleSelector = ".card__title",
            searchMode = "path",
            searchContainer =
                "main .cards[data-block-id=list_videos_common_videos_list]:has(h1:contains(Результаты поиска))",
            tagSelector =
                ".trailer__col .btn-group a[href*=/categor], .trailer__col .btn-group a[href*=/tag]",
            descriptionSelector = "",
            related = "#list_videos_related_videos",
            sections =
                listOf(
                    Section("Новинки", "/"),
                    Section("Анал 892", "/categories/anal/"),
                    Section("БДСМ 381", "/categories/bdsm/"),
                    Section("Брат и сестра 39", "/categories/brat-i-sestra/"),
                    Section("Групповуха 933", "/categories/gruppovuha/"),
                    Section("Домашнее 623", "/categories/domashnee/"),
                    Section("Женская мастурбация 673", "/categories/jenskaya-masturbaciya/"),
                    Section("Зрелые женщины 1049", "/categories/zrelye-jenshchiny/"),
                    Section("Зрелые мужчины 308", "/categories/zrelye-mujchiny/"),
                    Section("Кастинг 319", "/categories/kasting/"),
                    Section("Куколд и сексвайф 163", "/categories/kukold-i-seksvayf/"),
                    Section("Лесби 665", "/categories/les/"),
                    Section("Массаж 163", "/categories/massaj/"),
                    Section("Мать и сын 146", "/categories/mat-i-syn/"),
                    Section("Молодые 1376", "/categories/molodye/"),
                    Section("Папа и дочь 85", "/categories/papa-i-doch/"),
                    Section("Пикап 258", "/categories/pikap/"),
                    Section("Писающие 264", "/categories/pisayushchie/"),
                    Section("По принуждению 394", "/categories/po-prinujdeniyu/"),
                    Section("Полнометражные 126", "/categories/polnometrajnye/"),
                    Section("Пьяные 313", "/categories/pyanye/"),
                    Section("с WEB камер 441", "/categories/s-web-kamer/"),
                    Section("Семейные оргии 59", "/categories/semeynye-orgii/"),
                    Section("Скрытая камера 254", "/categories/skrytaya-kamera/"),
                    Section("У гинеколога 225", "/categories/u-ginekologa/"),
                    Section("Фистинг 190", "/categories/fisting/"),
                    Section("Фут фетиш 186", "/categories/fut-fetish/"),
                    Section("Эротика 476", "/categories/erotika/"),
                ),
        )
    ) {
    override val requiresListingReview = true

    /** The site moves from one address below its own domain to the next */
    private suspend fun reachable(request: PageRequest): Document {
        val address = request.url.toHttpUrlOrNull()
        if (address == null || !address.host.endsWith("perdol.net")) return super.page(request)
        val current = mainUrl.toHttpUrlOrNull()?.host ?: address.host
        var failure: Exception? = null
        for (host in (LIVE_HOSTS + current + MIRRORS).distinct()) {
            try {
                val url = address.newBuilder().host(host).build().toString()
                val document =
                    try {
                        super.page(request.copy(url = url))
                    } catch (e: Exception) {
                        // The browser is only needed when the site does not answer without it
                        if (!Network.accessDenied(e)) throw e
                        // The browser of the phone opens an address that hands out a pass; the
                        // pass belongs to the whole domain, so the page is read from this mirror
                        var entered = false
                        var refusal: Exception = e
                        for (gate in (listOf(host) + LIVE_HOSTS).distinct()) {
                            if (gate !in LIVE_HOSTS) continue
                            try {
                                Network.enter("https://$gate/")
                                entered = true
                                break
                            } catch (failed: Exception) {
                                if (failed is kotlinx.coroutines.CancellationException) throw failed
                                refusal = failed
                            }
                        }
                        if (!entered) throw refusal
                        super.page(request.copy(url = url))
                    }
                val actual = document.baseUri().toHttpUrlOrNull()
                if (actual != null && actual.host.endsWith("perdol.net"))
                    mainUrl = "https://${actual.host}"
                return document
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failure = failure ?: e
            }
        }
        throw failure ?: UnknownHostException(current)
    }

    override suspend fun page(request: PageRequest): Document {
        val document = reachable(request)
        val invalidCards =
            document.select(VIDEO_CARDS).filter { card ->
                val url = card.absUrl("href").toHttpUrlOrNull()
                val path = url?.pathSegments.orEmpty()
                val localVideo =
                    url != null &&
                        (url.host == "perdol.net" || url.host.endsWith(".perdol.net")) &&
                        path.firstOrNull() == "videos" &&
                        path.getOrNull(1)?.toLongOrNull() != null
                !localVideo ||
                    promoTitle.matches(card.attr("title")) ||
                    promoTitle.matches(card.selectFirst(".card__title")?.text().orEmpty())
            }
        // Network caches documents. Only mutate a copy, and only on pages with rejected cards.
        if (invalidCards.isEmpty()) return document
        val rejected = invalidCards.toHashSet()
        val accepted = document.select(VIDEO_CARDS).map { it !in rejected }
        return document.clone().apply {
            select(VIDEO_CARDS).forEachIndexed { index, card ->
                if (!accepted[index]) card.remove()
            }
        }
    }

    override fun readMetadata(document: Document): VideoDetail {
        val detail = super.readMetadata(document)
        if (promoTitle.matches(detail.title))
            throw ErrorLoadingException("Видео скрыто фильтром категорий")
        return detail
    }
}
