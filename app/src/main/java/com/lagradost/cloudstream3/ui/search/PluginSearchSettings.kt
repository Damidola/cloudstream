package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** How the search results are displayed */
enum class ResultView(@StringRes val label: Int) {
    /** One row for each site */
    ROWS(R.string.search_view_rows),

    /** Two or three columns depending on if the site has thumbnails or posters */
    AUTO(R.string.search_view_auto),
    GRID_2(R.string.search_view_grid_2),
    GRID_3(R.string.search_view_grid_3),

    /** One card over the entire width */
    LARGE(R.string.search_view_large),

    /** Small picture with the text next to it */
    LIST(R.string.search_view_list),
}

/** What the user has set for a single plugin */
data class PluginSearchSettings(
    /** Null to use the same as for all plugins */
    val view: ResultView? = null,
    /** Keep loading pages until there are this many videos, 0 for only the first page */
    val minResults: Int = 0,
    /** Seconds until the search uses what it has, 0 for the normal limit of the plugin */
    val timeout: Int = 0,
    /** Used if no other sorting is selected in the search */
    val sort: SearchSort = SearchSort.DEFAULT,
    /** Open the videos in the background to find their length and genres */
    val findMeta: Boolean = true,
    /** Random videos at the top of the homepage */
    val randomOnHome: Boolean = true,
) {
    fun toJson(): String = JSONObject()
        .put("view", view?.name)
        .put("minResults", minResults)
        .put("timeout", timeout)
        .put("sort", sort.name)
        .put("findMeta", findMeta)
        .put("randomOnHome", randomOnHome)
        .toString()

    companion object {
        private const val KEY_PREFIX = "plus_search_"
        private const val VIEW_KEY = "plus_all_search_view"
        private val cache = ConcurrentHashMap<String, PluginSearchSettings>()

        fun fromJson(text: String): PluginSearchSettings {
            val json = JSONObject(text)
            return PluginSearchSettings(
                view = ResultView.entries.firstOrNull { it.name == json.optString("view") },
                minResults = json.optInt("minResults"),
                timeout = json.optInt("timeout"),
                sort = SearchSort.entries.firstOrNull { it.name == json.optString("sort") }
                    ?: SearchSort.DEFAULT,
                findMeta = json.optBoolean("findMeta", true),
                randomOnHome = json.optBoolean("randomOnHome", true),
            )
        }

        private val preferences
            get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

        operator fun get(plugin: String): PluginSearchSettings = cache.getOrPut(plugin) {
            safe { preferences?.getString(KEY_PREFIX + plugin, null)?.let { fromJson(it) } }
                ?: PluginSearchSettings()
        }

        operator fun set(plugin: String, settings: PluginSearchSettings) {
            cache[plugin] = settings
            preferences?.edit {
                if (settings == PluginSearchSettings()) remove(KEY_PREFIX + plugin)
                else putString(KEY_PREFIX + plugin, settings.toJson())
            }
        }

        /** For when more than one plugin is on screen */
        var viewForAll: ResultView
            get() = preferences?.getString(VIEW_KEY, null).let { name ->
                ResultView.entries.firstOrNull { it.name == name }
            } ?: ResultView.ROWS
            set(value) {
                preferences?.edit { putString(VIEW_KEY, value.name) }
            }
    }
}

object PluginSearchDialog {
    private val counts = listOf(0, 20, 50, 100, 200)
    private val timeouts = listOf(0, 5, 10, 15, 30, 60)

    /** First asks for which plugin */
    fun pick(activity: Activity, onChange: (String, PluginSearchSettings) -> Unit = { _, _ -> }) {
        val names = activity.filterProviderByPreferredMedia(hasHomePageIsRequired = false)
            .map { it.name }.distinct().sortedBy { it.lowercase() }
        if (names.isEmpty()) {
            showToast(R.string.plugin_search_none)
            return
        }
        activity.showBottomDialog(
            names, -1, activity.getString(R.string.plugin_search_settings), false, {}
        ) { open(activity, names[it], onChange) }
    }

