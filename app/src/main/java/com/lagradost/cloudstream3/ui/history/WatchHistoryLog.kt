package com.lagradost.cloudstream3.ui.history

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.search.SavedSearch
import com.lagradost.cloudstream3.ui.shorts.ShortsHistory
import com.lagradost.cloudstream3.ui.shorts.WatchHistory
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class HistoryEntry(
    val card: SearchResponse,
    /** When it was watched, 0 if that is not known */
    val time: Long,
    /** Watched position in milliseconds, 0 if none */
    val positionMs: Long,
)

/** Shorts watched in the feed, and when regular videos were opened */
object WatchHistoryLog {
    private const val SHORTS_FILE = "plus_shorts_watch_log.json"
    private const val LONGS_FILE = "plus_longs_watch_times.json"
    private const val SHORTS_LIMIT = 300

    private class Short(
        val card: SearchResponse,
        var time: Long,
        var positionMs: Long,
    )

    private var shorts: ArrayList<Short>? = null
    private var shortsChanged = false
    private var longTimes: HashMap<String, Long>? = null
    private var longsChanged = false

    private fun file(name: String) = context?.let { File(it.filesDir, name) }

    private fun key(card: SearchResponse) = card.apiName + "\n" + card.url

    private fun readShorts(): ArrayList<Short> = shorts ?: ArrayList<Short>().also { all ->
        shorts = all
        val stored = file(SHORTS_FILE)
        if (stored?.exists() == true) {
            safe {
                val json = JSONArray(stored.readText())
                for (index in 0 until json.length()) {
                    val item = json.getJSONObject(index)
                    val card = SavedSearch.cardsFromJson(item).firstOrNull() ?: continue
                    all += Short(card, item.optLong("time"), item.optLong("pos"))
                }
            }
        } else {
            // What the feed already remembered, newest first, without a date
            for (card in ShortsHistory.all()) all += Short(card, 0L, 0L)
            shortsChanged = all.isNotEmpty()
        }
    }

    private fun readLongTimes(): HashMap<String, Long> = longTimes ?: HashMap<String, Long>().also { all ->
        longTimes = all
        safe {
            val stored = file(LONGS_FILE)?.takeIf { it.exists() } ?: return@safe
            val json = JSONObject(stored.readText())
            for (name in json.keys()) all[name] = json.optLong(name)
        }
    }

    @Synchronized
    fun addShort(card: SearchResponse, positionMs: Long) {
        if (PlusSettings.incognito) return
        val all = readShorts()
        val old = all.firstOrNull { it.card.url == card.url && it.card.apiName == card.apiName }
        if (old != null) all.remove(old)
        all.add(0, Short(card, System.currentTimeMillis(), positionMs.coerceAtLeast(old?.positionMs ?: 0L)))
        while (all.size > SHORTS_LIMIT) all.removeAt(all.lastIndex)
        shortsChanged = true
    }

    @Synchronized
    fun updateShort(card: SearchResponse, positionMs: Long) {
        if (PlusSettings.incognito || positionMs <= 0L) return
        val item = readShorts().firstOrNull { it.card.url == card.url && it.card.apiName == card.apiName }
            ?: return
        if (item.positionMs == positionMs) return
        item.positionMs = positionMs
        shortsChanged = true
    }

    @Synchronized
    fun noteLong(card: SearchResponse) {
        if (PlusSettings.incognito) return
        readLongTimes()[key(card)] = System.currentTimeMillis()
        longsChanged = true
    }

    @Synchronized
    fun shorts(): List<HistoryEntry> = readShorts().map { HistoryEntry(it.card, it.time, it.positionMs) }

    @Synchronized
    fun longs(): List<HistoryEntry> {
        val shortsKeys = readShorts().map { key(it.card) }.toHashSet()
        ShortsHistory.all().forEach { shortsKeys += key(it) }
        val times = readLongTimes()
        return WatchHistory.all().filter { key(it) !in shortsKeys }.map { card ->
            val id = com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl(card.url, card.apiName)
            val resume = DataStoreHelper.getLastWatched(id)
            val pos = DataStoreHelper.getViewPos(resume?.episodeId ?: id)
                ?: DataStoreHelper.getViewPos(id)
            val time = times[key(card)] ?: resume?.updateTime ?: 0L
            HistoryEntry(card, time, pos?.position ?: 0L)
        }
    }

    @Synchronized
    fun removeShort(card: SearchResponse) {
        readShorts().removeAll { it.card.url == card.url && it.card.apiName == card.apiName }
        shortsChanged = true
        save()
    }

    @Synchronized
    fun removeLong(card: SearchResponse) {
        val left = WatchHistory.all().filterNot { it.url == card.url && it.apiName == card.apiName }
        WatchHistory.clear()
        left.asReversed().forEach { WatchHistory.add(it) }
        WatchHistory.save()
        readLongTimes().remove(key(card))
        longsChanged = true
        save()
    }

    @Synchronized
    fun clearShorts() {
        readShorts().clear()
        shortsChanged = true
        save()
    }

    @Synchronized
    fun clearLongs() {
        val shortsKeys = readShorts().map { key(it.card) }.toHashSet()
        ShortsHistory.all().forEach { shortsKeys += key(it) }
        val keep = WatchHistory.all().filter { key(it) in shortsKeys }
        WatchHistory.clear()
        keep.asReversed().forEach { WatchHistory.add(it) }
        WatchHistory.save()
        readLongTimes().keys.removeAll { it !in shortsKeys }
        longsChanged = true
        save()
    }

    @Synchronized
    fun save() {
        if (shortsChanged) {
            shortsChanged = false
            safe {
                val json = JSONArray()
                for (item in readShorts()) {
                    val one = SavedSearch.cardsToJson(listOf(item.card)) ?: continue
                    one.put("time", item.time).put("pos", item.positionMs)
                    json.put(one)
                }
                file(SHORTS_FILE)?.writeText(json.toString())
            }
        }
        if (longsChanged) {
            longsChanged = false
            safe {
                val json = JSONObject()
                for ((name, time) in readLongTimes()) json.put(name, time)
                file(LONGS_FILE)?.writeText(json.toString())
            }
        }
    }
}
