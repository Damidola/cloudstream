package com.cloudextensions.russian

import com.lagradost.NoodleMagazineProvider
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.newSearchResponseList
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document

internal class NoodleSearchPosters(private val provider: NoodleMagazineProvider) :
    ReliableProvider(provider, "NoodleMagazine") {

    override suspend fun videoTotal(query: String): Int? = provider.total(query)

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val result = super.getMainPage(page, request)
        // Verify all rows together; a cached Home response goes through the same gate.
        val all = result.items.flatMap { it.list }
        val valid = provider.homePosters.verified(all.distinctBy { it.url }).associateBy { it.url }
        val rows =
            result.items
                .map { row -> row.copy(list = row.list.mapNotNull { valid[it.url] }) }
                .filter { it.list.isNotEmpty() }
        provider.homePosters.warmLeading(
            rows.flatMap { it.list.take(NoodleHomePosters.LEADING_COVERS) }
        )
        return result.copy(items = rows)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val result = super.search(query, page)
        return newSearchResponseList(provider.homePosters.verified(result.items), result.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> = search(query, 1).items

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query, 1).items

    override suspend fun firstCards(query: String): List<SearchResponse> =
        provider.homePosters.verified(super.firstCards(query))

    companion object {
        private val wrappedPreview =
            Regex(
                """^/preview/[^/]+/[^/]+/[0-9]+/(sun[0-9]+(?:-[0-9]+)?\.(?:vkuserphoto\.ru|userapi\.com)|""" +
                    """(?:[a-z0-9-]+\.)?(?:mycdn\.me|okcdn\.ru))(/[^/].*)$"""
            )

        fun publishedImages(page: Document): List<String> {
            val structured = Metadata.ownVideo(page)?.opt("thumbnailUrl")
            val thumbnails =
                if (structured is JSONArray) {
                    (0 until structured.length()).map { structured.opt(it) }
                } else listOf(structured)
            val published =
                page.select("meta[property=og:image], video[poster]").map {
                    it.attr("content").ifBlank { it.attr("poster") }
                } +
                    NoodlePlayback.playlists(page).map { it.optString("image") } +
                    thumbnails.mapNotNull {
                        when (it) {
                            is String -> it
                            is JSONObject ->
                                it.optString("url").ifBlank { it.optString("contentUrl") }
                            else -> null
                        }
                    }
            val player =
                page.select("#player img[data-src], #player img[src], video source[poster]").map {
                    it.attr("data-src").ifBlank { it.attr("src") }.ifBlank { it.attr("poster") }
                }
            val twitter = page.select("meta[name=twitter:image]").map { it.attr("content") }
            return (published + twitter + player)
                .mapNotNull { Metadata.imageUrl(page.baseUri(), it) }
                .distinct()
        }

        fun directImage(url: String): String? {
            val address = url.toHttpUrlOrNull() ?: return null
            // Preview proxies are img.pvvstream.pro, img77.pvvstream.pro, img77-pr.pvvstream.pro, ...
            if (!address.host.endsWith(".pvvstream.pro")) return null
            val (host, path) =
                wrappedPreview.matchEntire(address.encodedPath)?.destructured ?: return null
            val query = address.encodedQuery?.let { "?$it" }.orEmpty()
            return "https://$host$path$query"
        }
    }
}
