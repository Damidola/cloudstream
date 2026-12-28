package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl
import com.lagradost.cloudstream3.utils.DataStoreHelper

/** Videos that were touched twice in the feed. A video can be in another list too. */
object LikedVideos {
    private val folder get() = "${DataStoreHelper.currentAccount}/plus_liked_videos"

    private fun idOf(card: SearchResponse) = getLoadResponseIdFromUrl(card.url, card.apiName)

    fun isLiked(card: SearchResponse): Boolean =
        getKey<DataStoreHelper.BookmarkedData>(folder, idOf(card).toString()) != null

    fun set(card: SearchResponse, isLiked: Boolean) {
        val id = idOf(card)
        if (isLiked) setKey(
            folder, id.toString(), DataStoreHelper.BookmarkedData(
                unixTimeMS, id, unixTimeMS, card.name, card.url, card.apiName, card.type,
                card.posterUrl, null, posterHeaders = card.posterHeaders
            )
        ) else removeKey(folder, id.toString())
        AccountManager.localListApi.requireLibraryRefresh = true
        MainActivity.reloadLibraryEvent(true)
    }

    /** The newest first */
    fun all(): List<DataStoreHelper.BookmarkedData> = safe {
        getKeys(folder)?.mapNotNull { getKey<DataStoreHelper.BookmarkedData>(it) }
            ?.sortedByDescending { it.bookmarkedTime }
    }.orEmpty()
}
