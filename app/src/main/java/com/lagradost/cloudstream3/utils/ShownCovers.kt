package com.lagradost.cloudstream3.utils

import android.content.Context
import android.view.View
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The covers that were on screen when a tab was left. They are read again right after the start
 * of the app, so the tab opens with all of them. */
object ShownCovers {
    private const val WARM_MS = 5_000L

    private fun fileOf(context: Context, tab: String) =
        File(context.filesDir, "plus_shown_$tab.json")

    fun remember(tab: String, root: View) {
        if (PlusSettings.incognito) return
        val context = root.context.applicationContext ?: return
        val covers = Covers.on(root)
        if (covers.isEmpty()) return
        ioSafe {
            safe {
                val json = JSONArray()
                for (cover in covers) json.put(
                    JSONObject().put("url", cover.url).put("width", cover.width)
                        .put("height", cover.height)
                        .put("headers", cover.headers?.let { JSONObject(it) })
                )
                fileOf(context, tab).writeText(json.toString())
                KeptPictures.keep(context, tab, covers.map { it.url }, isOnly = true)
            }
        }
    }

    suspend fun warm(context: Context, tab: String) {
        val covers = safe {
            val file = fileOf(context, tab).takeIf { it.exists() } ?: return@safe null
            val json = JSONArray(file.readText())
            (0 until json.length()).map { index ->
                val cover = json.getJSONObject(index)
                val headers = cover.optJSONObject("headers")?.let { all ->
                    all.keys().asSequence().associateWith { all.getString(it) }
                }
                Covers.Cover(
                    cover.getString("url"), headers, cover.getInt("width"), cover.getInt("height")
                )
            }
        } ?: return
        Covers.prepareAll(context, covers, WARM_MS, isOnline = false)
    }
}