    /** @param onChange called with the name of the plugin and its old settings after every change */
    fun open(
        activity: Activity,
        plugin: String,
        onChange: (String, PluginSearchSettings) -> Unit = { _, _ -> }
    ) {
        val settings = PluginSearchSettings[plugin]
        val api = getApiFromNameNull(plugin)

        fun change(new: PluginSearchSettings) {
            PluginSearchSettings[plugin] = new
            onChange(plugin, settings)
            // Back to the list to be able to change more than one thing
            open(activity, plugin, onChange)
        }

        fun choose(@StringRes title: Int, names: List<String>, selected: Int, onPick: (Int) -> Unit) =
            activity.showBottomDialog(names, selected, activity.getString(title), false, {}, onPick)

        fun viewName(view: ResultView?) =
            activity.getString(view?.label ?: R.string.plugin_search_same_view)

        fun countName(count: Int) = if (count == 0) activity.getString(R.string.plugin_search_one_page)
        else activity.getString(R.string.plugin_search_at_least, count)

        fun timeoutName(seconds: Int) =
            if (seconds == 0) activity.getString(R.string.plugin_search_no_limit)
            else activity.getString(R.string.plugin_search_seconds, seconds)

        fun onOff(value: Boolean) =
            activity.getString(if (value) R.string.plugin_search_on else R.string.plugin_search_off)

        val options = ArrayList<Pair<String, () -> Unit>>()
        fun option(@StringRes title: Int, value: String, onClick: () -> Unit) {
            options += "${activity.getString(title)}: $value" to onClick
        }

        option(R.string.search_view, viewName(settings.view)) {
            // A single plugin has nothing to divide into rows
            val views = listOf(null) + ResultView.entries.filter { it != ResultView.ROWS }
            choose(R.string.search_view, views.map { viewName(it) }, views.indexOf(settings.view)) {
                change(settings.copy(view = views[it]))
            }
        }
        option(R.string.plugin_search_count, countName(settings.minResults)) {
            choose(
                R.string.plugin_search_count,
                counts.map { countName(it) }, counts.indexOf(settings.minResults)
            ) { change(settings.copy(minResults = counts[it])) }
        }
        option(R.string.plugin_search_timeout, timeoutName(settings.timeout)) {
            choose(
                R.string.plugin_search_timeout,
                timeouts.map { timeoutName(it) }, timeouts.indexOf(settings.timeout)
            ) { change(settings.copy(timeout = timeouts[it])) }
        }
        option(R.string.search_sort, activity.getString(settings.sort.label)) {
            choose(
                R.string.search_sort,
                SearchSort.entries.map { activity.getString(it.label) }, settings.sort.ordinal
            ) { change(settings.copy(sort = SearchSort.entries[it])) }
        }
        // These already give everything in the search result
        if (api !is SiteFilterProvider) {
            option(R.string.plugin_search_meta, onOff(settings.findMeta)) {
                change(settings.copy(findMeta = !settings.findMeta))
            }
        }
        if (api?.hasMainPage != false && PlusSettings.randomOnHome) {
            option(R.string.plugin_search_random, onOff(settings.randomOnHome)) {
                change(settings.copy(randomOnHome = !settings.randomOnHome))
            }
        }
        // The plugin itself may have settings too
        val ownSettings = (api?.sourcePlugin?.let { PluginManager.plugins[it] } as? Plugin)?.openSettings
        if (ownSettings != null) {
            options += activity.getString(R.string.plugin_search_own_settings) to {
                safe { ownSettings(activity) }
                Unit
            }
        }
        if (settings != PluginSearchSettings()) {
            options += "✕ ${activity.getString(R.string.reset_btn)}" to {
                change(PluginSearchSettings())
            }
        }

        activity.showBottomDialog(options.map { it.first }, -1, plugin, false, {}) {
            options[it].second()
        }
    }
}
