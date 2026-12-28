package com.lagradost.cloudstream3.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.utils.DataStoreHelper

/** Videos that should not be shown again, see [WatchType.HIDDEN] */
object HiddenVideos {
    @Volatile
    private var keys: Set<String>? = null

    private val _version = MutableLiveData(0)

    /** Changes when something was hidden or is shown again */
    val version: LiveData<Int> get() = _version

    /** Has to be called when a video may have been hidden, or with another account */
    fun reload() {
        val old = keys
        val new = load()
        keys = new
        if (old != new) _version.postValue(new.hashCode())
    }

    private fun load(): Set<String> = safe {
        DataStoreHelper.getAllWatchStateIds().orEmpty()
            .filter { DataStoreHelper.getResultWatchState(it) == WatchType.HIDDEN }
            .mapNotNull { DataStoreHelper.getBookmarkedData(it) }
            .flatMap { keysOf(it.apiName, it.url, it.name) }.toSet()
    }.orEmpty()

    /** The page may have another link than the card, but then it still has the same name */
    fun keysOf(site: String, url: String, name: String): List<String> {
        val path = url.substringAfter("://").substringAfter('/').trimEnd('/').ifBlank { url }
        val title = name.trim().lowercase()
        return listOfNotNull(
            "$site\n$path", if (title.length >= 12) "$site\n\n$title" else null
        )
    }

    fun filter(list: List<SearchResponse>): List<SearchResponse> {
        val hidden = keys ?: load().also { keys = it }
        if (hidden.isEmpty()) return list
        return list.filter { card -> keysOf(card.apiName, card.url, card.name).none { it in hidden } }
    }
}
