package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.search.SavedSearch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Two things that are there without asking any site: what the homepage had the last time, and
 * everything for the next times it is loaded again. */
object NextVideos {
    private const val FILE = "plus_next_videos.json"

    /** What was on screen */
    private const val LAST_FILE = "plus_last_videos.json"
    private const val SAVED = 30

    /** So many reloads are ready before anybody asks for them */
    const val AHEAD = 5

    /** All but the next one, there is time to read them */
    private const val LATER_FILE = "plus_later_videos.json"

    /** @param page The last one that these are from
     * @param source What it was made from */
    class Row(
        val videos: List<SearchResponse>, val page: Int, val hasNext: Boolean,
        val source: Row? = null
    )

    /** The first one is the next */
    private val ready = HashMap<String, ArrayList<Row>>()
    private var isRead = false
    private var isLaterRead = false

    /** The rows that are on the homepage right now */
    @Volatile
    var current: (() -> Map<String, List<SearchResponse>>)? = null

    private fun file(name: String) = context?.let { File(it.filesDir, name) }

    private fun fitting(label: String, videos: List<SearchResponse>) =
        CustomHome.filterLength(label, HiddenVideos.filter(videos))

    private fun rowsOf(label: String) = ready.getOrPut(label) { ArrayList() }

    private fun readOnce() {
        if (isRead) return
        isRead = true
        for ((label, rows) in readRows(FILE)) rowsOf(label).addAll(0, rows)
    }

    private fun readAll() {
        readOnce()
        if (isLaterRead) return
        isLaterRead = true
        for ((label, rows) in readRows(LATER_FILE)) rowsOf(label) += rows
    }

    /** Everything about these videos was looked at, nothing of them may go away later */
    @Synchronized
    fun put(label: String, row: Row) {
        readAll()
        rowsOf(label) += row
    }

    /** Something may have been hidden since it was found, null if there is not enough left */
    private fun check(label: String, row: Row): Row? {
        val videos = fitting(label, row.videos)
        if (videos.size < minOf(START_VIDEOS, row.videos.size) || videos.isEmpty()) return null
        return Row(videos, row.page, row.hasNext, row)
    }

    private fun first(label: String): Row? {
        val rows = ready[label] ?: return null
        while (rows.isNotEmpty()) check(label, rows[0])?.let { return it } ?: rows.removeAt(0)
        return null
    }

    /** For the next time, null if there is nothing yet */
    @Synchronized
    fun peek(label: String): Row? {
        readOnce()
        return first(label) ?: run {
            readAll()
            first(label)
        }
    }

    /** All that are ready for this row, the next one first */
    @Synchronized
    fun all(label: String): List<Row> {
        readAll()
        first(label)
        return ready[label].orEmpty().toList()
    }

    /** It is on screen from now on */
    @Synchronized
    fun use(label: String, row: Row) {
        val target = row.source ?: return
        if (ready[label]?.remove(target) == true) return
        readAll()
        ready[label]?.remove(target)
    }

    @Synchronized
    fun take(label: String): Row? = peek(label)?.also { use(label, it) }

    @Synchronized
    fun save() {
        val rows = current?.invoke()?.takeIf { it.isNotEmpty() } ?: return
        safe {
            readAll()
            val names = rows.keys
            writeRows(FILE, names) { it.take(1) }
            writeRows(LATER_FILE, names) { it.drop(1) }
            write(LAST_FILE, names, read(LAST_FILE) + rows.filterValues { it.isNotEmpty() })
        }
    }

    private fun writeRows(name: String, labels: Set<String>, part: (List<Row>) -> List<Row>) {
        val json = JSONObject()
        for (label in labels) {
            val rows = part(ready[label].orEmpty())
                .mapNotNull { SavedSearch.cardsToJson(it.videos.take(SAVED)) }
            if (rows.isNotEmpty()) json.put(label, JSONArray(rows))
        }
        writeText(name, json.toString())
    }

    /** Drops stale cached cards pointing at local file: poster paths (e.g. old NoodleMagazine snapshots). */
    internal fun purgeStaleFilePosters(videos: List<SearchResponse>): List<SearchResponse> =
        videos.filterNot { it.posterUrl?.trim()?.startsWith("file:", ignoreCase = true) == true }

    private fun readRows(name: String): Map<String, List<Row>> = safe {
        val json = file(name)?.takeIf { it.exists() }?.let { JSONObject(it.readText()) }
            ?: return@safe emptyMap()
        json.keys().asSequence().associateWith { label ->
            // There was only one before
            val rows = json.optJSONArray(label) ?: JSONArray().put(json.getJSONObject(label))
            (0 until rows.length())
                .map { Row(purgeStaleFilePosters(SavedSearch.cardsFromJson(rows.getJSONObject(it))), 1, true) }
                .filter { it.videos.isNotEmpty() }
        }
    }.orEmpty()

    private fun write(
        name: String, labels: Set<String>, rows: Map<String, List<SearchResponse>>
    ) {
        val json = JSONObject()
        for ((label, videos) in rows)
            if (label in labels) json.put(label, SavedSearch.cardsToJson(videos.take(SAVED)) ?: continue)
        writeText(name, json.toString())
    }

    private fun writeText(name: String, text: String) {
        val file = file(name) ?: return
        val temp = File(file.path + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(file)) temp.delete()
    }

    private fun read(name: String): Map<String, List<SearchResponse>> = safe {
        val json = file(name)?.takeIf { it.exists() }?.let { JSONObject(it.readText()) }
            ?: return@safe emptyMap()
        json.keys().asSequence()
            .associateWith { purgeStaleFilePosters(SavedSearch.cardsFromJson(json.getJSONObject(it))) }
    }.orEmpty()

    /** For the start of the app: the homepage that was prepared, or what was there the last time.
     * Call [use] with those that are shown. */
    @Synchronized
    fun loadStart(names: Collection<String> = emptyList()): Map<String, Row> {
        readOnce()
        val rows = HashMap<String, Row>()
        for (label in ready.keys.toList()) first(label)?.let { rows[label] = it }
        if (names.isEmpty() || names.any { it !in rows }) {
            for ((label, videos) in read(LAST_FILE)) {
                if (label in rows) continue
                val fitting = fitting(label, videos)
                if (fitting.isNotEmpty()) rows[label] = Row(fitting, 1, true)
            }
        }
        return rows
    }
}
