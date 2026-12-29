package com.lagradost.cloudstream3.ui.shorts

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.home.SiteCategories
import org.json.JSONArray
import org.json.JSONObject

/** How many vertical videos every site had until now. No site tells it, so only the videos count
 * that were looked at for the feed. */
object VerticalCounter {
    private const val KEY = "plus_shorts_vertical_count"
    private const val TOTALS_KEY = "plus_shorts_vertical_totals"
    private const val TOTAL_AGE_MS = 7L * 24 * 60 * 60 * 1000
    private const val LIMIT = 5000

    /** With less than that nothing can be said about all others */
    const val MIN_CHECKED = 5

    /** @param vertical How many of the [checked] videos were vertical */
    data class Count(val vertical: Int, val checked: Int)

    /** What is shown next to a site in the list
     * @param total How many videos the search for vertical ones has, null if it is not known */
    fun textOf(count: Count?, total: Int?): String? {
        val checked = count?.checked ?: 0
        val vertical = count?.vertical ?: 0
        return when {
            total == 0 && vertical == 0 -> "0"
            vertical == 0 && checked >= MIN_CHECKED -> "0/$checked"
            total == null || checked < MIN_CHECKED -> if (vertical > 0) "$vertical+" else null
            else -> "~" + SiteCategories.format(
                (total.toLong() * vertical / checked).toInt().coerceAtLeast(vertical)
            )
        }
    }

    /** To compare the sites, -1 if nothing is known */
    fun estimate(count: Count?, total: Int?): Int = when {
        count == null || count.checked == 0 -> if (total == 0) 0 else -1
        total == null || count.checked < MIN_CHECKED -> count.vertical
        else -> (total.toLong() * count.vertical / count.checked).toInt()
            .coerceAtLeast(count.vertical)
    }

    fun estimate(site: String): Int = estimate(of(site), totalOf(site))

    private class Total(val count: Int, val time: Long)

    private val totals = HashMap<String, Total>()

    @Synchronized
    fun totalOf(site: String): Int? {
        read()
        // Nothing for one word does not mean that there is nothing
        return totals[site]?.takeIf {
            it.count > 0 && System.currentTimeMillis() - it.time < TOTAL_AGE_MS
        }?.count
    }

    @Synchronized
    fun setTotal(site: String, count: Int) {
        read()
        totals[site] = Total(count, System.currentTimeMillis())
        isChanged = true
    }

    fun textOf(site: String): String? = textOf(of(site), totalOf(site))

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
            val json = JSONObject(preferences?.getString(TOTALS_KEY, null) ?: return@safe)
            for (name in json.keys()) {
                val total = json.getJSONArray(name)
                totals[name] = Total(total.getInt(0), total.getLong(1))
            }
        }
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
        val counts = JSONObject()
        for ((name, total) in totals)
            counts.put(name, JSONArray().put(total.count).put(total.time))
        preferences?.edit {
            putString(KEY, json.toString())
            putString(TOTALS_KEY, counts.toString())
        }
    }
}
