package com.lagradost.cloudstream3.ui.home

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import org.json.JSONArray
import org.json.JSONObject

/** Categories that nobody wants to see in the lists of a site anymore */
object RemovedCategories {
    private const val KEY = "plus_removed_categories"

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    private fun read(): Map<String, List<String>> = safe {
        preferences?.getString(KEY, null)?.let { fromJson(it) }
    }.orEmpty()

    fun of(site: String): List<String> = read()[site].orEmpty()

    fun add(site: String, category: String) = change(site) { (it + category).distinct() }

    fun restore(site: String, categories: Collection<String>) =
        change(site) { it - categories.toSet() }

    private fun change(site: String, change: (List<String>) -> List<String>) {
        val all = read()
        preferences?.edit { putString(KEY, toJson(all + (site to change(all[site].orEmpty())))) }
    }

    fun toJson(all: Map<String, List<String>>): String = JSONObject().apply {
        for ((site, names) in all) if (names.isNotEmpty()) put(site, JSONArray(names))
    }.toString()

    fun fromJson(text: String): Map<String, List<String>> {
        val json = JSONObject(text)
        return json.keys().asSequence().associateWith { site ->
            val names = json.getJSONArray(site)
            (0 until names.length()).map { names.getString(it) }
        }
    }
}
