package com.lagradost.cloudstream3.utils

import androidx.annotation.StringRes
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.WatchType
import org.json.JSONObject
import java.net.URI

/** The saved videos in a copy of the normal CloudStream, or in one of our own. It writes every value as text to
 * "datastore" / "_String", and all of them begin with the number of the profile. */
object OldBackup {
    /** @param isPicked If nobody has to look for these, as they were saved on purpose */
    enum class SavedList(@StringRes val label: Int, val isPicked: Boolean = true) {
        WATCHING(R.string.watching_list_old),
        PLAN(R.string.type_plan_to_watch),
        FAVORITES(R.string.favorites_list_name),
        SUBSCRIBED(R.string.subscription_list_name),
        CONTINUE(R.string.continue_watching),
        COMPLETED(R.string.type_completed),
        ON_HOLD(R.string.type_on_hold),
        DROPPED(R.string.type_dropped),

        // Only in our own copies
        LIKED(R.string.type_tiktok, false),

        /** Everything that was played and is in no other list */
        HISTORY(R.string.watching_history, false),
        HIDDEN(R.string.type_hidden, false)
    }

    private const val LIKED_FOLDER = "plus_liked_videos"

    private val states = mapOf(
        WatchType.WATCHING to SavedList.WATCHING, WatchType.PLANTOWATCH to SavedList.PLAN,
        WatchType.COMPLETED to SavedList.COMPLETED, WatchType.ONHOLD to SavedList.ON_HOLD,
        WatchType.DROPPED to SavedList.DROPPED, WatchType.HIDDEN to SavedList.HIDDEN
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
                    add(
                        list, id, json("$profile/$RESULT_WATCH_STATE_DATA/$id")
                            ?: json("$DOWNLOAD_HEADER_CACHE/$id")?.let { videoOf(it, 0) }
                    )
                }

                LIKED_FOLDER -> add(SavedList.LIKED, id, json(key))

                RESULT_FAVORITES_STATE_DATA -> add(SavedList.FAVORITES, id, json(key)?.apply {
                    put("bookmarkedTime", optLong("favoritesTime"))
                    remove("favoritesTime")
                })

                RESULT_SUBSCRIBED_STATE_DATA -> add(SavedList.SUBSCRIBED, id, json(key)?.apply {
                    put("bookmarkedTime", optLong("subscribedTime"))
                })

                RESULT_RESUME_WATCHING, RESULT_RESUME_WATCHING_OLD -> {
                    val time = json(key)?.optLong("updateTime") ?: continue
                    val header = json("$DOWNLOAD_HEADER_CACHE/$id")
                        ?: json("$DOWNLOAD_HEADER_CACHE_BACKUP/$id")
                    add(SavedList.CONTINUE, id, header?.let { videoOf(it, time) })
                }
            }
        }

        // Every list has only what is not in one before it
        val known = HashSet<String>()
        fun keyOf(video: JSONObject) = video.optString("url").substringAfter("://").trimEnd('/')
        for (videos in lists.values) videos.values.removeAll { !known.add(keyOf(it)) }
        for ((key, _) in saved) {
            val folder = key.substringBefore('/')
            if (folder != DOWNLOAD_HEADER_CACHE && folder != DOWNLOAD_HEADER_CACHE_BACKUP) continue
            val header = json(key) ?: continue
            val video = videoOf(header, header.optLong("cacheTime"))
            if (known.add(keyOf(video))) add(SavedList.HISTORY, key.substringAfter('/'), video)
        }
        return lists.filterValues { it.isNotEmpty() }
    }

    private fun videoOf(header: JSONObject, time: Long) = JSONObject()
        .put("bookmarkedTime", time).put("latestUpdatedTime", time)
        .put("name", header.optString("name")).put("url", header.optString("url"))
        .put("apiName", header.optString("apiName")).put("type", header.opt("type"))
        .put("posterUrl", header.opt("poster"))

    /** Something of another version may be missing, that must not lose the video */
    fun bookmarkOf(video: JSONObject, id: Int): DataStoreHelper.BookmarkedData {
        fun text(key: String) =
            if (video.isNull(key)) null else video.optString(key).ifBlank { null }

        val headers = video.optJSONObject("posterHeaders")
        val time = video.optLong("bookmarkedTime")
        return DataStoreHelper.BookmarkedData(
            bookmarkedTime = time, id = id,
            latestUpdatedTime = video.optLong("latestUpdatedTime", time),
            name = video.optString("name"), url = video.optString("url"),
            apiName = video.optString("apiName"),
            type = TvType.entries.find { it.name == text("type") } ?: TvType.NSFW,
            posterUrl = text("posterUrl"), year = video.optInt("year").takeIf { it > 0 },
            posterHeaders = headers?.keys()?.asSequence()?.associateWith { headers.optString(it) }
        )
    }

    private fun hostOf(url: String) =
        runCatching { URI(url).host }.getOrNull()?.removePrefix("www.")

    /** Without everything that changes when a site moves: "www.site2.com" and "1. Site" */
    private fun brandOf(host: String) = host.split('.').dropLast(1).lastOrNull().orEmpty()
        .lowercase().trimEnd { it.isDigit() }

    private fun plainName(name: String) = name.replace(Regex("""^\d+\.\s*"""), "").lowercase()
        .substringBefore('.').filter { it.isLetterOrDigit() }.trimEnd { it.isDigit() }

    /** The same site may have another name or address here, then the video could not be opened
     * @param sites Name and address of everything that is installed
     * @return False if there is nothing that can open it */
    fun useNamesOf(sites: List<Pair<String, String>>, video: JSONObject): Boolean {
        val name = video.optString("apiName")
        if (sites.any { it.first == name }) return true
        val url = video.optString("url")
        val host = hostOf(url) ?: return false
        sites.firstOrNull { hostOf(it.second) == host }?.let {
            video.put("apiName", it.first)
            return true
        }
        val names = setOf(brandOf(host), plainName(name)).filter { it.length > 2 }
        val (site, address) = sites.firstOrNull { (site, address) ->
            hostOf(address)?.let { brandOf(it) } in names || plainName(site) in names
        } ?: return false
        video.put("apiName", site)
        // The old address may be gone
        video.put("url", address.trimEnd('/') + "/" + url.substringAfter("://").substringAfter('/', ""))
        return true
    }
}
