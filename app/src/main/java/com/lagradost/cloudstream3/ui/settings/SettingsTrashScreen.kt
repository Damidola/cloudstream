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
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream4.rememberAppSettings
import com.mihon.presentation.settings.Preference
import com.mihon.presentation.settings.SearchableSettings
import com.mihon.presentation.settings.collectAsState
import kotlinx.collections.immutable.persistentListOf

private const val OWN_NUMBER = -1

/** Rarely used settings moved out of Other and Layout */
object SettingsTrashScreen : SearchableSettings {
    private fun askNumber(title: Int, old: Int, min: Int, onPicked: (Int) -> Unit) {
        val activity = activity ?: return
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(3))
            if (old >= min) setText(old.toString())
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
    override fun getTitleRes(): String = stringResource(R.string.settings_trash)

    @Composable
    override fun getPreferences(): List<Preference> {
        val settings = rememberAppSettings()
        val related by settings.ui.firstRelated.collectAsState()

        return persistentListOf(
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
                        entries = SearchQuality.entries.associateWith { with(SettingsUIScreen) { stringResource(it.toStringRes()) } }
                    ),
                    Preference.PreferenceItem.MultiSelectListPreference(
                        title = stringResource(R.string.display_subbed_dubbed_settings),
                        icon = painterResource(R.drawable.audio_capture_24px),
                        preference = settings.provider.displayDubSub,
                        entries = mapOf(
                            DubStatus.None.name to stringResource(R.string.none),
                            DubStatus.Dubbed.name to stringResource(R.string.app_dubbed_text),
                            DubStatus.Subbed.name to stringResource(R.string.app_subbed_text),
                        )
                    ),
                )
            )
        )
    }
}
