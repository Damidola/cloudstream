package com.lagradost.cloudstream3.utils

import androidx.annotation.StringRes
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.WatchType
import org.json.JSONObject
import java.net.URI

/** The saved videos in a copy of the normal CloudStream. It writes every value as text to
 * "datastore" / "_String", and all of them begin with the number of the profile. */
object OldBackup {
    /** @param target Where the videos are put here */
    enum class SavedList(@StringRes val label: Int, val target: WatchType) {
        WATCHING(R.string.watching_list_old, WatchType.WATCHING),
        CONTINUE(R.string.continue_watching, WatchType.WATCHING),
        FAVORITES(R.string.favorites_list_name, WatchType.WATCHING),
        PLAN(R.string.type_plan_to_watch, WatchType.PLANTOWATCH),
        COMPLETED(R.string.type_completed, WatchType.COMPLETED),
        ON_HOLD(R.string.type_on_hold, WatchType.ONHOLD),
        DROPPED(R.string.type_dropped, WatchType.DROPPED)
    }

    private val states = mapOf(
        WatchType.WATCHING to SavedList.WATCHING, WatchType.PLANTOWATCH to SavedList.PLAN,
        WatchType.COMPLETED to SavedList.COMPLETED, WatchType.ONHOLD to SavedList.ON_HOLD,
        WatchType.DROPPED to SavedList.DROPPED
    )

    private val path = Regex("""([^/]+)/([a-z_0-9]+)/(-?\d+)""")

    /** Everything that was saved as text or as a number, by its key */
    fun valuesOf(text: String): Map<String, String> {
        val store = JSONObject(text.trimStart('\uFEFF')).getJSONObject("datastore")
        return listOf("_Int", "_String").mapNotNull { store.optJSONObject(it) }.flatMap { values ->
            values.keys().asSequence().map { it to values.get(it).toString() }
        }.toMap()
    }

    /** Of all profiles, as the videos do not have to be in the one that was used last
     * @return Ids and the videos in the form of our own bookmarks, without empty lists */
    fun read(saved: Map<String, String>): Map<SavedList, Map<String, JSONObject>> {
        val lists = sortedMapOf<SavedList, MutableMap<String, JSONObject>>()
        fun add(list: SavedList, id: String, video: JSONObject?) {
            if (video == null || video.optString("url").isEmpty()) return
            lists.getOrPut(list) { LinkedHashMap() }.putIfAbsent(id, video)
        }

        fun json(key: String) = saved[key]?.let { runCatching { JSONObject(it) }.getOrNull() }
        for ((key, value) in saved) {
            val (profile, folder, id) = path.matchEntire(key)?.destructured ?: continue
            when (folder) {
                RESULT_WATCH_STATE -> {
                    val state = value.trim('"').toIntOrNull() ?: continue
                    val list = states.entries.find { it.key.internalId == state }?.value ?: continue
                    add(list, id, json("$profile/$RESULT_WATCH_STATE_DATA/$id"))
                }

                RESULT_FAVORITES_STATE_DATA -> add(SavedList.FAVORITES, id, json(key)?.apply {
                    put("bookmarkedTime", optLong("favoritesTime"))
                    remove("favoritesTime")
                })

                RESULT_RESUME_WATCHING, RESULT_RESUME_WATCHING_OLD -> {
                    val time = json(key)?.optLong("updateTime") ?: continue
                    val header = json("$DOWNLOAD_HEADER_CACHE/$id")
                        ?: json("$DOWNLOAD_HEADER_CACHE_BACKUP/$id") ?: continue
                    add(
                        SavedList.CONTINUE, id, JSONObject().put("bookmarkedTime", time)
                            .put("id", id.toLong()).put("latestUpdatedTime", time)
                            .put("name", header.optString("name"))
                            .put("url", header.optString("url"))
                            .put("apiName", header.optString("apiName"))
                            .put("type", header.opt("type") ?: JSONObject.NULL)
                            .put("posterUrl", header.opt("poster") ?: JSONObject.NULL)
                            .put("year", JSONObject.NULL)
                    )
                }
            }
        }
        return lists
    }

    private fun hostOf(url: String) =
        runCatching { URI(url).host }.getOrNull()?.removePrefix("www.")

    /** The same site may have another name here, then the video could not be opened
     * @param sites Name and address of everything that is installed */
    fun useNamesOf(sites: List<Pair<String, String>>, video: JSONObject) {
        if (sites.any { it.first == video.optString("apiName") }) return
        val host = hostOf(video.optString("url")) ?: return
        sites.firstOrNull { hostOf(it.second) == host }?.let { video.put("apiName", it.first) }
    }
}
