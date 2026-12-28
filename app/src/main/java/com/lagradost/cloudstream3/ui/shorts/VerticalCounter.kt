package com.lagradost.cloudstream3.ui.shorts

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import org.json.JSONArray
import org.json.JSONObject

/** How many vertical videos every site had until now. No site tells it, so only the videos count
 * that were looked at for the feed. */
object VerticalCounter {
    private const val KEY = "plus_shorts_vertical_count"
    private const val LIMIT = 5000

    /** @param vertical How many of the [checked] videos were vertical */
    data class Count(val vertical: Int, val checked: Int)

    private class Site {
        val vertical = LinkedHashSet<Int>()
        val other = LinkedHashSet<Int>()
    }

    private var sites: HashMap<String, Site>? = null
    private var isChanged = false

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    private fun read(): HashMap<String, Site> = sites ?: HashMap<String, Site>().also { all ->
        sites = all
        safe {
            val json = JSONObject(preferences?.getString(KEY, null) ?: return@safe)
            for (name in json.keys()) {
                val lists = json.getJSONArray(name)
                all[name] = Site().apply {
                    read(lists.getJSONArray(0), vertical)
                    read(lists.getJSONArray(1), other)
                }
            }
        }
    }

    private fun read(from: JSONArray, to: MutableSet<Int>) {
        for (index in 0 until from.length()) to += from.getInt(index)
    }

    @Synchronized
    fun add(site: String, url: String, isVertical: Boolean) {
        val entry = read().getOrPut(site) { Site() }
        val list = if (isVertical) entry.vertical else entry.other
        if (list.size < LIMIT && list.add(url.hashCode())) isChanged = true
    }

    @Synchronized
    fun of(site: String): Count? =
        read()[site]?.let { Count(it.vertical.size, it.vertical.size + it.other.size) }

    @Synchronized
    fun save() {
        if (!isChanged) return
        isChanged = false
        val json = JSONObject()
        for ((name, site) in read())
            json.put(name, JSONArray().put(JSONArray(site.vertical)).put(JSONArray(site.other)))
        preferences?.edit { putString(KEY, json.toString()) }
    }
}
