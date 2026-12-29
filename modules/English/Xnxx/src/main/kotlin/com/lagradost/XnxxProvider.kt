package com.lagradost

import com.cloudextensions.russian.ContentPolicy
import com.cloudextensions.russian.Network
import com.cloudextensions.russian.PageRequest
import com.cloudextensions.russian.RussianProvider
import com.cloudextensions.russian.SearchListingEvidence
import com.cloudextensions.russian.Section
import com.cloudextensions.russian.SiteSpec
import com.cloudextensions.russian.VideoDetail
import com.lagradost.cloudstream3.ErrorLoadingException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document

/** A search that finds something real can be shorter */
private const val FULL_PAGE = 20

class XnxxProvider :
    RussianProvider(
        SiteSpec(
            id = "Xnxx",
            title = "XNXX",
            origin = "https://www.xnxx-ru.com",
            cards = ".mozaique .thumb-block:not(.thumb-cat)",
            link = "p a[href],.thumb a[href]",
            titleSelector = "p a",
            searchMode = "path",
            tagSelector =
                ".metadata-row.video-tags a.is-keyword, .metadata-row.video-tags a[href*=/search/]",
            descriptionSelector = ".metadata-row.video-description",
            titleLanguage = "ru",
            sections = listOf(Section("Popular", "/best"), Section("Most viewed", "/hits")),
        )
    ) {
    override var lang = "en"
    override val requiresSearchReview
        get() = ContentPolicy.enabled

    private val cyrillic = Regex("\\p{IsCyrillic}")

    /** The site answers Cyrillic words that it does not know with any videos. Only the first page
     * can show that, the titles of the others may be further away from the words. */
    override fun isSearchResult(document: Document, route: PageRequest): Boolean {
        val path =
            route.url.toHttpUrlOrNull()?.pathSegments?.filter(String::isNotBlank) ?: return true
        if (path.size != 2 || path[0] != "search" || !cyrillic.containsMatchIn(path[1])) return true
        val titles =
            document.select(spec.cards).mapNotNull { card ->
                card.selectFirst(spec.titleSelector)?.let { it.attr("title").ifBlank { it.text() } }
            }
        return titles.size < FULL_PAGE || !SearchListingEvidence.isUnrelated(titles, path[1])
    }

    override suspend fun reviewMetadata(document: Document, detail: VideoDetail): VideoDetail {
        if (detail.tags.isEmpty())
            throw ErrorLoadingException("XNXX: не удалось проверить теги видео")
        return detail
    }

    override suspend fun page(request: PageRequest): Document {
        val current = request.url.toHttpUrlOrNull()
        val localHost = mainUrl.toHttpUrlOrNull()?.host
        val url =
            if (
                current != null &&
                    current.host.removePrefix("www.") == "xnxx.com" &&
                    localHost != null
            ) {
                current.newBuilder().host(localHost).build().toString()
            } else request.url
        return super.page(
            request.copy(
                url = url,
                headers = request.headers + ("Accept-Language" to Network.RUSSIAN_LANGUAGE),
            )
        )
    }
}
