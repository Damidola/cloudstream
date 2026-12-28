package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.search.SavedSearch
import org.json.JSONArray
import java.io.File

/** The last videos that were watched in the feed, to find one of them again */
object ShortsHistory : VideoHistory("plus_feed_history.json", 200)

/** Those of the feed and all others */
object WatchHistory : VideoHistory("plus_watch_history.json", 500)

open class VideoHistory(private val name: String, private val limit: Int) {
    /** The newest are first, null until it was read */
    private var cards: ArrayList<SearchResponse>? = null
    private var isChanged = false

    private fun file() = context?.let { File(it.filesDir, name) }

    private fun read(): ArrayList<SearchResponse> = cards ?: ArrayList<SearchResponse>().also { all ->
        cards = all
        safe {
            val file = file()?.takeIf { it.exists() } ?: return@safe
            val json = JSONArray(file.readText())
            for (index in 0 until json.length())
                all += SavedSearch.cardsFromJson(json.getJSONObject(index))
        }
    }

    @Synchronized
    fun all(): List<SearchResponse> = read().toList()

    @Synchronized
    fun add(card: SearchResponse) {
        val all = read()
        all.removeAll { it.url == card.url && it.apiName == card.apiName }
        all.add(0, card)
        while (all.size > limit) all.removeAt(all.lastIndex)
        isChanged = true
    }

    @Synchronized
    fun clear() {
        read().clear()
        isChanged = true
        save()
    }

    @Synchronized
    fun save() {
        if (!isChanged) return
        isChanged = false
        safe {
            val json = JSONArray()
            for (card in read()) json.put(SavedSearch.cardsToJson(listOf(card)) ?: continue)
            file()?.writeText(json.toString())
        }
    }
}
