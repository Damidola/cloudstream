package com.lagradost.cloudstream3.ui

import android.view.Menu
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.PlusSettings

/** The tabs of the bar at the bottom, the user decides which are there and in which order */
enum class NavTabs(
    val key: String, @IdRes val id: Int, @StringRes val title: Int, @DrawableRes val icon: Int,
    /** The settings can not draw one that changes when it is selected */
    @DrawableRes val plainIcon: Int = icon
) {
    HOME(
        "home", R.id.navigation_home, R.string.title_home, R.drawable.home_icon_selector,
        R.drawable.home_icon_outline_24
    ),
    SEARCH("search", R.id.navigation_search, R.string.title_search, R.drawable.search_icon),
    SHORTS("shorts", R.id.navigation_shorts, R.string.shorts, R.drawable.shorts_24),
    LIBRARY(
        "library", R.id.navigation_library, R.string.library, R.drawable.library_icon_selector,
        R.drawable.ic_baseline_bookmark_24
    ),
    DOWNLOADS(
        "downloads", R.id.navigation_downloads, R.string.title_downloads,
        R.drawable.netflix_download
    ),
    HISTORY(
        "history", R.id.navigation_history, R.string.history_title,
        R.drawable.history_toggle_off_24px
    ),
    SETTINGS(
        "settings", R.id.navigation_settings, R.string.title_settings,
        R.drawable.settings_icon_selector
    );

    companion object {
        val DEFAULT = listOf(HOME, SEARCH, SHORTS, LIBRARY, SETTINGS)

        /** @param saved Null if nothing was changed. Without the settings there is no way back. */
        fun shown(saved: List<String>?): List<NavTabs> {
            val tabs = saved?.mapNotNull { key -> entries.find { it.key == key } }?.distinct()
                ?.ifEmpty { null } ?: DEFAULT
            return if (SETTINGS in tabs) tabs else tabs + SETTINGS
        }

        fun shown() = shown(PlusSettings.navTabs)

        /** They have to be opened from the settings */
        fun missing() = shown().let { shown -> entries.filter { it !in shown } }

        fun fill(menu: Menu) {
            val tabs = shown()
            if (menu.size() == tabs.size &&
                tabs.indices.all { menu.getItem(it).itemId == tabs[it].id }
            ) return
            menu.clear()
            tabs.forEachIndexed { index, tab ->
                menu.add(Menu.NONE, tab.id, index, tab.title).setIcon(tab.icon)
            }
        }
    }
}
