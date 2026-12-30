package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.downloader.AutoDownload

/** Videos that were touched twice in the feed. A video is either here or in another list. */
object LikedVideos {
    private val folder get() = "${DataStoreHelper.currentAccount}/plus_liked_videos"

    private fun idOf(card: SearchResponse) = getLoadResponseIdFromUrl(card.url, card.apiName)

    fun isLiked(card: SearchResponse): Boolean =
        getKey<DataStoreHelper.BookmarkedData>(folder, idOf(card).toString()) != null

    fun set(card: SearchResponse, isLiked: Boolean) = setWithVideo(card, isLiked, null)

    internal fun setWithVideo(card: SearchResponse, isLiked: Boolean, video: ShortVideo?) {
        val id = idOf(card)
        if (isLiked) leaveOthers(card, id)
        if (isLiked) AutoDownload.start(card.apiName, card.url)
        if (isLiked) setKey(
            folder, id.toString(), DataStoreHelper.BookmarkedData(
                unixTimeMS, id, unixTimeMS, card.name, card.url, card.apiName, card.type,
                card.posterUrl, null, posterHeaders = card.posterHeaders
            )
        ) else removeKey(folder, id.toString())
        if (isLiked) {
            ioSafe {
                com.lagradost.cloudstream3.ui.stats.WatchMetadata.record(card, video = video, save = true)
            }
        }
        AccountManager.localListApi.requireLibraryRefresh = true
        MainActivity.reloadLibraryEvent(true)
    }

    private fun leaveOthers(card: SearchResponse, id: Int) {
        // Those of the library have their own
        val old = setOfNotNull(id, card.id).filter {
            DataStoreHelper.getResultWatchState(it) != WatchType.NONE
        }.ifEmpty { return }
        old.forEach { DataStoreHelper.deleteBookmarkedData(it) }
        HiddenVideos.reload()
        MainActivity.bookmarksUpdatedEvent(true)
    }

    /** It is in another list from now on
     * @return If it was here */
    fun remove(ids: Set<Int>): Boolean {
        val liked = ids.filter { getKey<DataStoreHelper.BookmarkedData>(folder, it.toString()) != null }
        for (id in liked) removeKey(folder, id.toString())
        if (liked.isNotEmpty()) AccountManager.localListApi.requireLibraryRefresh = true
        return liked.isNotEmpty()
    }

    /** They could be in two lists before, the last choice counts */
    fun separate() {
        for (video in all()) {
            val id = video.id ?: continue
            if (DataStoreHelper.getResultWatchState(id) == WatchType.NONE) continue
            val other = DataStoreHelper.getBookmarkedData(id)?.latestUpdatedTime ?: 0L
            if (other > video.latestUpdatedTime) removeKey(folder, id.toString())
            else DataStoreHelper.deleteBookmarkedData(id)
        }
    }

    /** The newest first */
    fun all(): List<DataStoreHelper.BookmarkedData> = safe {
        getKeys(folder)?.mapNotNull { getKey<DataStoreHelper.BookmarkedData>(it) }
            ?.sortedByDescending { it.bookmarkedTime }
    }.orEmpty()
}
