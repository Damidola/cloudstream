package com.lagradost.cloudstream3.ui.search

import kotlinx.coroutines.launch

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

    /** 3-state genre/tag picker with live search & manual "+ Add" custom tag:
     * 0 = neutral (gray), 1 = included (green priority), 2 = blocked (red never) */
    fun pickGenres(
        activity: Activity, name: String, api: com.lagradost.cloudstream3.MainAPI,
        genres: List<Pair<String, String>>, onChanged: () -> Unit
    ) {
        val shared = com.lagradost.cloudstream3.ui.shorts.ShortsShared
        shared.prewarmGlobalTags()
        val saved = shared.genresFor(name, api)
        val pinnedSaved = shared.pinnedTagsFor(name)
        val blockedSaved = shared.blockedRawFor(name)
        val effectiveBlockedNorm = shared.effectiveBlockedNormFor(name)
        val items = genres.toMutableList()
        val labels = items.map { it.second }.toMutableList()
        val initialRedNorms = HashSet<String>()
        val states = items.mapIndexed { index, (key, label) ->
            val normKey = shared.normalizeTagKey(key)
            val normLabel = shared.normalizeTagKey(label)
            val isRed = key in blockedSaved ||
                (normKey.isNotEmpty() && normKey in effectiveBlockedNorm) ||
                (normLabel.isNotEmpty() && normLabel in effectiveBlockedNorm)
            if (isRed) {
                if (normKey.isNotEmpty()) initialRedNorms.add(normKey)
                if (normLabel.isNotEmpty()) initialRedNorms.add(normLabel)
            }
            val isPinned = pinnedSaved.any {
                com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.tagsMatch(it, key) ||
                    com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.tagsMatch(it, label)
            }
            when {
                isRed -> 2
                isPinned -> 1
                saved.isEmpty() -> if (index == 0) 1 else 0
                key in saved -> 1
                else -> 0
            }
        }.toMutableList()
        val pinnedOrder = pinnedSaved.mapNotNull { pin ->
            items.indexOfFirst { (k, l) ->
                com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.tagsMatch(pin, k) ||
                    com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.tagsMatch(pin, l)
            }.takeIf { it >= 0 && states.getOrNull(it) == 1 }
        }.distinct().toMutableList()
        com.lagradost.cloudstream3.ui.home.showGenreChipsTriState(
            activity = activity,
            title = siteTitle(name),
            genres = labels,
            states = states,
            onAddCustom = { raw ->
                val pair = shared.addCustomTag(name, raw) ?: return@showGenreChipsTriState null
                if (items.none { it.first.equals(pair.first, ignoreCase = true) }) {
                    items.add(pair)
                }
                pair.second
            },
            neutralScore = { shared.affinityScore(it) },
            pinnedOrder = pinnedOrder,
            badge = run {
                // Active global tags that this plugin really has are marked, so it is clear which apply here
                val globalKeys = shared.activeGlobalTagKeysFor(api)
                ({ idx ->
                    val item = items.getOrNull(idx)
                    if (item != null && globalKeys.isNotEmpty() &&
                        (shared.normalizeTagKey(item.first) in globalKeys || shared.normalizeTagKey(item.second) in globalKeys)
                    ) "🌐" else ""
                })
            },
        ) {
            val pinnedKeys = pinnedOrder.mapNotNull { idx ->
                if (states.getOrNull(idx) == 1) items.getOrNull(idx)?.first else null
            }.distinct()
            val otherPicked = items.filterIndexed { index, _ ->
                states.getOrNull(index) == 1 && items[index].first !in pinnedKeys
            }.map { it.first }
            val picked = (pinnedKeys + otherPicked).ifEmpty { listOfNotNull(items.firstOrNull()?.first) }
            val blocked = items.filterIndexed { index, _ -> states.getOrNull(index) == 2 }.map { it.first }.toSet()
            val stillRedNorms = items.filterIndexed { index, _ -> states.getOrNull(index) == 2 }
                .flatMap { listOf(shared.normalizeTagKey(it.first), shared.normalizeTagKey(it.second)) }
                .filter { it.isNotEmpty() }.toSet()
            val unblockedNorms = initialRedNorms - stillRedNorms
            shared.setPinnedTags(name, pinnedKeys)
            shared.setGenresOverride(name, picked)
            shared.setBlockedTags(name, blocked)
            shared.unblockFromStopWords(name, unblockedNorms)
            PluginExtras.useShortsGenres(api, picked.filterNot { it.startsWith("tag:") })
            onChanged()
        }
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
        sheet.pluginSections.layoutTransition = null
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
                CompactSortDialog.showOptions(
                    activity,
                    "",
                    values.map(name),
                    values.indexOf(read(PluginSearchSettings[plugin])).coerceAtLeast(0),
                    section.sectionValue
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
            val genres = api
                ?.let { com.lagradost.cloudstream3.ui.shorts.ShortsShared.siteCategoriesAndTags(it) }.orEmpty()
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
            if (api != null) {
                val sharedTop = com.lagradost.cloudstream3.ui.shorts.ShortsShared
                val section = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
                section.sectionTitle.setText(R.string.shorts_vertical)
                section.sectionIcon.setImageResource(R.drawable.ic_baseline_tune_24)
                valueBelow(section)
                fun showVert() {
                    section.sectionValue.text = activity.getString(
                        if (sharedTop.vertical(plugin)) R.string.yes else R.string.no
                    )
                }
                showVert()
                section.root.setOnClickListener {
                    PlusSettings.setShortsOverrideVertical(plugin, !sharedTop.vertical(plugin))
                    showVert()
                    onGenresChanged()
                }
                updates += { showVert() }
            }
            // Feed priority slider (1..10, default 5) for both Shorts plugins and Sites in TikTok feed
            run {
                val density = activity.resources.displayMetrics.density
                val padH = (16 * density).toInt()
                val padV = (8 * density).toInt()
                val box = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(padH, padV, padH, padV)
                }
                val label = android.widget.TextView(activity).apply {
                    textSize = 14f
                    setTextColor(com.lagradost.cloudstream3.utils.UIHelper.run {
                        activity.colorFromAttribute(R.attr.textColor)
                    })
                }
                val weightSlider = com.google.android.material.slider.Slider(activity).apply {
                    valueFrom = 1f
                    valueTo = 10f
                    stepSize = 1f
                    fun sync() {
                        val w = PlusSettings.feedWeight(plugin)
                        value = w.toFloat()
                        label.text = activity.getString(R.string.feed_priority) + ": " + w + "/10"
                    }
                    sync()
                    addOnChangeListener { _, v, fromUser ->
                        val w = v.toInt().coerceIn(1, 10)
                        label.text = activity.getString(R.string.feed_priority) + ": " + w + "/10"
                        if (fromUser) {
                            PlusSettings.setFeedWeight(plugin, w)
                        }
                    }
                    updates += { sync() }
                }
                box.addView(label)
                box.addView(weightSlider)
                sheet.pluginSections.addView(box)
            }
            if (api != null) {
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
                fun lengthText(seconds: Int) =
                    if (seconds == 0) activity.getString(R.string.search_any)
                    else activity.getString(R.string.search_length_up_to, SearchFilterSheets.timeName(activity, seconds))
                fun qualityText(min: Int, max: Int) =
                    if (min == 0) "≤ " + max + "p" else min.toString() + "p – " + max + "p"
                fun onOff(on: Boolean) = activity.getString(if (on) R.string.yes else R.string.no)
                // Dual-thumb RangeSlider for Shorts Length (min..max, including 10s mark)
                run {
                    val steps = com.lagradost.cloudstream3.ui.shorts.ShortsFilter.RANGE_LENGTHS
                    val density = activity.resources.displayMetrics.density
                    val padH = (16 * density).toInt()
                    val padV = (8 * density).toInt()
                    val box = android.widget.LinearLayout(activity).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        setPadding(padH, padV, padH, padV)
                    }
                    val label = android.widget.TextView(activity).apply {
                        textSize = 14f
                        setTextColor(com.lagradost.cloudstream3.utils.UIHelper.run {
                            activity.colorFromAttribute(R.attr.textColor)
                        })
                    }
                    val lenSlider = com.google.android.material.slider.RangeSlider(activity).apply {
                        valueFrom = 0f
                        valueTo = steps.lastIndex.toFloat()
                        stepSize = 1f
                        fun minAt(idx: Int): Int? = steps[idx].takeIf { idx > 0 && idx < steps.lastIndex }
                        fun maxAt(idx: Int): Int? = steps[idx].takeIf { idx > 0 && idx < steps.lastIndex }
                        fun sync() {
                            val curMin = shared.minSeconds(plugin)
                            val curMax = shared.seconds(plugin)
                            val loIdx = if (curMin <= 0) 0 else steps.dropLast(1).indexOfLast { it <= curMin }.coerceIn(0, steps.lastIndex - 1)
                            val hiIdx = if (curMax <= 0) steps.lastIndex else steps.dropLast(1).indexOfLast { it in 1..curMax }.coerceIn(loIdx.coerceAtLeast(1), steps.lastIndex)
                            values = listOf(loIdx.toFloat(), hiIdx.toFloat())
                            setMinSeparationValue(1f)
                            label.text = activity.getString(R.string.shorts_length) + ": " +
                                SearchFilterSheets.lengthName(activity, minAt(loIdx), maxAt(hiIdx))
                        }
                        sync()
                        addOnChangeListener { slider, _, fromUser ->
                            val vals = slider.values
                            val lo = vals.getOrNull(0)?.toInt()?.coerceIn(steps.indices) ?: 0
                            val hi = vals.getOrNull(1)?.toInt()?.coerceIn(lo, steps.lastIndex) ?: steps.lastIndex
                            label.text = activity.getString(R.string.shorts_length) + ": " +
                                SearchFilterSheets.lengthName(activity, minAt(lo), maxAt(hi))
                            if (fromUser) {
                                PlusSettings.setShortsOverrideMinSeconds(plugin, minAt(lo) ?: 0)
                                PlusSettings.setShortsOverrideSeconds(plugin, maxAt(hi) ?: 0)
                                onGenresChanged()
                            }
                        }
                        updates += { sync() }
                    }
                    box.addView(label)
                    box.addView(lenSlider)
                    sheet.pluginSections.addView(box)
                }
                // Dual-thumb RangeSlider (minQuality..maxQuality, up to 1080p) per Shorts plugin
                run {
                    val steps = listOf(0, 360, 480, 720, 1080)
                    val density = activity.resources.displayMetrics.density
                    val padH = (16 * density).toInt()
                    val padV = (8 * density).toInt()
                    val box = android.widget.LinearLayout(activity).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        setPadding(padH, padV, padH, padV)
                    }
                    val label = android.widget.TextView(activity).apply {
                        textSize = 14f
                        setTextColor(com.lagradost.cloudstream3.utils.UIHelper.run {
                            activity.colorFromAttribute(R.attr.textColor)
                        })
                    }
                    val rangeSlider = com.google.android.material.slider.RangeSlider(activity).apply {
                        valueFrom = 0f
                        valueTo = steps.lastIndex.toFloat()
                        stepSize = 1f
                        fun formatRange(minQ: Int, maxQ: Int): String =
                            activity.getString(R.string.shorts_quality) + ": " + qualityText(minQ, maxQ)
                        fun sync() {
                            val curMin = shared.minQuality(plugin).coerceIn(0, 1080)
                            val curMax = shared.maxQuality(plugin).coerceIn(360, 1080)
                            val minIdx = steps.indexOfLast { it <= curMin }.coerceIn(0, steps.lastIndex - 1)
                            val maxIdx = steps.indexOfLast { it <= curMax }.coerceIn(minIdx.coerceAtLeast(1), steps.lastIndex)
                            values = listOf(minIdx.toFloat(), maxIdx.toFloat())
                            label.text = formatRange(steps[minIdx], steps[maxIdx])
                        }
                        sync()
                        addOnChangeListener { slider, _, fromUser ->
                            val vals = slider.values
                            val lo = vals.getOrNull(0)?.toInt()?.coerceIn(steps.indices) ?: 0
                            val hi = vals.getOrNull(1)?.toInt()?.coerceIn(lo.coerceAtLeast(1), steps.lastIndex) ?: steps.lastIndex
                            val minQ = steps[lo]
                            val maxQ = steps[hi]
                            label.text = formatRange(minQ, maxQ)
                            if (fromUser) {
                                PlusSettings.setShortsOverrideMinQuality(plugin, minQ)
                                PlusSettings.setShortsOverrideMaxQuality(plugin, maxQ)
                                onGenresChanged()
                            }
                        }
                        updates += { sync() }
                    }
                    box.addView(label)
                    box.addView(rangeSlider)
                    sheet.pluginSections.addView(box)
                }
                // Categories & tags moved below Quality (swapped with Vertical only)
                if (api != null && genres.isNotEmpty()) {
                    val section = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
                    section.sectionTitle.setText(R.string.shorts_site_categories)
                    section.sectionIcon.setImageResource(R.drawable.ic_baseline_filter_list_24)
                    valueBelow(section)
                    fun showGenres() {
                        val sharedObj = com.lagradost.cloudstream3.ui.shorts.ShortsShared
                        val saved = sharedObj.genresFor(plugin, api)
                        val pinned = sharedObj.pinnedTagsFor(plugin)
                        val blocked = sharedObj.blockedRawFor(plugin)
                        val all = sharedObj.siteCategoriesAndTags(api).ifEmpty { genres }
                        val picked = if (saved.isEmpty()) all.take(1)
                        else all.filter { it.first in saved }.ifEmpty { all.take(1) }
                        val orderedPicked = picked.sortedWith(
                            compareBy<Pair<String, String>> { (k, l) ->
                                val r = com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pinned, k)
                                    .takeIf { it > 0 }
                                    ?: com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pinned, l)
                                if (r > 0) r else Int.MAX_VALUE
                            }
                        )
                        val blockedNames = all.filter { it.first in blocked }.map { it.second }
                        val incText = orderedPicked.joinToString(", ") { (k, l) ->
                            val r = com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pinned, k)
                                .takeIf { it > 0 }
                                ?: com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pinned, l)
                            if (r > 0) "#$r $l" else l
                        }
                        section.sectionValue.text = if (blockedNames.isEmpty()) incText
                        else "$incText · ✕ ${blockedNames.joinToString(", ")}"
                    }
                    showGenres()
                    // Refresh live site categories & tags in background so picker always has the full real site list
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                        com.lagradost.cloudstream3.ui.shorts.ShortsShared.refreshLiveCategoriesIfNeeded(api)
                    }
                    section.root.setOnClickListener {
                        val freshGenres = com.lagradost.cloudstream3.ui.shorts.ShortsShared.siteCategoriesAndTags(api)
                            .ifEmpty { genres }
                        pickGenres(activity, plugin, api, freshGenres) {
                            showGenres()
                            onGenresChanged()
                        }
                    }
                    section.root.setOnLongClickListener {
                        val sharedGenres = com.lagradost.cloudstream3.ui.shorts.ShortsShared
                        if (sharedGenres.genresOverridden(plugin) || sharedGenres.pinnedTagsFor(plugin).isNotEmpty()) {
                            sharedGenres.setPinnedTags(plugin, emptyList())
                            sharedGenres.setGenresOverride(plugin, null)
                            PluginExtras.useShortsGenres(api, sharedGenres.genresFor(plugin, api))
                            showGenres()
                            onGenresChanged()
                        }
                        true
                    }
                }

                // Holding a setting returns it to the value chosen for all shorts
                fun resetOnHold(title: Int, reset: () -> Unit) {
                    for (i in 0 until sheet.pluginSections.childCount) {
                        val child = sheet.pluginSections.getChildAt(i)
                        val label = child.findViewById<android.widget.TextView>(R.id.section_title) ?: continue
                        if (label.text?.toString() == activity.getString(title)) {
                            child.setOnLongClickListener {
                                reset()
                                updates.forEach { it(PluginSearchSettings[plugin]) }
                                onGenresChanged()
                                true
                            }
                        }
                    }
                }
                resetOnHold(R.string.shorts_length) { PlusSettings.setShortsOverrideSeconds(plugin, null) }
                resetOnHold(R.string.shorts_quality) {
                    PlusSettings.setShortsOverrideMinQuality(plugin, null)
                    PlusSettings.setShortsOverrideMaxQuality(plugin, null)
                }
                resetOnHold(R.string.shorts_vertical) { PlusSettings.setShortsOverrideVertical(plugin, null) }
            }
        } else {
            // A single plugin has nothing to divide into rows
            // Compact bordered anchored Sort popup (no header, single toggleable Length arrow)
            run {
                val section = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
                section.sectionTitle.setText(R.string.search_sort)
                section.sectionIcon.setImageResource(R.drawable.ic_baseline_sort_24)
                section.root.setOnClickListener {
                    CompactSortDialog.show(
                        activity,
                        PluginSearchSettings[plugin].sort,
                        section.sectionValue
                    ) { picked ->
                        change(PluginSearchSettings[plugin].copy(sort = picked))
                    }
                }
                updates += { settings ->
                    section.sectionValue.text = when (settings.sort) {
                        SearchSort.LONGEST -> activity.getString(R.string.search_sort_length) + " ↓"
                        SearchSort.SHORTEST -> activity.getString(R.string.search_sort_length) + " ↑"
                        else -> activity.getString(settings.sort.label)
                    }
                }
            }

            // Per-plugin dual-thumb Length RangeSlider
            run {
                val density = activity.resources.displayMetrics.density
                val padH = (16 * density).toInt()
                val padV = (8 * density).toInt()
                val box = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(padH, padV, padH, padV)
                }
                val label = android.widget.TextView(activity).apply {
                    textSize = 14f
                    setTextColor(com.lagradost.cloudstream3.utils.UIHelper.run {
                        activity.colorFromAttribute(R.attr.textColor)
                    })
                }
                val rangeSlider = com.google.android.material.slider.RangeSlider(activity).apply {
                    valueFrom = 0f
                    valueTo = LengthScale.last.toFloat()
                    stepSize = 1f
                    setMinSeparationValue(1f)
                    fun sync(settings: PluginSearchSettings) {
                        val s = LengthScale.positionOfMin(settings.minSeconds).coerceAtMost(LengthScale.last - 1)
                        val e = LengthScale.positionOfMax(settings.maxSeconds).coerceAtLeast(s + 1)
                        setValues(s.toFloat(), e.toFloat())
                        label.text = activity.getString(R.string.search_length) + ": " +
                            SearchFilterSheets.lengthName(activity, settings.minSeconds, settings.maxSeconds)
                    }
                    sync(PluginSearchSettings[plugin])
                    addOnChangeListener { _, _, fromUser ->
                        val lo = LengthScale.minAt(values.first().toInt())
                        val hi = LengthScale.maxAt(values.last().toInt())
                        label.text = activity.getString(R.string.search_length) + ": " +
                            SearchFilterSheets.lengthName(activity, lo, hi)
                        if (fromUser) {
                            change(PluginSearchSettings[plugin].copy(minSeconds = lo, maxSeconds = hi))
                        }
                    }
                    updates += { sync(it) }
                }
                box.addView(label)
                box.addView(rangeSlider)
                sheet.pluginSections.addView(box)
            }

            // Per-plugin dual-thumb Quality RangeSlider (144p..1080p)
            run {
                val qualities = listOf(144, 240, 360, 480, 720, 1080)
                val density = activity.resources.displayMetrics.density
                val padH = (16 * density).toInt()
                val padV = (8 * density).toInt()
                val box = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(padH, padV, padH, padV)
                }
                val label = android.widget.TextView(activity).apply {
                    textSize = 14f
                    setTextColor(com.lagradost.cloudstream3.utils.UIHelper.run {
                        activity.colorFromAttribute(R.attr.textColor)
                    })
                }
                val rangeSlider = com.google.android.material.slider.RangeSlider(activity).apply {
                    valueFrom = 0f
                    valueTo = qualities.lastIndex.toFloat()
                    stepSize = 1f
                    fun sync() {
                        val curMin = PlusSettings.pluginMinQuality(plugin)
                        val curMax = PlusSettings.pluginMaxQuality(plugin).coerceAtLeast(curMin)
                        val loIdx = qualities.indexOfFirst { it >= curMin }.takeIf { it >= 0 } ?: 0
                        val hiIdx = qualities.indexOfLast { it <= curMax }.coerceAtLeast(loIdx)
                        setValues(loIdx.toFloat(), hiIdx.toFloat())
                        label.text = activity.getString(R.string.shorts_quality) + ": " +
                            qualities[loIdx] + "p – " + qualities[hiIdx] + "p"
                    }
                    sync()
                    addOnChangeListener { _, _, fromUser ->
                        val loIdx = values.first().toInt().coerceIn(qualities.indices)
                        val hiIdx = values.last().toInt().coerceIn(loIdx, qualities.lastIndex)
                        val loQ = qualities[loIdx]
                        val hiQ = qualities[hiIdx]
                        label.text = activity.getString(R.string.shorts_quality) + ": " +
                            loQ + "p – " + hiQ + "p"
                        if (fromUser) {
                            PlusSettings.setPluginMinQuality(plugin, loQ)
                            PlusSettings.setPluginMaxQuality(plugin, hiQ)
                        }
                    }
                    updates += { sync() }
                }
                box.addView(label)
                box.addView(rangeSlider)
                sheet.pluginSections.addView(box)
            }
        }

        // Categories & tags for every plugin, also the formerly regular ones outside the feed
        if (!forFeed && api != null) {
            val genres = com.lagradost.cloudstream3.ui.shorts.ShortsShared.siteCategoriesAndTags(api)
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
            val section = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
                    section.sectionTitle.setText(R.string.shorts_site_categories)
                    section.sectionIcon.setImageResource(R.drawable.ic_baseline_filter_list_24)
                    valueBelow(section)
                    fun showGenres() {
                        val sharedObj = com.lagradost.cloudstream3.ui.shorts.ShortsShared
                        val saved = sharedObj.genresFor(plugin, api)
                        val pinned = sharedObj.pinnedTagsFor(plugin)
                        val blocked = sharedObj.blockedRawFor(plugin)
                        val all = sharedObj.siteCategoriesAndTags(api).ifEmpty { genres }
                        val picked = if (saved.isEmpty()) all.take(1)
                        else all.filter { it.first in saved }.ifEmpty { all.take(1) }
                        val orderedPicked = picked.sortedWith(
                            compareBy<Pair<String, String>> { (k, l) ->
                                val r = com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pinned, k)
                                    .takeIf { it > 0 }
                                    ?: com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pinned, l)
                                if (r > 0) r else Int.MAX_VALUE
                            }
                        )
                        val blockedNames = all.filter { it.first in blocked }.map { it.second }
                        val incText = orderedPicked.joinToString(", ") { (k, l) ->
                            val r = com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pinned, k)
                                .takeIf { it > 0 }
                                ?: com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pinned, l)
                            if (r > 0) "#$r $l" else l
                        }
                        section.sectionValue.text = if (blockedNames.isEmpty()) incText
                        else "$incText · ✕ ${blockedNames.joinToString(", ")}"
                    }
                    showGenres()
                    // Refresh live site categories & tags in background so picker always has the full real site list
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                        com.lagradost.cloudstream3.ui.shorts.ShortsShared.refreshLiveCategoriesIfNeeded(api)
                    }
                    section.root.setOnClickListener {
                        val freshGenres = com.lagradost.cloudstream3.ui.shorts.ShortsShared.siteCategoriesAndTags(api)
                            .ifEmpty { genres }
                        pickGenres(activity, plugin, api, freshGenres) {
                            showGenres()
                            onGenresChanged()
                        }
                    }
                    section.root.setOnLongClickListener {
                        val sharedGenres = com.lagradost.cloudstream3.ui.shorts.ShortsShared
                        if (sharedGenres.genresOverridden(plugin) || sharedGenres.pinnedTagsFor(plugin).isNotEmpty()) {
                            sharedGenres.setPinnedTags(plugin, emptyList())
                            sharedGenres.setGenresOverride(plugin, null)
                            PluginExtras.useShortsGenres(api, sharedGenres.genresFor(plugin, api))
                            showGenres()
                            onGenresChanged()
                        }
                        true
                    }
                }

        val goodTags = GoodTagsSection(
            inflater = inflater,
            parent = sheet.pluginSections,
            title = R.string.good_tags_plugin,
            about = R.string.good_tags_des,
            readTags = { PlusSettings.shortsCustomTags(plugin).toList() },
            writeTags = { PlusSettings.setShortsCustomTags(plugin, it) },
            readPinned = { com.lagradost.cloudstream3.ui.shorts.ShortsShared.pinnedTagsFor(plugin) },
            writePinned = { com.lagradost.cloudstream3.ui.shorts.ShortsShared.setPinnedTags(plugin, it) },
            onChanged = { onGenresChanged() },
        )
        updates += { goodTags.show() }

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
        dialog.setOnDismissListener {
            goodTags.add()
            words.add()
        }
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
