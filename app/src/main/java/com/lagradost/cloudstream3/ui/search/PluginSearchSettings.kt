package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.PluginSettingsBinding
import com.lagradost.cloudstream3.databinding.PluginSettingsChoiceBinding
import com.lagradost.cloudstream3.databinding.PluginSettingsSwitchBinding
import com.lagradost.cloudstream3.databinding.PluginSettingsWordsBinding
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import org.json.JSONArray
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
    /** Videos with one of them in the title or the tags are never shown */
    val stopWords: List<String> = emptyList(),
) {
    fun toJson(): String = JSONObject()
        .put("view", view?.name)
        .put("minResults", minResults)
        .put("timeout", timeout)
        .put("sort", sort.name)
        .put("findMeta", findMeta)
        .put("randomOnHome", randomOnHome)
        .put("stopWords", JSONArray(stopWords))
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
                stopWords = json.optJSONArray("stopWords")?.let { words ->
                    (0 until words.length()).map { words.getString(it) }
                }.orEmpty(),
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

/** Everything of a plugin on one sheet, a touch changes it at once */
object PluginSearchDialog {
    private val counts = listOf(0, 20, 50, 100, 200)
    private val timeouts = listOf(0, 5, 10, 15, 30, 60)

    private fun symbolOf(view: ResultView?) = when (view) {
        null -> "="
        ResultView.ROWS -> "☰"
        ResultView.AUTO -> "✦"
        ResultView.GRID_2 -> "◫"
        ResultView.GRID_3 -> "▦"
        ResultView.LARGE -> "▭"
        ResultView.LIST -> "≡"
    }

    /** @param onChange called with the name of the plugin and its old settings after every change */
    fun open(
        activity: Activity,
        plugin: String,
        onChange: (String, PluginSearchSettings) -> Unit = { _, _ -> }
    ) {
        val api = getApiFromNameNull(plugin)
        val inflater = LayoutInflater.from(activity)
        val dialog = BottomSheetDialog(activity)
        val sheet = PluginSettingsBinding.inflate(inflater)
        dialog.setContentView(sheet.root)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        /** Each of them shows its current value again */
        val updates = ArrayList<(PluginSearchSettings) -> Unit>()
        fun update() {
            val settings = PluginSearchSettings[plugin]
            sheet.pluginReset.isVisible = settings != PluginSearchSettings()
            updates.forEach { it(settings) }
        }

        fun change(new: PluginSearchSettings) {
            val old = PluginSearchSettings[plugin]
            if (old != new) {
                PluginSearchSettings[plugin] = new
                onChange(plugin, old)
                if (old.stopWords != new.stopWords) HiddenVideos.changed()
            }
            update()
        }

        fun <T> choice(
            @StringRes title: Int, @DrawableRes icon: Int, values: List<T>, name: (T) -> String,
            read: (PluginSearchSettings) -> T, write: PluginSearchSettings.(T) -> PluginSearchSettings
        ) {
            val section = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
            section.sectionTitle.setText(title)
            section.sectionIcon.setImageResource(icon)
            val chips = values.map { value ->
                val chip: Chip =
                    SearchFilterChipBinding.inflate(inflater, section.sectionChips, false).root
                chip.text = name(value)
                chip.setOnClickListener { change(PluginSearchSettings[plugin].write(value)) }
                section.sectionChips.addView(chip)
                chip
            }
            updates += { settings ->
                val selected = values.indexOf(read(settings))
                chips.forEachIndexed { index, chip -> chip.isChecked = index == selected }
            }
        }

        fun switch(
            @StringRes title: Int, @DrawableRes icon: Int, read: (PluginSearchSettings) -> Boolean,
            write: PluginSearchSettings.(Boolean) -> PluginSearchSettings
        ) {
            val section = PluginSettingsSwitchBinding.inflate(inflater, sheet.pluginSections, true)
            section.sectionTitle.setText(title)
            section.sectionIcon.setImageResource(icon)
            section.root.setOnClickListener {
                val settings = PluginSearchSettings[plugin]
                change(settings.write(!read(settings)))
            }
            updates += { settings -> section.sectionSwitch.isChecked = read(settings) }
        }

        sheet.pluginName.text = siteTitle(plugin)
        sheet.pluginReset.setOnClickListener { change(PluginSearchSettings()) }

        // A single plugin has nothing to divide into rows
        choice(
            R.string.search_view, R.drawable.baseline_grid_view_24,
            listOf(null) + ResultView.entries.filter { it != ResultView.ROWS },
            { view ->
                "${symbolOf(view)}  " +
                        activity.getString(view?.label ?: R.string.plugin_search_same_view)
            }, { it.view }, { copy(view = it) }
        )
        choice(
            R.string.search_sort, R.drawable.ic_baseline_sort_24, SearchSort.entries.toList(),
            { it.getName(activity) }, { it.sort }, { copy(sort = it) }
        )
        choice(
            R.string.plugin_search_count, R.drawable.mobile_arrow_down_24px, counts,
            { if (it == 0) activity.getString(R.string.plugin_search_one_page) else "$it+" },
            { it.minResults }, { copy(minResults = it) }
        )
        choice(
            R.string.plugin_search_timeout, R.drawable.ic_baseline_clock_24, timeouts,
            {
                if (it == 0) activity.getString(R.string.plugin_search_no_limit)
                else activity.getString(R.string.plugin_search_seconds, it)
            }, { it.timeout }, { copy(timeout = it) }
        )
        val words = PluginSettingsWordsBinding.inflate(inflater, sheet.pluginSections, true)
        fun addWords() {
            val new = words.wordsInput.text?.toString().orEmpty().split(',', ';', '\n')
                .map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            if (new.isEmpty()) return
            words.wordsInput.text = null
            val settings = PluginSearchSettings[plugin]
            change(settings.copy(stopWords = (settings.stopWords + new).distinct()))
        }
        words.wordsInput.setOnEditorActionListener { _, _, _ ->
            addWords()
            true
        }
        words.wordsAdd.setOnClickListener { addWords() }
        // Nothing that was typed is lost
        dialog.setOnDismissListener { addWords() }
        var shownWords: List<String>? = null
        updates += { settings ->
            if (shownWords != settings.stopWords) {
                shownWords = settings.stopWords
                words.wordsChips.removeAllViews()
                for (word in settings.stopWords) {
                    val chip: Chip =
                        SearchFilterChipBinding.inflate(inflater, words.wordsChips, false).root
                    chip.text = word
                    chip.isCheckable = false
                    chip.isCloseIconVisible = true
                    val remove = View.OnClickListener {
                        val current = PluginSearchSettings[plugin]
                        change(current.copy(stopWords = current.stopWords - word))
                    }
                    chip.setOnClickListener(remove)
                    chip.setOnCloseIconClickListener(remove)
                    words.wordsChips.addView(chip)
                }
            }
        }
        // These already give everything in the search result
        if (api !is SiteFilterProvider) switch(
            R.string.plugin_search_meta, R.drawable.save_clock_24px,
            { it.findMeta }, { copy(findMeta = it) }
        )
        if (api?.hasMainPage != false && PlusSettings.randomOnHome) switch(
            R.string.plugin_search_random, R.drawable.shuffle_24px,
            { it.randomOnHome }, { copy(randomOnHome = it) }
        )
        // The plugin itself may have settings too
        val ownSettings = (api?.sourcePlugin?.let { PluginManager.plugins[it] } as? Plugin)?.openSettings
        if (ownSettings != null) {
            val section = PluginSettingsSwitchBinding.inflate(inflater, sheet.pluginSections, true)
            section.sectionTitle.setText(R.string.plugin_search_own_settings)
            section.sectionIcon.setImageResource(R.drawable.ic_outline_settings_24)
            section.sectionSwitch.isVisible = false
            section.root.setOnClickListener {
                dialog.dismissSafe()
                safe { ownSettings(activity) }
            }
        }

        update()
        dialog.show()
    }
}
