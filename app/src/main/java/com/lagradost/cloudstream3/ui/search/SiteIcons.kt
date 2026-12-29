package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.plugins.SitePlugin
import java.util.concurrent.ConcurrentHashMap

/** The icons that the repositories have for their plugins */
object SiteIcons {
    private const val KEY = "plus_site_icons"

    /** Address of the plugin and its icon */
    private val icons: ConcurrentHashMap<String, String> by lazy {
        val saved = safe { getKey<Array<String>>(KEY) }.orEmpty().map { it.split("\n") }
        ConcurrentHashMap(saved.filter { it.size == 2 }.associate { it[0] to it[1] })
    }

    /** File and address of the installed plugins */
    @Volatile
    private var files: Map<String, String> = emptyMap()

    /** Called with every list of plugins that is loaded */
    fun remember(plugins: List<SitePlugin>) {
        safe {
            val new = plugins.mapNotNull { plugin ->
                val icon = plugin.iconUrl?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                plugin.url to icon.replace("%size%", "64").replace("%exact_size%", "64")
            }.filter { (url, icon) -> icons[url] != icon }
            if (new.isEmpty()) return@safe
            icons.putAll(new)
            setKey(KEY, icons.map { (url, icon) -> "$url\n$icon" }.toTypedArray())
        }
    }

    fun of(site: String): String? = ofPlugin(site) ?: KnownSites.iconOf(site)

    private fun ofPlugin(site: String): String? = safe {
        val file = getApiFromNameNull(site)?.sourcePlugin ?: return@safe null
        if (file !in files) files = PluginManager.getPluginsOnline()
            .mapNotNull { plugin -> plugin.url?.let { plugin.filePath to it } }.toMap()
        files[file]?.let { icons[it] }
    }
}
