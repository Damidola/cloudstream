package com.lagradost.cloudstream3.ui.history

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.search.SavedSearch
import com.lagradost.cloudstream3.ui.shorts.ShortsHistory
import com.lagradost.cloudstream3.ui.shorts.WatchHistory
import com.lagradost.cloudstream3.ui.shorts.WatchedLinks
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.PlusSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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
    private const val OLDER_FILE = "plus_shorts_older_watched.txt"
    private const val SHORTS_LIMIT = 5_000

    private class Short(
        val card: SearchResponse,
        var time: Long,
        var positionMs: Long,
    ) {
        val id = card.apiName + "\n" + card.url
        val keys = WatchedLinks.keysOf(card).distinct()
        @Volatile var serialized: String? = null
    }

    private val lock = Any()
    private val writing = Any()
    private val saveScheduled = AtomicBoolean(false)

    private var shorts: ArrayList<Short>? = null
    private val byId = HashMap<String, Short>()
    private val counts = HashMap<String, Int>()

    /** Older shorts that are no longer in the list stay out of the feed until the history is cleared */
    private val older = LinkedHashSet<String>()
    private var olderChanged = false

    /** Incognito videos are only remembered until the app is closed */
    private val secret = HashSet<String>()

    private var shortsChanged = false
    private var longTimes: HashMap<String, Long>? = null
    private var longsChanged = false

    data class Changes(
        val removed: Long = 0L,
        val cleared: Long = 0L,
        val added: Long = 0L,
        val deleted: Long = 0L,
    )

    @Volatile
    var changes = Changes()
        private set

    private fun key(card: SearchResponse) = card.apiName + "\n" + card.url

    private fun file(name: String) = context?.let { File(it.filesDir, name) }

    private fun index(item: Short) {
        byId[item.id] = item
        for (key in item.keys) counts[key] = (counts[key] ?: 0) + 1
    }

    private fun unindex(item: Short) {
        if (byId[item.id] === item) byId.remove(item.id)
        for (key in item.keys) {
            val count = (counts[key] ?: 0) - 1
            if (count > 0) counts[key] = count else counts.remove(key)
        }
    }

    private fun readShorts(): ArrayList<Short> = shorts ?: ArrayList<Short>().also { all ->
        val stored = file(SHORTS_FILE)
        if (stored?.exists() == true) {
            safe {
                val json = JSONArray(stored.readText())
                for (index in 0 until json.length()) {
                    val item = json.getJSONObject(index)
                    val card = SavedSearch.cardsFromJson(item).firstOrNull() ?: continue
                    val entry = Short(card, item.optLong("time"), item.optLong("pos"))
                    if (entry.id !in byId) {
                        all += entry
                        index(entry)
                    }
                }
            }
        } else {
            // What the feed already remembered, newest first, without a date
            for (card in ShortsHistory.all()) {
                val entry = Short(card, 0L, 0L)
                if (entry.id !in byId) {
                    all += entry
                    index(entry)
                }
            }
            // Save even an empty list, so that cleared history is never imported again
            if (stored != null) shortsChanged = true
        }
        safe {
            file(OLDER_FILE)?.takeIf { it.exists() }?.forEachLine {
                if (it.isNotBlank()) older += it
            }
        }
        shorts = all
    }

    private fun readLongTimes(): HashMap<String, Long> = longTimes ?: HashMap<String, Long>().also { all ->
        longTimes = all
        safe {
            val stored = file(LONGS_FILE)?.takeIf { it.exists() } ?: return@safe
            val json = JSONObject(stored.readText())
            for (name in json.keys()) all[name] = json.optLong(name)
        }
    }

    fun isShortWatched(card: SearchResponse): Boolean = synchronized(lock) {
        readShorts()
        val keys = WatchedLinks.keysOf(card)
        // Also quickly skipped videos and videos played outside of the feed
        keys.any { it in counts || it in older || it in secret } || card in WatchedLinks
    }

    internal fun addShort(
        card: SearchResponse, positionMs: Long, deletion: Long? = null,
        video: com.lagradost.cloudstream3.ui.shorts.ShortVideo? = null,
    ) = synchronized(lock) {
        // Deleted while this video was waiting to be remembered
        if (deletion != null && deletion != changes.deleted) return@synchronized
        if (PlusSettings.incognito) {
            secret += WatchedLinks.keysOf(card)
            return@synchronized
        }
        val all = readShorts()
        val old = byId[key(card)]
        if (old != null) {
            all.remove(old)
            unindex(old)
        }
        val item = Short(card, System.currentTimeMillis(), positionMs.coerceAtLeast(old?.positionMs ?: 0L))
        all.add(0, item)
        index(item)
        com.lagradost.cloudstream3.ui.stats.WatchMetadata.record(card, video)
        while (all.size > SHORTS_LIMIT) {
            val last = all.removeAt(all.lastIndex)
            unindex(last)
            older += last.keys
            olderChanged = true
        }
        shortsChanged = true
        changes = changes.copy(added = changes.added + 1)
    }

    internal fun updateShort(
        card: SearchResponse, positionMs: Long,
        video: com.lagradost.cloudstream3.ui.shorts.ShortVideo? = null,
    ) = synchronized(lock) {
        if (PlusSettings.incognito) return@synchronized
        readShorts()
        val item = byId[key(card)] ?: return@synchronized
        if (video != null) com.lagradost.cloudstream3.ui.stats.WatchMetadata.record(card, video)
        if (positionMs <= 0L) return@synchronized
        if (item.positionMs == positionMs) return@synchronized
        item.positionMs = positionMs
        item.serialized = null
        shortsChanged = true
    }

    fun noteLong(card: SearchResponse, response: com.lagradost.cloudstream3.LoadResponse? = null) = synchronized(lock) {
        if (PlusSettings.incognito) return@synchronized
        readLongTimes()[key(card)] = System.currentTimeMillis()
        com.lagradost.cloudstream3.ui.stats.WatchMetadata.record(card, response=response)
        longsChanged = true
    }

    /** Remove details of videos that are neither in the history nor liked */
    private fun forgetUnusedMetadata() {
        val keep = byId.keys.toHashSet()
        readShorts()
        ShortsHistory.all().forEach { keep += key(it) }
        WatchHistory.all().forEach { keep += key(it) }
        readLongTimes().keys.forEach { keep += it }
        com.lagradost.cloudstream3.ui.shorts.LikedVideos.all().forEach {
            keep += com.lagradost.cloudstream3.ui.stats.WatchMetadata.key(it.apiName, it.url)
        }
        com.lagradost.cloudstream3.ui.stats.WatchMetadata.removeIf { it !in keep }
    }

    fun shorts(): List<HistoryEntry> = synchronized(lock) {
        readShorts().map { item ->
            val time = if (item.time > 0L) item.time else storedTime(item.card)
            HistoryEntry(item.card, time, item.positionMs)
        }
    }

    /** A date that was stored elsewhere for this video, 0 if there is none */
    private fun storedTime(card: SearchResponse): Long {
        val id = com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl(card.url, card.apiName)
        return DataStoreHelper.getLastWatched(id)?.updateTime?.takeIf { it > 0L } ?: 0L
    }

    fun longs(): List<HistoryEntry> = synchronized(lock) {
        readShorts()
        val shortsKeys = byId.keys.toHashSet()
        ShortsHistory.all().forEach { shortsKeys += key(it) }
        val times = readLongTimes()
        return@synchronized WatchHistory.all().filter { key(it) !in shortsKeys }.map { card ->
            val id = com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl(card.url, card.apiName)
            val resume = DataStoreHelper.getLastWatched(id)
            val pos = DataStoreHelper.getViewPos(resume?.episodeId ?: id)
                ?: DataStoreHelper.getViewPos(id)
            val time = times[key(card)] ?: resume?.updateTime ?: 0L
            HistoryEntry(card, time, pos?.position ?: 0L)
        }
    }

    fun removeShort(card: SearchResponse) {
        synchronized(lock) {
            val all = readShorts()
            // The feed treats the same address or a long name on other sites as the same video
            val forgotten = WatchedLinks.keysOf(card).toHashSet()
            val removed = ArrayList<SearchResponse>()
            val kept = ArrayList<Short>()
            val selected = key(card)
            for (item in all) {
                if (item.id == selected || item.keys.any { it in forgotten }) {
                    removed += item.card
                    forgotten += item.keys
                    unindex(item)
                } else kept += item
            }
            all.clear()
            all.addAll(kept)
            if (older.removeAll(forgotten)) olderChanged = true
            secret.removeAll(forgotten)

            val ids = removed.mapTo(HashSet()) { key(it) }
            ids += key(card)
            ShortsHistory.retain { key(it) !in ids }
            WatchHistory.retain { key(it) !in ids }
            readLongTimes().keys.removeAll(ids)
            forgetUnusedMetadata()
            shortsChanged = true
            WatchedLinks.removeKeys(forgotten)
            changes = changes.copy(removed = changes.removed + 1, deleted = changes.deleted + 1)
            HistoryFragment.invalidateCache()
        }
        save()
    }

    fun removeLong(card: SearchResponse) {
        synchronized(lock) {
            val id = key(card)
            WatchHistory.retain { key(it) != id }
            readLongTimes().remove(id)
            forgetUnusedMetadata()
            longsChanged = true
            HistoryFragment.invalidateCache()
        }
        save()
    }

    fun clearShorts(saveAsync: Boolean = false) {
        synchronized(lock) {
            readShorts()
            val ids = byId.keys.toHashSet()
            ShortsHistory.all().forEach { ids += key(it) }
            shorts?.clear()
            byId.clear()
            counts.clear()
            older.clear()
            olderChanged = true
            secret.clear()

            // Otherwise the cleared shorts would appear under Longs
            ShortsHistory.clear()
            WatchHistory.retain { key(it) !in ids }
            readLongTimes().keys.removeAll(ids)
            longsChanged = true
            shortsChanged = true

            // The previous versions of the feed used this list as well
            WatchedLinks.clear()
            com.lagradost.cloudstream3.ui.shorts.SeenMedia.clear()
            PlusSettings.shortsLast = null
            forgetUnusedMetadata()
            changes = changes.copy(
                cleared = changes.cleared + 1,
                removed = changes.removed + 1,
                deleted = changes.deleted + 1,
            )
            HistoryFragment.invalidateCache()
        }
        if (saveAsync) saveLater() else save()
    }

    fun clearLongs() {
        synchronized(lock) {
            readShorts()
            val shortsKeys = byId.keys.toHashSet()
            ShortsHistory.all().forEach { shortsKeys += key(it) }
            WatchHistory.retain { key(it) in shortsKeys }
            readLongTimes().keys.removeAll { it !in shortsKeys }
            forgetUnusedMetadata()
            longsChanged = true
            HistoryFragment.invalidateCache()
        }
        save()
    }

    /** Several changes in a row are written once, without holding up the feed */
    fun saveLater() {
        if (saveScheduled.compareAndSet(false, true)) {
            ioSafe {
                saveScheduled.set(false)
                save()
            }
        }
    }

    fun save() = synchronized(writing) {
        class Snapshot(
            val shorts: List<Short>?,
            val older: List<String>?,
            val longs: Map<String, Long>?,
        )
        val snapshot = synchronized(lock) {
            val result = Snapshot(
                if (shortsChanged) readShorts().toList() else null,
                if (olderChanged) older.toList() else null,
                if (longsChanged) readLongTimes().toMap() else null,
            )
            shortsChanged = false
            olderChanged = false
            longsChanged = false
            result
        }
        com.lagradost.cloudstream3.ui.stats.WatchMetadata.save()
        safe {
            snapshot.older?.let { write(OLDER_FILE, it.joinToString("\n", postfix = "\n")) }
            snapshot.shorts?.let { all ->
                val out = StringBuilder("[")
                for (item in all) {
                    var one = item.serialized
                    if (one == null) {
                        val (time, pos) = synchronized(lock) { item.time to item.positionMs }
                        val json = SavedSearch.cardsToJson(listOf(item.card)) ?: continue
                        json.put("time", time).put("pos", pos)
                        one = json.toString()
                        synchronized(lock) {
                            if (item.time == time && item.positionMs == pos) item.serialized = one
                        }
                    }
                    if (out.length > 1) out.append(',')
                    out.append(one)
                }
                out.append(']')
                write(SHORTS_FILE, out.toString())
            }
            snapshot.longs?.let { times ->
                val json = JSONObject()
                for ((name, time) in times) json.put(name, time)
                write(LONGS_FILE, json.toString())
            }
        }
        Unit
    }

    private fun write(name: String, text: String) {
        val target = file(name) ?: return
        val temporary = File(target.parentFile, "$name.tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(target)) {
            target.writeText(text)
            temporary.delete()
        }
    }
}
