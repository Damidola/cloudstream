package com.cloudextensions.sites

import com.cloudextensions.russian.Network
import com.cloudextensions.russian.PageRequest
import com.cloudextensions.russian.Playback
import com.cloudextensions.russian.RequestLimits
import com.cloudextensions.russian.RussianProvider
import com.cloudextensions.russian.Section
import com.cloudextensions.russian.SiteSpec
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.encodeUtf8
import org.jsoup.nodes.Document

private const val VIDEO_MS = 12_000L
private const val SECOND_TRY_MS = 1_500L
private val RETRY_MS = listOf(250L, 700L, 1_500L)
private const val CATEGORY_PAGE_SIZE = 100

class RoughXXXTubeProvider :
    RussianProvider(
        SiteSpec(
            id = "RoughXXXTube",
            title = "1. RoughXXXTube",
            origin = "https://roughxxxtube.net",
            cards =
                ".thumbs-wrap .thumb-item a.trd:is([href^=/ru/video/], [href^=/en/video/]):has(.thumb-image img)",
            link = "a.trd[href]",
            titleSelector = "p",
            detailTitleSelector = ".content > h1",
            durationSelector = ".video-duration",
            tagSelector = ".content .media-info a[href*=/category/]",
            related = ".content > .thumbs-wrap",
            sections =
                listOf(
                    Section("Новинки", "/ru/index/latest/1/"),
                    Section("Популярное", "/ru/index/popular/1/"),
                ),
        )
    ) {
    override val requiresListingReview = true

    private val videoPath = Regex("""/(?:ru|en)/video/(\d+)/?""")
    private val searchPage = Regex("""(/ru/search/[A-Za-z0-9_+-]+/popular/)([0-9]+)/""")

    override suspend fun searchRequest(term: String): PageRequest {
        val token = term.encodeUtf8().base64Url().trimEnd('=')
        return PageRequest(
            mainUrl
                .toHttpUrl()
                .newBuilder()
                .encodedPath("/ru/search/$token/popular/1/")
                .build()
                .toString()
        )
    }

    private fun matchesPage(document: Document, requested: String): Boolean {
        val actual = document.baseUri().toHttpUrlOrNull() ?: return false
        val expected = requested.toHttpUrlOrNull() ?: return false
        if (actual.host != expected.host) return false
        val requestedVideo = videoPath.matchEntire(expected.encodedPath)?.groupValues?.get(1)
        if (requestedVideo != null) {
            val actualVideo = videoPath.matchEntire(actual.encodedPath)?.groupValues?.get(1)
            return actualVideo == requestedVideo &&
                (document.attr("data-response-code") in setOf("404", "410") ||
                    (document.selectFirst(".content > h1") != null &&
                        document.selectFirst("video#my-player[src], video#my-player source[src]") !=
                            null))
        }
        val path = expected.encodedPath.trimEnd('/')
        if (path.isEmpty()) return actual.encodedPath.trimEnd('/') == "/ru"
        return actual.encodedPath.trimEnd('/') == path &&
            (document.attr("data-response-code") in setOf("404", "410") ||
                document.selectFirst(".content > h1") != null)
    }

    override suspend fun page(request: PageRequest): Document {
        val path = request.url.toHttpUrlOrNull()?.encodedPath.orEmpty()
        val video = videoPath.matches(path)
        val localized =
            request.copy(
                headers = request.headers + ("Accept-Language" to Network.RUSSIAN_LANGUAGE),
                allowNotFound = request.allowNotFound || video,
            )
        fun unavailable(document: Document) =
            document.attr("data-response-code") in setOf("404", "410")

        if (video) {
            val alternatePath =
                if (path.startsWith("/ru/")) path.replaceFirst("/ru/", "/en/")
                else path.replaceFirst("/en/", "/ru/")
            val alternate = localized.copy(url = localized.url.replace(path, alternatePath))
            suspend fun read(wanted: PageRequest) =
                RequestLimits.optional(VIDEO_MS) {
                    // For a few seconds now and then the site answers with an empty page
                    for (pause in RETRY_MS) {
                        val answer = super.page(wanted)
                        if (matchesPage(answer, request.url)) return@optional answer
                        delay(pause)
                    }
                    super.page(wanted).takeIf { matchesPage(it, request.url) }
                }
            // The other language is only asked if the first one is slow or refuses to answer
            val document = coroutineScope {
                val primary = async { read(localized) }
                val quick = withTimeoutOrNull(SECOND_TRY_MS) { primary.await() }
                if (quick != null) return@coroutineScope quick
                val fallback = async { read(alternate) }
                val fastest = select {
                    primary.onAwait { it }
                    fallback.onAwait { it }
                }
                (fastest ?: primary.await() ?: fallback.await()).also {
                    primary.cancel()
                    fallback.cancel()
                }
            }
            if (document == null)
                throw ErrorLoadingException("RoughXXXTube: не удалось подтвердить страницу видео")
            // A deleted video is deleted in every language
            if (unavailable(document) && !request.allowNotFound)
                throw ErrorLoadingException("Видео удалено или недоступно")
            return document
        }

        var original = super.page(localized)
        for (pause in RETRY_MS) {
            if (matchesPage(original, request.url)) break
            delay(pause)
            original =
                super.page(
                    localized.copy(headers = localized.headers + ("Cache-Control" to "no-cache"))
                )
        }
        if (!matchesPage(original, request.url))
            throw ErrorLoadingException("RoughXXXTube: сайт не вернул запрошенную страницу")
        val document = original.clone()
        val next = document.selectFirst(".more > a[href]")
        if (next != null) {
            next.attr("rel", "next")
        } else {
            val address = document.baseUri().toHttpUrlOrNull() ?: return document
            val match = searchPage.matchEntire(address.encodedPath) ?: return document
            val number = match.groupValues[2].toIntOrNull() ?: return document
            // Numbered search pages work even when the site omits the arrow on a full page.
            if (document.select(spec.cards).size == CATEGORY_PAGE_SIZE && number < Int.MAX_VALUE) {
                document
                    .head()
                    .appendElement("link")
                    .attr("rel", "next")
                    .attr("href", "${match.groupValues[1]}${number + 1}/")
            }
        }
        return document
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val document = page(PageRequest(data))
        return Playback.linksFromPage(
            name,
            mainUrl,
            document.baseUri(),
            document,
            emptyList(),
            subtitleCallback,
            callback,
        )
    }
}
