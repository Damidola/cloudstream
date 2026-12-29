package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.search.SavedSearch
import org.json.JSONObject
import java.io.File

/** Two things that are there without asking any site: what the homepage had the last time, and
 * everything for the next time it is loaded again. */
object NextVideos {
    private const val FILE = "plus_next_videos.json"

    /** What was on screen */
    private const val LAST_FILE = "plus_last_videos.json"
    private const val SAVED = 30

    /** @param page The last one that these are from */
    class Row(val videos: List<SearchResponse>, val page: Int, val hasNext: Boolean)

    private val ready = HashMap<String, Row>()
    private var isRead = false

    /** The rows that are on the homepage right now */
    @Volatile
    var current: (() -> Map<String, List<SearchResponse>>)? = null

    private fun file(name: String) = context?.let { File(it.filesDir, name) }

    private fun fitting(label: String, videos: List<SearchResponse>) =
        CustomHome.filterLength(label, HiddenVideos.filter(videos))

    private fun readOnce() {
        if (isRead) return
        isRead = true
        for ((label, videos) in read(FILE)) ready.getOrPut(label) { Row(videos, 1, true) }
    }

    /** Everything about these videos was looked at, nothing of them may go away later */
    @Synchronized
    fun put(label: String, row: Row) {
        readOnce()
        ready[label] = row
    }

    /** For the next time, null if the row does not have enough */
    @Synchronized
    fun peek(label: String): Row? {
        readOnce()
        val row = ready[label] ?: return null
        // Something may have been hidden since then
        val videos = fitting(label, row.videos)
        if (videos.size < minOf(START_VIDEOS, row.videos.size) || videos.isEmpty()) return null
        return Row(videos, row.page, row.hasNext)
    }

    /** They are on screen from now on */
    @Synchronized
    fun take(label: String): Row? = peek(label)?.also { ready -= label }

    @Synchronized
    fun save() {
        val rows = current?.invoke()?.takeIf { it.isNotEmpty() } ?: return
        safe {
            readOnce()
            write(FILE, rows.keys, ready.mapValues { it.value.videos })
            write(LAST_FILE, rows.keys, read(LAST_FILE) + rows.filterValues { it.isNotEmpty() })
        }
    }

    private fun write(
        name: String, labels: Set<String>, rows: Map<String, List<SearchResponse>>
    ) {
        val json = JSONObject()
        for ((label, videos) in rows)
            if (label in labels) json.put(label, SavedSearch.cardsToJson(videos.take(SAVED)) ?: continue)
        val file = file(name) ?: return
        val temp = File(file.path + ".tmp")
        temp.writeText(json.toString())
        if (!temp.renameTo(file)) temp.delete()
    }

    private fun read(name: String): Map<String, List<SearchResponse>> = safe {
        val json = file(name)?.takeIf { it.exists() }?.let { JSONObject(it.readText()) }
            ?: return@safe emptyMap()
        json.keys().asSequence()
            .associateWith { SavedSearch.cardsFromJson(json.getJSONObject(it)) }
    }.orEmpty()

    /** For the start of the app: exactly what was there the last time, in the same order */
    @Synchronized
    fun loadStart(): Map<String, List<SearchResponse>> =
        read(LAST_FILE).mapValues { (label, videos) -> fitting(label, videos) }
            .filterValues { it.isNotEmpty() }
}
