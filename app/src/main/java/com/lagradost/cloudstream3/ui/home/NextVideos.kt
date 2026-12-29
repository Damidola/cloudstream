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

    /** One of them may be hidden until then */
    private const val COUNT = START_VIDEOS + 2
    private const val CANDIDATES = 20

    /** The rows that are on the homepage right now */
    @Volatile
    var current: (() -> Map<String, List<SearchResponse>>)? = null

    private fun file() = context?.let { File(it.filesDir, FILE) }

    /** @param rows All videos of the rows */
    fun choose(rows: Map<String, List<SearchResponse>>): Map<String, List<SearchResponse>> =
        rows.mapValues { (label, videos) ->
            val fitting = CustomHome.filterLength(label, HiddenVideos.filter(videos))
            // Those with a cover that is already on the phone can be shown at once
            SeenVideos.split(fitting) { it.url }.first.take(CANDIDATES)
                .sortedByDescending { video ->
                    video.posterUrl?.let { context?.isPictureSaved(it) } == true
                }.take(COUNT)
        }.filterValues { it.isNotEmpty() }

    @Synchronized
    fun save() {
        val rows = current?.invoke()?.takeIf { it.isNotEmpty() } ?: return
        safe {
            val chosen = choose(rows)
            // What is already there is still good if the app is closed before anything was loaded
            val all = read() + chosen
            val json = JSONObject()
            for ((label, videos) in all)
                if (label in rows) json.put(label, SavedSearch.cardsToJson(videos) ?: continue)
            val file = file() ?: return@safe
            val temp = File(file.path + ".tmp")
            temp.writeText(json.toString())
            if (!temp.renameTo(file)) temp.delete()
            chosen.values.flatten().forEach(MissingLengths::check)
            for (video in chosen.values.flatten())
                context?.preloadImage(video.posterUrl ?: continue, video.posterHeaders)
        }
    }

    private fun read(): Map<String, List<SearchResponse>> = safe {
        val json = file()?.takeIf { it.exists() }?.let { JSONObject(it.readText()) }
            ?: return@safe emptyMap()
        json.keys().asSequence()
            .associateWith { SavedSearch.cardsFromJson(json.getJSONObject(it)) }
    }.orEmpty()

    @Synchronized
    fun load(): Map<String, List<SearchResponse>> = choose(read())
}
