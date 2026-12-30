package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.PluginSettingsBinding
import com.lagradost.cloudstream3.databinding.PluginSettingsChoiceBinding
import com.lagradost.cloudstream3.databinding.PluginSettingsSwitchBinding
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.StopWords
import com.lagradost.cloudstream3.ui.StopWords.words
import com.lagradost.cloudstream3.ui.fullScreenDialog
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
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
    /** Stop words of the plugin itself that do not count */
    val allowedWords: List<String> = emptyList(),
    /** Length of the videos in seconds, used if none is selected in the search */
    val minSeconds: Int? = null,
    val maxSeconds: Int? = null,
) {
    fun toJson(): String = JSONObject()
        .put("view", view?.name)
        .put("minResults", minResults)
        .put("timeout", timeout)
        .put("sort", sort.name)
        .put("findMeta", findMeta)
        .put("randomOnHome", randomOnHome)
        .put("stopWords", JSONArray(stopWords))
        .put("allowedWords", JSONArray(allowedWords))
        // Nothing is written without a limit
        .put("minSeconds", minSeconds)
        .put("maxSeconds", maxSeconds)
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
                stopWords = json.words("stopWords"),
                allowedWords = json.words("allowedWords"),
                minSeconds = json.length("min"),
                maxSeconds = json.length("max"),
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

/** Everything of a plugin on one page, a touch changes it at once */
object PluginSearchDialog {
    private val counts = listOf(0, 20, 50, 100, 200)
    private val timeouts = listOf(0, 5, 10, 15, 30, 60)

    /** One or more genres of a shorts plugin, the first one if nothing was picked yet */
    fun pickGenres(
        activity: Activity, name: String, api: com.lagradost.cloudstream3.MainAPI,
        genres: List<Pair<String, String>>, onChanged: () -> Unit
    ) {
        val saved = com.lagradost.cloudstream3.ui.shorts.ShortsShared.genresFor(name, api)
        val checked = BooleanArray(genres.size) { index ->
            if (saved.isEmpty()) index == 0 else genres[index].first in saved
        }
        androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
            .setTitle(siteTitle(name))
            .setMultiChoiceItems(genres.map { it.second }.toTypedArray(), checked) { _, index, value ->
                checked[index] = value
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val picked = genres.filterIndexed { index, _ -> checked[index] }.map { it.first }
                    .ifEmpty { listOf(genres.first().first) }
                com.lagradost.cloudstream3.ui.shorts.ShortsShared.setGenresOverride(name, picked)
                PluginExtras.useShortsGenres(api, picked)
                onChanged()
            }
            .show()
    }

    /** @param onChange called with the name of the plugin and its old settings after every change */
    fun open(
        activity: Activity,
        plugin: String,
        onChange: (String, PluginSearchSettings) -> Unit = { _, _ -> },
        forFeed: Boolean = false,
        onGenresChanged: () -> Unit = {},
    ) {
        val api = getApiFromNameNull(plugin)
        val inflater = LayoutInflater.from(activity)
        val sheet = PluginSettingsBinding.inflate(inflater)
        val dialog = fullScreenDialog(activity, sheet.root)
        sheet.screenBack.setOnClickListener { dialog.dismissSafe() }

        /** Each of them shows its current value again */
        val updates = ArrayList<(PluginSearchSettings) -> Unit>()
        fun update() {
            val settings = PluginSearchSettings[plugin]
            sheet.pluginReset.isVisible = if (forFeed)
                settings.stopWords.isNotEmpty() || settings.allowedWords.isNotEmpty()
            else settings != PluginSearchSettings()
            updates.forEach { it(settings) }
        }

        fun change(new: PluginSearchSettings) {
            val old = PluginSearchSettings[plugin]
            if (old != new) {
                PluginSearchSettings[plugin] = new
                onChange(plugin, old)
                if (old.stopWords != new.stopWords || old.allowedWords != new.allowedWords) {
                    StopWords.changed()
                }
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
            section.root.setOnClickListener {
                activity.showBottomDialog(
                    values.map(name), values.indexOf(read(PluginSearchSettings[plugin])),
                    activity.getString(title), false, {}
                ) { index -> change(PluginSearchSettings[plugin].write(values[index])) }
            }
            updates += { settings -> section.sectionValue.text = name(read(settings)) }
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
        sheet.pluginReset.setOnClickListener {
            // The feed screen does not show the settings of the search, so its reset keeps them
            val current = PluginSearchSettings[plugin]
            change(if (forFeed) current.copy(stopWords = emptyList(), allowedWords = emptyList())
            else PluginSearchSettings())
        }

        if (forFeed) {
            val genres = api?.takeIf { PluginExtras.isShortsSource(it) }
                ?.let { PluginExtras.shortsGenres(it) }.orEmpty()
            /** Show the whole value below the title, so neither is cut off */
            fun valueBelow(section: PluginSettingsChoiceBinding) {
                val root = section.root
                val title = section.sectionTitle
                val value = section.sectionValue
                val index = root.indexOfChild(title)
                val titleParams = android.widget.LinearLayout.LayoutParams(title.layoutParams as android.widget.LinearLayout.LayoutParams)
                val column = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .also { it.marginStart = titleParams.marginStart }
                    val padding = (10 * activity.resources.displayMetrics.density).toInt()
                    setPadding(0, padding, 0, padding)
                }
                root.removeView(title)
                root.removeView(value)
                value.maxLines = Int.MAX_VALUE
                value.ellipsize = null
                value.maxWidth = Int.MAX_VALUE
                value.gravity = android.view.Gravity.START
                column.addView(title, android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
                column.addView(value, android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
                root.addView(column, index)
            }
            if (api != null && PluginExtras.isShortsSource(api)) {
                sheet.pluginName.maxLines = Int.MAX_VALUE
                sheet.pluginName.ellipsize = null
                sheet.pluginName.parent.let { (it as View).layoutParams.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT }
                (sheet.pluginName.parent as View).minimumHeight = (60 * activity.resources.displayMetrics.density).toInt()
            }
            if (api != null && genres.isNotEmpty()) {
                val section = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
                section.sectionTitle.setText(R.string.shorts_genres)
                section.sectionIcon.setImageResource(R.drawable.ic_baseline_filter_list_24)
                valueBelow(section)
                fun showGenres() {
                    val saved = com.lagradost.cloudstream3.ui.shorts.ShortsShared.genresFor(plugin, api)
                    val picked = if (saved.isEmpty()) genres.take(1)
                    else genres.filter { it.first in saved }.ifEmpty { genres.take(1) }
                    section.sectionValue.text = picked.joinToString(", ") { it.second }
                }
                showGenres()
                section.root.setOnClickListener {
                    pickGenres(activity, plugin, api, genres) {
                        showGenres()
                        onGenresChanged()
                    }
                }
            }
            if (api != null && PluginExtras.isShortsSource(api)) {
                val shared = com.lagradost.cloudstream3.ui.shorts.ShortsShared
                fun row(title: Int, value: () -> String, click: () -> Unit) {
                    val section = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
                    section.sectionTitle.setText(title)
                    section.sectionIcon.setImageResource(R.drawable.ic_baseline_tune_24)
                    valueBelow(section)
                    fun show() { section.sectionValue.text = value() }
                    show()
                    section.root.setOnClickListener { click(); show() }
                    updates += { show() }
                }
                fun sharedText() = activity.getString(R.string.shorts_use_shared)
                if (genres.isNotEmpty()) row(R.string.shorts_genres, {
                    if (shared.genresOverridden(plugin)) activity.getString(R.string.shorts_own_setting)
                    else sharedText()
                }) {
                    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
                        .setItems(arrayOf(sharedText(), activity.getString(R.string.shorts_own_setting))) { _, which ->
                            if (which == 0) {
                                shared.setGenresOverride(plugin, null)
                                PluginExtras.useShortsGenres(api, shared.genresFor(plugin, api))
                                onGenresChanged()
                            } else pickGenres(activity, plugin, api, genres) { onGenresChanged() }
                        }.show()
                }
                row(R.string.stop_words, {
                    if (PlusSettings.shortsStopOverride(plugin)) activity.getString(R.string.shorts_own_setting)
                    else sharedText()
                }) {
                    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
                        .setItems(arrayOf(sharedText(), activity.getString(R.string.shorts_own_setting))) { _, which ->
                            PlusSettings.setShortsStopOverride(plugin, which == 1)
                            StopWords.changed()
                        }.show()
                }
                row(R.string.shorts_length, {
                    val own = PlusSettings.shortsOverrideSeconds(plugin)
                    if (own == null) sharedText() else if (own == 0) activity.getString(R.string.search_any)
                    else activity.getString(R.string.search_length_up_to, SearchFilterSheets.timeName(activity, own))
                }) {
                    val lengths = com.lagradost.cloudstream3.ui.shorts.ShortsFilter.LENGTHS
                    val names = arrayOf(sharedText()) + lengths.map {
                        if (it == 0) activity.getString(R.string.search_any)
                        else activity.getString(R.string.search_length_up_to, SearchFilterSheets.timeName(activity, it))
                    }
                    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
                        .setItems(names) { _, which ->
                            PlusSettings.setShortsOverrideSeconds(plugin, if (which == 0) null else lengths[which - 1])
                            onGenresChanged()
                        }.show()
                }
                row(R.string.shorts_quality, {
                    val min = PlusSettings.shortsOverrideMinQuality(plugin)
                    val max = PlusSettings.shortsOverrideMaxQuality(plugin)
                    if (min == null && max == null) sharedText()
                    else (if ((min ?: 0) == 0) "≤ " else min.toString() + "p – ") + (max ?: shared.maxQuality(plugin)) + "p"
                }) {
                    val qualities = com.lagradost.cloudstream3.ui.shorts.ShortsFilter.QUALITIES
                    val names = arrayOf(sharedText()) + qualities.map { "≤ " + it + "p" }
                    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
                        .setItems(names) { _, which ->
                            PlusSettings.setShortsOverrideMinQuality(plugin, if (which == 0) null else 0)
                            PlusSettings.setShortsOverrideMaxQuality(plugin, if (which == 0) null else qualities[which - 1])
                            onGenresChanged()
                        }.show()
                }
                row(R.string.shorts_vertical, {
                    when (PlusSettings.shortsOverrideVertical(plugin)) {
                        null -> sharedText()
                        true -> activity.getString(R.string.shorts_own_setting) + ": ✓"
                        false -> activity.getString(R.string.shorts_own_setting) + ": ✗"
                    }
                }) {
                    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
                        .setItems(arrayOf(sharedText(), activity.getString(R.string.shorts_vertical),
                            activity.getString(R.string.shorts_own_setting) + ": ✗")) { _, which ->
                            PlusSettings.setShortsOverrideVertical(plugin, when (which) { 1 -> true; 2 -> false; else -> null })
                            onGenresChanged()
                        }.show()
                }
            }
        } else {
            // A single plugin has nothing to divide into rows
            choice(
                R.string.search_view, R.drawable.baseline_grid_view_24,
                listOf(null) + ResultView.entries.filter { it != ResultView.ROWS },
                { activity.getString(it?.label ?: R.string.plugin_search_same_view) }, { it.view }, { copy(view = it) }
            )
            choice(
                R.string.search_sort, R.drawable.ic_baseline_sort_24, SearchSort.entries.toList(),
                { activity.getString(it.label) }, { it.sort }, { copy(sort = it) }
            )
            val length = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
            length.sectionTitle.setText(R.string.search_length)
            length.sectionIcon.setImageResource(R.drawable.hourglass_24)
            length.root.setOnClickListener {
                val current = PluginSearchSettings[plugin]
                SearchFilterSheets.pickLength(
                    activity, current.minSeconds, current.maxSeconds
                ) { min, max ->
                    change(PluginSearchSettings[plugin].copy(minSeconds = min, maxSeconds = max))
                }
            }
            updates += { settings ->
                length.sectionValue.text =
                    SearchFilterSheets.lengthName(activity, settings.minSeconds, settings.maxSeconds)
            }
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
        }

        val common = api?.let { StopWords.commonFor(it) }.orEmpty().toSet()
        val words = StopWordsSection(
            inflater, sheet.pluginSections, R.string.stop_words, R.string.stop_words_des,
            api?.let { PluginExtras.userStopWords(it) }?.second.orEmpty(),
            read = { StopWords.ofSite(plugin).let { it.copy(removed = it.removed - common) } }
        ) { new ->
            val settings = PluginSearchSettings[plugin]
            val others = settings.allowedWords.filter { it in common }
            change(settings.copy(stopWords = new.added, allowedWords = new.removed + others))
        }
        if (forFeed) words.hideAbout()
        updates += { words.show() }
        // Nothing that was typed is lost
        dialog.setOnDismissListener { words.add() }
        // These already give everything in the search result
        if (!forFeed && api !is SiteFilterProvider) switch(
            R.string.plugin_search_meta, R.drawable.save_clock_24px,
            { it.findMeta }, { copy(findMeta = it) }
        )
        if (!forFeed && api?.hasMainPage != false && PlusSettings.randomOnHome) switch(
            R.string.plugin_search_random, R.drawable.shuffle_24px,
            { it.randomOnHome }, { copy(randomOnHome = it) }
        )
        // Otherwise it looks as if nothing was left out here
        if (common.isNotEmpty()) {
            val section = StopWordsSection(
                inflater, sheet.pluginSections,
                if (api != null && PluginExtras.isShortsSource(api)) R.string.stop_words_shorts
                else if (forFeed) R.string.stop_words_shared_short else R.string.stop_words_shared,
                R.string.stop_words_shared_des, common.toList(), canAdd = false,
                read = {
                    StopWords.Changes(PluginSearchSettings[plugin].allowedWords.filter { it in common })
                }
            ) { new ->
                val settings = PluginSearchSettings[plugin]
                val others = settings.allowedWords.filter { it !in common }
                change(settings.copy(allowedWords = new.removed + others))
            }
            if (forFeed || api != null && PluginExtras.isShortsSource(api)) section.hideAbout()
            updates += { section.show() }
        }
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
