package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.player.PlayerTabSnapshot
import com.lagradost.cloudstream3.ui.search.SiteBrowserBottomBar
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v57: bottom tab bar stays visible on sites opened from Search, no Home flash around a
 * preserved Home video, and plugin sites show no gray skeleton cards. */
class V57SiteBarPlayerTabsCoversTest {
    private fun src(rel: String): String {
        val f = listOf(File(rel), File("app/$rel"), File("../app/$rel")).first { it.exists() }
        return f.readText()
    }

    @Test
    fun siteFromSearchKeepsBottomBarAndHidesOnlyForOtherTabs() {
        assertTrue(SiteBrowserBottomBar.keepsBottomBar(R.id.navigation_search, isPhonePortrait = true))
        assertFalse(SiteBrowserBottomBar.keepsBottomBar(R.id.navigation_home, isPhonePortrait = true))
        assertFalse(SiteBrowserBottomBar.keepsBottomBar(R.id.navigation_search, isPhonePortrait = false))
        assertEquals(1800, SiteBrowserBottomBar.windowHeight(0, 1800, 1950))
        assertEquals(1950, SiteBrowserBottomBar.windowHeight(0, 0, 1950))

        val search = R.id.navigation_search
        assertEquals(
            SiteBrowserBottomBar.TabAction.HIDE_FOR_TAB,
            SiteBrowserBottomBar.onDestination(R.id.navigation_shorts, search, false, false, false)
        )
        assertEquals(
            SiteBrowserBottomBar.TabAction.SHOW_AFTER_TAB,
            SiteBrowserBottomBar.onDestination(search, search, false, true, false)
        )
        assertEquals(
            SiteBrowserBottomBar.TabAction.NONE,
            SiteBrowserBottomBar.onDestination(R.id.navigation_player, search, true, false, true)
        )
        assertEquals(
            SiteBrowserBottomBar.TabAction.NONE,
            SiteBrowserBottomBar.onDestination(search, search, false, false, false)
        )

        val dialog = src("src/main/java/com/lagradost/cloudstream3/ui/search/PluginSiteBrowserDialog.kt")
        assertTrue(dialog.contains("fitAboveBottomBar(dialog)"))
        assertTrue(dialog.contains("FLAG_NOT_TOUCH_MODAL"))
        assertTrue(dialog.contains("dialog.setCanceledOnTouchOutside(false)"))
    }

    @Test
    fun preservedHomeVideoNeverFlashesHomeAroundTikTok() {
        assertTrue(PlayerTabSnapshot.shouldCoverReturn(R.id.navigation_home, R.id.navigation_home, true))
        assertFalse(PlayerTabSnapshot.shouldCoverReturn(R.id.navigation_shorts, R.id.navigation_home, true))
        assertFalse(PlayerTabSnapshot.shouldCoverReturn(R.id.navigation_home, null, true))
        assertFalse(PlayerTabSnapshot.shouldCoverReturn(R.id.navigation_home, R.id.navigation_home, false))

        val main = src("src/main/java/com/lagradost/cloudstream3/MainActivity.kt")
        val hold = main.indexOf("PlayerTabSnapshot.holdLeavingPlayer(this, originTab)")
        val preserve = main.indexOf("activePlayer!!.preserveForTabSwitch(originTab!!, destinationId)")
        assertTrue("picture is captured before the player surface is detached", hold in 0 until preserve)
        assertTrue(main.contains("PlayerTabSnapshot.coverReturn(this, destinationId)"))
        assertTrue(main.contains("hostFm.executePendingTransactions()"))
        val snap = src("src/main/java/com/lagradost/cloudstream3/ui/player/PlayerTabSnapshot.kt")
        assertTrue(snap.contains("texture.getBitmap()"))
    }

    @Test
    fun pluginSitesShowNoGraySkeletonCardsAndPreloadCoversImmediately() {
        val dialog = src("src/main/java/com/lagradost/cloudstream3/ui/search/PluginSiteBrowserDialog.kt")
        assertFalse(dialog.contains("SiteSkeletonCard.batch("))
        assertTrue(dialog.contains("pageAdapter.grayCoverPlaceholder = false"))
        assertFalse(dialog.contains("delay(250L)\n                    preloadOtherCategories"))
        assertTrue(dialog.contains("preloadOtherCategories()"))
        assertTrue(dialog.contains("initialTab.displayedCards = applyFilterAndSort(initialTab.items)"))
    }
}

class V57FeedDiversityTest {
    @Test
    fun shortsPluginsCannotMonopolizeTheFeed() {
        val d = com.lagradost.cloudstream3.ui.shorts.ShortsDiversity()
        repeat(6) { d.record(true) }
        assertTrue(d.nativeDominates())
        assertFalse(com.lagradost.cloudstream3.ui.shorts.ShortsDiversity.allowFastPreference(true, d.nativeDominates()))
        repeat(8) { d.record(false) }
        assertFalse(d.nativeDominates())
        assertTrue(com.lagradost.cloudstream3.ui.shorts.ShortsDiversity.allowFastPreference(true, d.nativeDominates()))
    }

    @Test
    fun feedKeepsGoingDeeperSoDownwardScrollingNeverRunsDry() {
        val cycle = com.lagradost.cloudstream3.ui.shorts.ShortsPageCycle(100)
        var expected = 1
        repeat(6) {
            assertEquals(expected, cycle.start("site"))
            cycle.finish("site", nextPage = expected + 100, lastPage = expected + 99, hasNext = true, startedAt = expected)
            cycle.nextCycle()
            expected += 100
        }
        assertEquals(601, cycle.start("site"))
        val vm = java.io.File("app/src/main/java/com/lagradost/cloudstream3/ui/shorts/ShortsViewModel.kt").let { if (it.exists()) it else java.io.File("src/main/java/com/lagradost/cloudstream3/ui/shorts/ShortsViewModel.kt") }.readText()
        assertTrue(vm.contains("ShortsDiversity.allowFastPreference("))
    }
}
