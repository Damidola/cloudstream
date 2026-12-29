package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.search.MissingLengths
import com.lagradost.cloudstream3.ui.search.SavedSearch
import com.lagradost.cloudstream3.utils.ImageLoader.isPictureSaved
import com.lagradost.cloudstream3.utils.ImageLoader.preloadImage
import org.json.JSONObject
import java.io.File

/** A few videos for every row that were already loaded but never on screen. The next time they are
 * there at once, and it is still something new. */
object NextVideos {
    private const val FILE = "plus_next_videos.json"

    /** What was on screen, for rows without anything new */
    private const val LAST_FILE = "plus_last_videos.json"

    /** Some of them may be hidden until then */
    private const val COUNT = START_VIDEOS + 4
    private const val CANDIDATES = 20

    /** Enough for several times in a row, also if no site has answered in between */
    private const val STOCK = 40
    private val stock = HashMap<String, List<SearchResponse>>()

    /** Rows that were added since the homepage was loaded */
    private val picked = HashSet<String>()

    /** The rows that are on the homepage right now */
    @Volatile
    var current: (() -> Map<String, List<SearchResponse>>)? = null

    private fun file(name: String) = context?.let { File(it.filesDir, name) }

    private fun isSaved(video: SearchResponse) =
        video.posterUrl?.let { context?.isPictureSaved(it) } == true

    private fun fitting(label: String, videos: List<SearchResponse>) =
        CustomHome.filterLength(label, HiddenVideos.filter(videos))

    /** @param rows All videos of the rows */
    fun choose(rows: Map<String, List<SearchResponse>>): Map<String, List<SearchResponse>> =
        rows.mapValues { (label, videos) ->
            // Those with a cover that is already on the phone can be shown at once
            SeenVideos.split(fitting(label, videos)) { it.url }.first.take(CANDIDATES)
                .sortedByDescending(::isSaved).take(COUNT)
        }.filterValues { it.isNotEmpty() }

    /** For when the homepage is loaded again. Everything that was loaded but never on screen counts,
     * so that all rows can change at once without waiting for their sites.
     * @param rows What the homepage has right now
     * @param labels What it is going to have */
    @Synchronized
    fun take(
        rows: Map<String, List<SearchResponse>>, labels: Collection<String>
    ): Map<String, List<SearchResponse>> {
        val saved = read(FILE)
        for (label in labels) stock[label] = newOf(label, rows[label].orEmpty(), saved)
        stock.keys.retainAll(labels.toSet())
        picked.clear()
        return choose(stock)
    }

    private fun newOf(
        label: String, videos: List<SearchResponse>, saved: Map<String, List<SearchResponse>>
    ): List<SearchResponse> {
        val all = videos + stock[label].orEmpty() + saved[label].orEmpty()
        return SeenVideos.split(all.distinctBy { it.url }) { it.url }.first.take(STOCK)
    }

    /** What [take] is going to answer for a row
     * @param videos All that it has right now */
    @Synchronized
    fun peek(label: String, videos: List<SearchResponse>): List<SearchResponse> =
        choose(mapOf(label to newOf(label, videos, emptyMap()))).values.flatten()

    /** For a row that is not on the homepage yet */
    @Synchronized
    fun add(label: String, videos: List<SearchResponse>) {
        picked += label
        stock[label] = (videos + stock[label].orEmpty()).distinctBy { it.url }
    }

    @Synchronized
    fun hasNewRows(labels: Collection<String>) = labels.any { it in picked }

    /** Has the covers on the phone before they are needed
     * @param videos All of the row
     * @return False if there are not enough videos for the next time */
    fun preload(label: String, videos: List<SearchResponse>): Boolean {
        val next = choose(mapOf(label to videos.drop(START_VIDEOS))).values.flatten()
        for (video in next)
            context?.preloadImage(video.posterUrl ?: continue, video.posterHeaders)
        return next.size >= START_VIDEOS
    }

    @Synchronized
    fun save() {
        val rows = current?.invoke()?.takeIf { it.isNotEmpty() } ?: return
        safe {
            val chosen = choose(rows)
            // What is already there is still good if the app is closed before anything was loaded
            write(FILE, rows.keys, read(FILE) + chosen)
            val last = rows.mapValues { it.value.take(COUNT) }.filterValues { it.isNotEmpty() }
            write(LAST_FILE, rows.keys, read(LAST_FILE) + last)
            chosen.values.flatten().forEach(MissingLengths::check)
            for (video in chosen.values.flatten())
                context?.preloadImage(video.posterUrl ?: continue, video.posterHeaders)
        }
    }

    private fun write(
        name: String, labels: Set<String>, rows: Map<String, List<SearchResponse>>
    ) {
        val json = JSONObject()
        for ((label, videos) in rows)
            if (label in labels) json.put(label, SavedSearch.cardsToJson(videos) ?: continue)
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

    /** For the start of the app, when nothing is on screen. No row is empty if it had videos
     * before: without enough new ones it begins with those that were there the last time. */
    @Synchronized
    fun loadStart(): Map<String, List<SearchResponse>> {
        val next = if (CustomHome.isRandom) read(FILE) else emptyMap()
        val last = read(LAST_FILE)
        val new = choose(next)
        return (next.keys + last.keys).associateWith { label ->
            val old = fitting(label, last[label].orEmpty() + next[label].orEmpty())
            (new[label].orEmpty() + old).distinctBy { it.url }
                .sortedByDescending(::isSaved).take(COUNT)
        }.filterValues { it.isNotEmpty() }
    }
}
