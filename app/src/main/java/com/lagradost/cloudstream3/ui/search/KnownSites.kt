package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import org.json.JSONObject
import java.io.File

/** What the pages need to know about the sites while their plugins are still loading after the
 * start. Without it the order, the icons and the numbers would change a moment later. */
object KnownSites {
    private const val FILE = "plus_known_sites.json"

    private class Site(val language: String?, val address: String?, val icon: String?)

    @Volatile
    private var sites: Map<String, Site>? = null

    private fun file() = context?.let { File(it.filesDir, FILE) }

    private fun read(): Map<String, Site> = sites ?: safe {
        val file = file()?.takeIf { it.exists() } ?: return@safe null
        val json = JSONObject(file.readText())
        json.keys().asSequence().associateWith { name ->
            val site = json.getJSONObject(name)
            fun text(key: String) = site.optString(key).ifBlank { null }
            Site(text("language"), text("address"), text("icon"))
        }
    }.orEmpty().also { sites = it }

    val names: Set<String> get() = read().keys
    fun languageOf(name: String): String? = read()[name]?.language
    fun addressOf(name: String): String? = read()[name]?.address
    fun iconOf(name: String): String? = read()[name]?.icon

    /** Call this when all plugins are there */
    @Synchronized
    fun save() {
        safe {
            val now = apis.withLock { apis.toList() }
            if (now.isEmpty()) return@safe
            val new = now.associate { api ->
                api.name to Site(api.lang, api.mainUrl, SiteIcons.of(api.name))
            }
            sites = new
            val json = JSONObject()
            for ((name, site) in new) json.put(
                name, JSONObject().put("language", site.language).put("address", site.address)
                    .put("icon", site.icon)
            )
            file()?.writeText(json.toString())
        }
    }
}
