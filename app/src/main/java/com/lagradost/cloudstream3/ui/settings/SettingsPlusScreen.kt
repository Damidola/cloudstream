package com.lagradost.cloudstream3.ui.settings

import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.ui.clear
import com.lagradost.cloudstream3.ui.home.HomeChildItemAdapter
import com.lagradost.cloudstream3.ui.home.ParentItemAdapter
import com.lagradost.cloudstream3.ui.search.CommonStopWordsDialog
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.search.SearchConcurrency
import com.lagradost.cloudstream3.ui.shorts.ShortsHistoryDialog
import com.lagradost.cloudstream3.ui.shorts.WatchHistory
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream4.rememberAppSettings
import com.mihon.presentation.settings.Preference
import com.mihon.presentation.settings.SearchableSettings
import com.mihon.presentation.settings.collectAsState
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

private const val ALL_SITES = 1000
private const val OWN_NUMBER = -1

/** Everything that only this fork has */
object SettingsPlusScreen : SearchableSettings {
    private fun askNumber(title: Int, old: Int, min: Int, onPicked: (Int) -> Unit) {
        val activity = activity ?: return
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(3))
            if (old < ALL_SITES) setText(old.toString())
            setSelection(text.length)
        }
        val padding = (20 * activity.resources.displayMetrics.density).toInt()
        val frame = FrameLayout(activity).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        AlertDialog.Builder(activity, R.style.AlertDialogCustom)
            .setTitle(title).setView(frame)
            .setPositiveButton(R.string.ok) { _, _ ->
                input.text.toString().toIntOrNull()?.takeIf { it >= min }?.let(onPicked)
            }
            .setNegativeButton(R.string.cancel, null).show()
        input.requestFocus()
    }

    private fun showLastCrashLogDialog() {
        val act = activity ?: return
        val raw = com.lagradost.cloudstream3.utils.AnrWatchdog.readLatestLog(act.filesDir)
        val text = raw?.take(40_000) ?: act.getString(R.string.last_crash_log_empty)
        val pad = (16 * act.resources.displayMetrics.density).toInt()
        val tv = android.widget.TextView(act).apply {
            this.text = text
            textSize = 11.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(pad, pad / 2, pad, pad)
        }
        val scroll = android.widget.ScrollView(act).apply { addView(tv) }
        val builder = AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setTitle(R.string.last_crash_log)
            .setView(scroll)
            .setPositiveButton(android.R.string.copy) { _, _ ->
                val cm = act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Crash / ANR log", raw ?: text))
                com.lagradost.cloudstream3.CommonActivity.showToast(R.string.last_crash_log_copied)
            }
            .setNegativeButton(R.string.cancel, null)
        if (raw != null) {
            builder.setNeutralButton(R.string.last_crash_log_share_txt) { _, _ ->
                runCatching {
                    val txtFile = com.lagradost.cloudstream3.utils.AnrWatchdog.createShareableTxt(act, raw)
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        act,
                        "${act.packageName}.provider",
                        txtFile
                    )
                    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        putExtra(android.content.Intent.EXTRA_SUBJECT, txtFile.name)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    act.startActivity(android.content.Intent.createChooser(intent, txtFile.name))
                }.onFailure {
                    com.lagradost.cloudstream3.mvvm.logError(it)
                }
            }
        }
        builder.show()
    }

    @Composable
    override fun getTitleRes(): String = stringResource(R.string.settings_plus)

    @Composable
    override fun getPreferences(): List<Preference> {
        val settings = rememberAppSettings()
        // Querying memory and network goes through system services; do it once per screen.
        val autoSearchCount = remember { SearchConcurrency.current() }
        val parallel by settings.ui.searchParallel.collectAsState()
        val playAtOnceEnabled by settings.ui.playAtOnce.collectAsState()
        val autoDownload by settings.ui.autoDownload.collectAsState()
        val autoSize by settings.ui.autoDownloadSize.collectAsState()

        return persistentListOf(
            Preference.PreferenceGroup(
                title = stringResource(R.string.stop_words_lists),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.stop_words_regular),
                        icon = painterResource(R.drawable.ic_baseline_extension_24),
                        onClick = { activity?.let { CommonStopWordsDialog.show(it, shorts = false) } }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.stop_words_shorts),
                        icon = painterResource(R.drawable.baseline_theaters_24),
                        onClick = { activity?.let { CommonStopWordsDialog.show(it, shorts = true) } }
                    ),
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.plus_group_interface),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.nav_tabs),
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        onClick = { activity?.let { NavTabsDialog.show(it) } }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.randomOnHome,
                        title = stringResource(R.string.plugin_search_random),
                        subtitle = stringResource(R.string.random_on_home_des),
                        icon = painterResource(R.drawable.shuffle_24px)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.watchedProgressCards,
                        title = stringResource(R.string.watched_progress_cards),
                        subtitle = stringResource(R.string.watched_progress_cards_des),
                        icon = painterResource(R.drawable.ic_baseline_ondemand_video_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.hapticsEnabled,
                        title = stringResource(R.string.haptics_enabled),
                        subtitle = stringResource(R.string.haptics_enabled_des),
                        icon = painterResource(R.drawable.ic_baseline_tune_24)
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.bottomTitle,
                        title = stringResource(R.string.title_place),
                        icon = painterResource(R.drawable.title_24px),
                        entries = mapOf(
                            true to stringResource(R.string.title_below),
                            false to stringResource(R.string.title_on_cover)
                        ),
                        onValueChanged = { newValue ->
                            settings.ui.bottomTitle.set(newValue)
                            HomeChildItemAdapter.sharedPool.clear()
                            ParentItemAdapter.sharedPool.clear()
                            SearchAdapter.sharedPool.clear()
                            // Every card is another one
                            activity?.recreate()
                            false
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.titleLines,
                        title = stringResource(R.string.title_lines),
                        icon = painterResource(R.drawable.ic_baseline_text_format_24),
                        entries = mapOf(
                            3 to "3", 2 to "2", 1 to "1",
                            0 to stringResource(R.string.title_lines_none)
                        )
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.cardClips,
                        title = stringResource(R.string.card_clips),
                        subtitle = stringResource(R.string.card_clips_des),
                        icon = painterResource(R.drawable.play_arrow_24px)
                    ),
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.plus_group_video_page),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.descriptions,
                        title = stringResource(R.string.descriptions),
                        subtitle = stringResource(R.string.descriptions_des),
                        icon = painterResource(R.drawable.ic_baseline_text_format_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.classicRecommendations,
                        title = stringResource(R.string.classic_recommendations),
                        subtitle = stringResource(R.string.classic_recommendations_des),
                        icon = painterResource(R.drawable.baseline_grid_view_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.openHorizontalVertically,
                        title = stringResource(R.string.open_horizontal_vertically),
                        subtitle = stringResource(R.string.open_horizontal_vertically_des),
                        icon = painterResource(R.drawable.baseline_grid_view_24)
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.tagRows,
                        title = stringResource(R.string.tag_rows),
                        icon = painterResource(R.drawable.ic_baseline_text_format_24),
                        entries = listOf(1, 2, 3, 4, 5, 6, 7, 8, 10).associateWith { it.toString() } +
                                mapOf(0 to stringResource(R.string.tag_rows_all))
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.relatedColumns,
                        title = stringResource(R.string.related_columns),
                        icon = painterResource(R.drawable.baseline_grid_view_24),
                        entries = linkedMapOf(1 to "1", 2 to "2", 3 to "3")
                    ),

                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.plus_group_playback),
                preferenceItems = buildList {
                    add(
                        Preference.PreferenceItem.SwitchPreference(
                            preference = settings.ui.playAtOnce,
                            title = stringResource(R.string.play_at_once),
                            subtitle = stringResource(R.string.play_at_once_des),
                            icon = painterResource(R.drawable.ic_baseline_ondemand_video_24)
                        )
                    )
                    if (playAtOnceEnabled) {
                        add(
                            Preference.PreferenceItem.SwitchPreference(
                                preference = settings.ui.playAtOnceHome,
                                title = stringResource(R.string.play_at_once_home)
                            )
                        )
                        add(
                            Preference.PreferenceItem.SwitchPreference(
                                preference = settings.ui.playAtOnceSearch,
                                title = stringResource(R.string.play_at_once_search)
                            )
                        )
                        add(
                            Preference.PreferenceItem.SwitchPreference(
                                preference = settings.ui.playAtOncePlugin,
                                title = stringResource(R.string.play_at_once_plugin)
                            )
                        )
                        add(
                            Preference.PreferenceItem.SwitchPreference(
                                preference = settings.ui.playAtOnceLibrary,
                                title = stringResource(R.string.play_at_once_library)
                            )
                        )
                        add(
                            Preference.PreferenceItem.SwitchPreference(
                                preference = settings.ui.playAtOnceRecommendations,
                                title = stringResource(R.string.play_at_once_recommendations)
                            )
                        )
                        add(
                            Preference.PreferenceItem.SwitchPreference(
                                preference = settings.ui.playAtOnceHistory,
                                title = stringResource(R.string.play_at_once_history)
                            )
                        )
                    }
                }.toPersistentList()
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.plus_group_search),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.searchParallel,
                        title = stringResource(R.string.search_parallel),
                        icon = painterResource(R.drawable.search_icon),
                        entries = mapOf(
                            SearchConcurrency.AUTO to stringResource(
                                R.string.search_parallel_auto,
                                autoSearchCount
                            )
                        ) + (listOf(1, 2, 4, 8, 12, 16, 24, parallel)
                            .filter { it in 1 until ALL_SITES }
                            .distinct().sorted().associateWith { it.toString() }) + mapOf(
                            ALL_SITES to stringResource(R.string.search_parallel_all),
                            OWN_NUMBER to stringResource(R.string.own_number)
                        ),
                        onValueChanged = { newValue ->
                            if (newValue == OWN_NUMBER) {
                                val initial = if (parallel <= SearchConcurrency.AUTO) SearchConcurrency.current() else parallel
                                askNumber(R.string.search_parallel, initial, 1) {
                                    settings.ui.searchParallel.set(it)
                                }
                            }
                            newValue != OWN_NUMBER
                        }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.singleResultsLast,
                        title = stringResource(R.string.single_results_last),
                        icon = painterResource(R.drawable.sort_down_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.compactHistory,
                        title = stringResource(R.string.compact_history),
                        icon = painterResource(R.drawable.history_toggle_off_24px)
                    ),
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.plus_group_bookmarks),
                preferenceItems = persistentListOf(

                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.autoDownload,
                        title = stringResource(R.string.auto_download),
                        subtitle = stringResource(R.string.auto_download_des),
                        icon = painterResource(R.drawable.netflix_download)
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = settings.ui.autoDownloadSize,
                        title = stringResource(R.string.auto_download_size),
                        valueRange = PlusSettings.AUTO_SIZES.indices,
                        valueString = stringResource(
                            R.string.auto_download_mb,
                            PlusSettings.AUTO_SIZES[autoSize.coerceIn(PlusSettings.AUTO_SIZES.indices)]
                        ),
                        enabled = autoDownload,
                        icon = painterResource(R.drawable.netflix_download)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.autoDownloadWifiOnly,
                        title = stringResource(R.string.auto_download_wifi_only),
                        subtitle = stringResource(R.string.auto_download_wifi_only_des),
                        enabled = autoDownload,
                        icon = painterResource(R.drawable.netflix_download)
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.maxConcurrentDownloads,
                        title = stringResource(R.string.max_concurrent_downloads),
                        subtitle = stringResource(R.string.max_concurrent_downloads_des),
                        icon = painterResource(R.drawable.netflix_download),
                        entries = mapOf(1 to "1", 2 to "2", 3 to "3"),
                    ),
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.plus_group_privacy),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.incognito,
                        title = stringResource(R.string.incognito),
                        subtitle = stringResource(R.string.incognito_des),
                        icon = painterResource(R.drawable.incognito_24px)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.hideInRecents,
                        title = stringResource(R.string.hide_recents),
                        subtitle = stringResource(R.string.hide_recents_des),
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        onValueChanged = { newValue ->
                            settings.ui.hideInRecents.set(newValue)
                            activity?.let { PlusSettings.applyHideInRecents(it) }
                            false
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.memory_cache_title),
                        subtitle = stringResource(R.string.memory_cache_des),
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        onClick = { activity?.let { MemoryCacheMonitorDialog.show(it) } }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.last_crash_log),
                        subtitle = stringResource(R.string.last_crash_log_des),
                        icon = painterResource(R.drawable.ic_outline_info_24),
                        onClick = { showLastCrashLogDialog() }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.hidden_videos),
                        icon = painterResource(R.drawable.ic_baseline_visibility_off_24),
                        onClick = {
                            activity?.let { com.lagradost.cloudstream3.ui.HiddenVideosDialog(it).show() }
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.settings_trash),
                        icon = painterResource(R.drawable.ic_baseline_delete_outline_24),
                        onClick = {
                            activity?.navigate(R.id.action_navigation_global_to_navigation_settings_trash)
                        }
                    ),
                )
            )
        )
    }
}
