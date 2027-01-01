package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.search.SavedSearch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lightweight app-private disk snapshot of the last rendered Home feed.
 * Stored in [filesDir] (not cacheDir, and not keyed to versionCode) so cold starts
 * and app updates hydrate the real Home screen in <50ms before PluginManager loads dexes.
 */
object HomeDiskSnapshot {
    const val FILE_NAME = "plus_home_snapshot.json"
    private const val MAX_ROWS = 20
    private const val MAX_CARDS_PER_ROW = 24

    data class RowSnapshot(
        val name: String,
        val isHorizontalImages: Boolean,
        val videos: List<SearchResponse>,
    )

    data class Snapshot(
        val apiName: String,
        val rows: List<RowSnapshot>,
    )

    fun serialize(snapshot: Snapshot): String {
        val root = JSONObject()
        root.put("apiName", snapshot.apiName)
        val rowsArr = JSONArray()
        for (row in snapshot.rows.take(MAX_ROWS)) {
            if (row.videos.isEmpty()) continue
            val cardsJson = SavedSearch.cardsToJson(row.videos.take(MAX_CARDS_PER_ROW)) ?: continue
            rowsArr.put(
                JSONObject()
                    .put("name", row.name)
                    .put("horizontal", row.isHorizontalImages)
                    .put("cards", cardsJson)
            )
        }
        root.put("rows", rowsArr)
        return root.toString()
    }

    fun deserialize(raw: String?): Snapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(raw)
            val apiName = root.optString("apiName", "").ifBlank { return@runCatching null }
            val rowsArr = root.optJSONArray("rows") ?: return@runCatching null
            val rows = ArrayList<RowSnapshot>(rowsArr.length())
            for (i in 0 until rowsArr.length()) {
                val obj = rowsArr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").ifBlank { continue }
                val horizontal = obj.optBoolean("horizontal", false)
                val cardsObj = obj.optJSONObject("cards") ?: continue
                val videos = NextVideos.purgeStaleFilePosters(SavedSearch.cardsFromJson(cardsObj))
                if (videos.isNotEmpty()) {
                    rows += RowSnapshot(name, horizontal, videos)
                }
            }
            if (rows.isEmpty()) null else Snapshot(apiName, rows)
        }.getOrNull()
    }

    @Synchronized
    fun save(filesDir: File?, apiName: String?, lists: Collection<HomePageList>) {
        if (filesDir == null || apiName.isNullOrBlank()) return
        val nonEmpty = lists.mapNotNull { list ->
            val clean = NextVideos.purgeStaleFilePosters(list.list)
            if (clean.isEmpty()) null else RowSnapshot(list.name, list.isHorizontalImages, clean)
        }
        if (nonEmpty.isEmpty()) return
        runCatching {
            if (!filesDir.exists()) filesDir.mkdirs()
            val target = File(filesDir, FILE_NAME)
            val tmp = File(filesDir, "$FILE_NAME.tmp")
            tmp.writeText(serialize(Snapshot(apiName, nonEmpty)))
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }

    @Synchronized
    fun load(filesDir: File?): Snapshot? {
        if (filesDir == null) return null
        val file = File(filesDir, FILE_NAME)
        if (!file.exists() || file.length() == 0L) return null
        return runCatching { deserialize(file.readText()) }.getOrNull()
    }
}
