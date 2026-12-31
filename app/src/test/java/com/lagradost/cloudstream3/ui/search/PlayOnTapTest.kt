package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.ui.result.START_ACTION_PLAY
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace
import org.junit.Assert.*
import org.junit.Test

class PlayOnTapTest {
    private val keys = mapOf(
        PlayOnTapPlace.HOME to "plus_play_at_once_home",
        PlayOnTapPlace.SEARCH to "plus_play_at_once_search",
        PlayOnTapPlace.PLUGIN to "plus_play_at_once_plugin",
        PlayOnTapPlace.LIBRARY to "plus_play_at_once_library",
        PlayOnTapPlace.RECOMMENDATIONS to "plus_play_at_once_recommendations",
        PlayOnTapPlace.HISTORY to "plus_play_at_once_history",
    )

    private fun action(place: PlayOnTapPlace, prefs: Map<String, Boolean>, phone: Boolean = true) =
        PlusSettings.playActionFor(place, phone) { key, default -> prefs[key] ?: default }

    @Test fun masterSwitchDisablesEveryPlace() {
        val prefs = keys.values.associateWith { true }.toMutableMap()
        for (place in keys.keys) assertEquals(0, action(place, prefs))
        prefs["plus_play_at_once"] = false
        for (place in keys.keys) assertEquals(0, action(place, prefs))
    }

    @Test fun masterSwitchUsesDefaultsOfEachPlace() {
        val prefs = mapOf("plus_play_at_once" to true)
        for (place in PlayOnTapPlace.entries) {
            val details = place == PlayOnTapPlace.LIBRARY || place == PlayOnTapPlace.HISTORY
            assertEquals(if (details) 0 else START_ACTION_PLAY, action(place, prefs))
        }
    }

    @Test fun eachPlaceCanBeEnabledAndDisabledIndependently() {
        for ((place, key) in keys) {
            val enabled = keys.values.associateWith { false }.toMutableMap()
            enabled["plus_play_at_once"] = true
            enabled[key] = true
            for (other in keys.keys)
                assertEquals(if (other == place) START_ACTION_PLAY else 0, action(other, enabled))
            assertEquals(0, action(place, enabled, phone = false))
            enabled[key] = false
            assertEquals(0, action(place, enabled))
        }
    }
}
