package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.R

/**
 * A plugin site opened from Search keeps the bottom tab bar (Home / Search / TikTok / Library /
 * Downloads / Settings) visible and clickable: the site window ends right above the bar.
 */
internal object SiteBrowserBottomBar {
    /** Only sites opened from the Search tab leave the bottom bar visible. */
    fun keepsBottomBar(returnDestinationId: Int, isPhonePortrait: Boolean): Boolean =
        isPhonePortrait && returnDestinationId == R.id.navigation_search

    /** Height of the site window so that it ends at the top of the bottom bar. */
    fun windowHeight(windowTopOnScreen: Int, bottomBarTopOnScreen: Int, fullHeight: Int): Int {
        val h = bottomBarTopOnScreen - windowTopOnScreen
        return if (h in 1..fullHeight) h else fullHeight
    }

    enum class TabAction { NONE, HIDE_FOR_TAB, SHOW_AFTER_TAB }

    /**
     * While the site is open above the bottom bar, another bottom tab hides the site so it never
     * covers that tab; coming back to Search shows the same site again.
     */
    fun onDestination(
        destinationId: Int,
        returnDestinationId: Int,
        hiddenForResult: Boolean,
        hiddenForTab: Boolean,
        isResultDestination: Boolean,
    ): TabAction {
        if (hiddenForResult) return TabAction.NONE
        if (destinationId == returnDestinationId) {
            return if (hiddenForTab) TabAction.SHOW_AFTER_TAB else TabAction.NONE
        }
        if (isResultDestination) return TabAction.NONE
        return if (hiddenForTab) TabAction.NONE else TabAction.HIDE_FOR_TAB
    }
}
