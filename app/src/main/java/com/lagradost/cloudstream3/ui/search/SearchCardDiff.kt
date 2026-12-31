package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.utils.DataStoreHelper

/** Compare only what a card draws. Header maps and metadata may differ between two
 * answers of the same site without changing the picture. */
internal object SearchCardDiff {
    fun sameItem(a: SearchResponse, b: SearchResponse): Boolean =
        a.url == b.url && a.apiName == b.apiName

    fun sameContent(a: SearchResponse, b: SearchResponse): Boolean {
        if (a === b) return true
        if (a is DataStoreHelper.ResumeWatchingResult || b is DataStoreHelper.ResumeWatchingResult ||
            a is SyncAPI.LibraryItem || b is SyncAPI.LibraryItem
        ) return a == b
        if (!sameItem(a, b) || a.name != b.name || a.posterUrl != b.posterUrl ||
            a.quality != b.quality || a.score != b.score
        ) return false
        if (a is AnimeSearchResponse && b is AnimeSearchResponse) {
            return a.dubStatus == b.dubStatus && a.episodes == b.episodes
        }
        return (a is AnimeSearchResponse) == (b is AnimeSearchResponse)
    }

    fun sameList(a: List<SearchResponse>, b: List<SearchResponse>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (!sameContent(a[i], b[i])) return false
        return true
    }
}
