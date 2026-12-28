package com.lagradost.cloudstream3.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.ui.HiddenVideosDialog
import com.lagradost.cloudstream4.rememberAppSettings
import com.mihon.presentation.settings.Preference
import com.mihon.presentation.settings.SearchableSettings
import kotlinx.collections.immutable.persistentListOf

/** Everything that only this fork has */
object SettingsPlusScreen : SearchableSettings {
    @Composable
    override fun getTitleRes(): String = stringResource(R.string.settings_plus)

    @Composable
    override fun getPreferences(): List<Preference> {
        val settings = rememberAppSettings()

        return persistentListOf(
            Preference.PreferenceGroup(
                title = stringResource(R.string.settings_plus),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.allWatchTypes,
                        title = stringResource(R.string.watch_types),
                        subtitle = stringResource(R.string.watch_types_des),
                        icon = painterResource(R.drawable.ic_baseline_bookmark_24),
                        onValueChanged = { newValue ->
                            // Has to be set before everything is loaded again
                            settings.ui.allWatchTypes.set(newValue)
                            AccountManager.localListApi.requireLibraryRefresh = true
                            MainActivity.bookmarksUpdatedEvent(true)
                            MainActivity.reloadLibraryEvent(true)
                            false
                        }
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(R.string.hidden_videos),
                        subtitle = stringResource(R.string.hidden_videos_des),
                        icon = painterResource(R.drawable.ic_baseline_visibility_off_24),
                        onClick = { activity?.let { HiddenVideosDialog(it).show() } }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.playAtOnce,
                        title = stringResource(R.string.play_at_once),
                        subtitle = stringResource(R.string.play_at_once_des),
                        icon = painterResource(R.drawable.ic_baseline_ondemand_video_24)
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.searchParallel,
                        title = stringResource(R.string.search_parallel),
                        subtitle = stringResource(R.string.search_parallel_des),
                        icon = painterResource(R.drawable.search_icon),
                        entries = mapOf(
                            2 to "2", 4 to "4", 6 to "6", 10 to "10", 15 to "15",
                            1000 to stringResource(R.string.search_parallel_all)
                        )
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.cardClips,
                        title = stringResource(R.string.card_clips),
                        subtitle = stringResource(R.string.card_clips_des),
                        icon = painterResource(R.drawable.play_arrow_24px)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.castButton,
                        title = stringResource(R.string.cast_button_settings),
                        subtitle = stringResource(R.string.cast_button_settings_des),
                        icon = painterResource(R.drawable.cast)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.randomOnHome,
                        title = stringResource(R.string.plugin_search_random),
                        subtitle = stringResource(R.string.random_on_home_des),
                        icon = painterResource(R.drawable.shuffle_24px)
                    ),
                )
            )
        )
    }
}
