package com.lagradost.cloudstream3.ui.settings

import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.lagradost.cloudstream4.rememberAppSettings
import com.mihon.presentation.settings.Preference
import com.mihon.presentation.settings.SearchableSettings
import com.mihon.presentation.settings.collectAsState
import kotlinx.collections.immutable.persistentListOf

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

    @Composable
    override fun getTitleRes(): String = stringResource(R.string.settings_plus)

    @Composable
    override fun getPreferences(): List<Preference> {
        val settings = rememberAppSettings()
        val parallel by settings.ui.searchParallel.collectAsState()
        val autoDownload by settings.ui.autoDownload.collectAsState()
        val autoSize by settings.ui.autoDownloadSize.collectAsState()
        val related by settings.ui.firstRelated.collectAsState()

        return persistentListOf(
            Preference.PreferenceGroup(
                title = stringResource(R.string.stop_words_lists),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.stop_words_regular),
                        icon = painterResource(R.drawable.ic_baseline_filter_list_24),
                        onClick = { activity?.let { CommonStopWordsDialog.show(it, shorts = false) } }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.stop_words_shorts),
                        icon = painterResource(R.drawable.ic_baseline_filter_list_24),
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
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.playAtOnce,
                        title = stringResource(R.string.play_at_once),
                        subtitle = stringResource(R.string.play_at_once_des),
                        icon = painterResource(R.drawable.ic_baseline_ondemand_video_24)
                    ),
                )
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
                                SearchConcurrency.current()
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
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.plus_group_privacy),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.watch_history),
                        subtitle = stringResource(R.string.watch_history_des),
                        icon = painterResource(R.drawable.history_toggle_off_24px),
                        onClick = { activity?.let { ShortsHistoryDialog(it, WatchHistory).show() } }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.incognito,
                        title = stringResource(R.string.incognito),
                        subtitle = stringResource(R.string.incognito_des),
                        icon = painterResource(R.drawable.incognito_24px)
                    ),
                )
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.settings_trash),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.firstRelated,
                        title = stringResource(R.string.first_related),
                        icon = painterResource(R.drawable.play_arrow_24px),
                        entries = linkedMapOf(
                            PlusSettings.FIRST_RELATED_AUTO to stringResource(R.string.first_related_auto)
                        ) + (listOf(0, 2, 4) + listOf(related).filter { it >= 0 }).distinct().sorted()
                            .associateWith { it.toString() } +
                                mapOf(OWN_NUMBER to stringResource(R.string.own_number)),
                        onValueChanged = { newValue ->
                            if (newValue == OWN_NUMBER)
                                askNumber(
                                    R.string.first_related,
                                    if (related >= 0) related else PlusSettings.firstRelated, 0
                                ) {
                                    settings.ui.firstRelated.set(it.coerceAtMost(50))
                                }
                            newValue != OWN_NUMBER
                        }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.allWatchTypes,
                        title = stringResource(R.string.watch_types),
                        subtitle = stringResource(R.string.watch_types_des),
                        icon = painterResource(R.drawable.ic_baseline_bookmark_24),
                        onValueChanged = { newValue ->
                            settings.ui.allWatchTypes.set(newValue)
                            AccountManager.localListApi.requireLibraryRefresh = true
                            MainActivity.bookmarksUpdatedEvent(true)
                            MainActivity.reloadLibraryEvent(true)
                            false
                        }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.planInMenu,
                        title = stringResource(R.string.plan_in_menu),
                        icon = painterResource(R.drawable.ic_baseline_bookmark_border_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.above1080,
                        title = stringResource(R.string.above_1080),
                        icon = painterResource(R.drawable.ic_baseline_hd_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.castButton,
                        title = stringResource(R.string.cast_button_settings),
                        icon = painterResource(R.drawable.cast)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.trailersEnabled,
                        title = stringResource(R.string.show_trailers_settings),
                        icon = painterResource(R.drawable.baseline_theaters_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.kitsuPostersEnabled,
                        title = stringResource(R.string.kitsu_settings),
                        icon = painterResource(R.drawable.kitsu_icon)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.castEnabled,
                        title = stringResource(R.string.show_cast_in_details),
                        icon = painterResource(R.drawable.face_24px)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.fillersEnabled,
                        title = stringResource(R.string.show_fillers_settings),
                        icon = painterResource(R.drawable.skip_next_24px)
                    ),
                    Preference.PreferenceItem.MultiSelectListPreference(
                        preference = settings.ui.filterQuality,
                        title = stringResource(R.string.pref_filter_search_quality),
                        icon = painterResource(R.drawable.filter_alt_24px),
                        entries = com.lagradost.cloudstream3.SearchQuality.entries.associateWith {
                            stringResource(with(SettingsUIScreen) { it.toStringRes() })
                        }
                    ),
                    Preference.PreferenceItem.MultiSelectListPreference(
                        title = stringResource(R.string.display_subbed_dubbed_settings),
                        icon = painterResource(R.drawable.audio_capture_24px),
                        preference = settings.provider.displayDubSub,
                        entries = mapOf(
                            com.lagradost.cloudstream3.DubStatus.None.name to stringResource(R.string.none),
                            com.lagradost.cloudstream3.DubStatus.Dubbed.name to stringResource(R.string.app_dubbed_text),
                            com.lagradost.cloudstream3.DubStatus.Subbed.name to stringResource(R.string.app_subbed_text),
                        )
                    ),
                )
            )
        )
    }
}
