package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.search.SavedSearch
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.PlusSettings
import org.json.JSONArray
import java.io.File

/** The last videos that were watched in the feed, to find one of them again */
object ShortsHistory : VideoHistory("plus_feed_history.json", 200)

/** Those of the feed and all others */
object WatchHistory : VideoHistory("plus_watch_history.json", 500)

/** Everything that was on screen in the feed or played outside of it. None of it comes again in the
 * feed until this is cleared. Written after every video, so it does not matter how the app ends. */
object WatchedLinks {
    private const val FILE = "plus_watched_links.txt"
    private const val MAX = 30_000

    /** So many are also in the settings, which are a part of the backup */
    private const val SAVED = 5_000

    /** Shorter names are the same for different videos */
    private const val MIN_NAME = 15

    private val file get() = context?.let { File(it.filesDir, FILE) }

    /** The last one is the newest */
    private val keys: LinkedHashSet<String> by lazy {
        val all = LinkedHashSet<String>()
        PlusSettings.shortsWatched.mapTo(all) { keyOf(it) }
        safe { file?.takeIf { it.exists() }?.forEachLine { if (it.isNotBlank()) all += it } }
        all
    }

    /** Only until the app is closed */
    private val secret = HashSet<String>()
    private val unsaved = ArrayList<String>()
    private val writing = Any()

    /** The address of a site changes now and then */
    private fun keyOf(url: String) = if (url.startsWith("t:")) url
    else url.substringAfter("://").removePrefix("www.").substringBefore('#').trimEnd('/')

    /** The same video is on many sites, mostly with the same name */
    private fun nameOf(card: SearchResponse): String? =
        card.name.lowercase().filter { it.isLetterOrDigit() }.takeIf { it.length >= MIN_NAME }
            ?.let { "t:" + it.hashCode().toUInt().toString(36) + it.length }

    fun keysOf(card: SearchResponse): List<String> = listOfNotNull(keyOf(card.url), nameOf(card))

    @Synchronized
    operator fun contains(card: SearchResponse) = keysOf(card).any { it in keys || it in secret }

    fun add(card: SearchResponse) {
        synchronized(this) {
            for (key in keysOf(card)) {
                if (PlusSettings.incognito) secret += key
                else if (keys.add(key)) unsaved += key
            }
            if (unsaved.isEmpty()) return
        }
        ioSafe { write() }
    }

    private fun write() = synchronized(writing) {
        val file = file ?: return@synchronized
        val (all, new) = synchronized(this) {
            val isFirst = !file.exists()
            if (keys.size > MAX) keys.toList().take(keys.size - MAX * 3 / 4).forEach { keys -= it }
                .also { file.delete() }
            val new = unsaved.toList()
            unsaved.clear()
            (if (isFirst || !file.exists()) keys.toList() else null) to new
        }
        safe {
            if (all != null) file.writeText(all.joinToString("\n", postfix = "\n"))
            else if (new.isNotEmpty()) file.appendText(new.joinToString("\n", postfix = "\n"))
        }
        Unit
    }

    fun save() {
        PlusSettings.shortsWatched = synchronized(this) { keys.toList().takeLast(SAVED) }
    }

    fun removeKeys(remove: Set<String>) {
        synchronized(this) {
            keys.removeAll(remove)
            secret.removeAll(remove)
            unsaved.removeAll(remove)
        }
        ioSafe {
            synchronized(writing) {
                val all = synchronized(this) { keys.toList() }
                safe { file?.writeText(all.joinToString("\n", postfix = "\n")) }
            }
            save()
        }
    }

    fun clear() {
        synchronized(this) {
            keys.clear()
            secret.clear()
            unsaved.clear()
        }
        ioSafe {
            synchronized(writing) { file?.delete() }
            save()
        }
    }
}

/** Media ids of the shorts that were shown, so that the same video posted again under another
 * id or title is not shown again, also after the app was closed */
object SeenMedia {
    private const val FILE = "plus_seen_media.txt"
    private const val MAX = 20_000
    private val file get() = context?.let { File(it.filesDir, FILE) }
    private val keys: LinkedHashSet<String> by lazy {
        val all = LinkedHashSet<String>()
        safe { file?.takeIf { it.exists() }?.forEachLine { if (it.isNotBlank()) all += it } }
        all
    }
    private val secret = HashSet<String>()
    private val unsaved = ArrayList<String>()
    private val writing = Any()

    /** Null if the plugin does not know which video it is */
    fun keyOf(card: SearchResponse): String? =
        com.lagradost.cloudstream3.plugins.PluginExtras.shortsInfo(card.apiName, card.url)?.media
            ?.takeIf { it.isNotBlank() }?.let { "m:$it" }

    @Synchronized
    operator fun contains(key: String) = key in keys || key in secret

    fun add(key: String?) {
        if (key == null) return
        synchronized(this) {
            if (PlusSettings.incognito) { secret += key; return }
            if (!keys.add(key)) return
            unsaved += key
        }
        ioSafe { write() }
    }

    private fun write() = synchronized(writing) {
        val file = file ?: return@synchronized
        val lines = synchronized(this) {
            if (keys.size > MAX) keys.toList().take(keys.size - MAX * 3 / 4).forEach { keys -= it }
            val out = unsaved.toList()
            unsaved.clear()
            out
        }
        safe { file.appendText(lines.joinToString("\n", postfix = "\n")) }
    }

    fun clear() {
        synchronized(this) { keys.clear(); secret.clear(); unsaved.clear() }
        ioSafe { synchronized(writing) { file?.delete() } }
    }
}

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
        if (PlusSettings.incognito) return
        val all = read()
        all.removeAll { it.url == card.url && it.apiName == card.apiName }
        all.add(0, card)
        while (all.size > limit) all.removeAt(all.lastIndex)
        isChanged = true
    }

    /** Also in incognito, as only what is already there stays */
    @Synchronized
    fun retain(keep: (SearchResponse) -> Boolean) {
        if (read().removeAll { !keep(it) }) {
            isChanged = true
            save()
        }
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
