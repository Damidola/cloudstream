package com.lagradost.cloudstream3.utils

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context

/** Settings that only this fork has, the same keys are used in UIPreferences */
object PlusSettings {
    private const val RANDOM_KEY = "plus_random_on_home"
    private const val CAST_KEY = "plus_cast_button"
    private const val PARALLEL_KEY = "plus_search_parallel"
    private const val COLUMNS_KEY = "plus_home_columns2"

    private const val HOME_ORDER_KEY = "plus_home_order"
    private const val CLIPS_KEY = "plus_card_clips"
    private const val SHORTS_MINUTES_KEY = "plus_shorts_minutes"
    private const val SHORTS_VERTICAL_KEY = "plus_shorts_vertical"
    private const val SHORTS_QUERY_KEY = "plus_shorts_query"
    private const val SHORTS_SITES_KEY = "plus_shorts_sites"

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    /** Random videos at the top of the homepage */
    var randomOnHome: Boolean
        get() = preferences?.getBoolean(RANDOM_KEY, false) ?: false
        set(value) {
            preferences?.edit { putBoolean(RANDOM_KEY, value) }
        }

    /** Buttons to play on a TV */
    val castEnabled: Boolean
        get() = preferences?.getBoolean(CAST_KEY, false) ?: false

    /** How many sites are searched at the same time */
    val searchParallel: Int
        get() = (preferences?.getInt(PARALLEL_KEY, 6) ?: 6).coerceAtLeast(1)

    /** Columns when choosing a site for the homepage */
    var homeColumns: Int
        get() = (preferences?.getInt(COLUMNS_KEY, 3) ?: 3).coerceIn(1, 4)
        set(value) {
            preferences?.edit { putInt(COLUMNS_KEY, value) }
        }

    /** Sites when choosing the homepage, null until something was moved */
    var homeOrder: List<String>?
        get() = getList(HOME_ORDER_KEY)
        set(value) = setList(HOME_ORDER_KEY, value.orEmpty())

    /** Play the short clips of the sites on the cards */
    val cardClips: Boolean
        get() = preferences?.getBoolean(CLIPS_KEY, true) ?: true

    /** Longest video in the feed in minutes, 0 for any */
    var shortsMinutes: Int
        get() = preferences?.getInt(SHORTS_MINUTES_KEY, 5) ?: 5
        set(value) {
            preferences?.edit { putInt(SHORTS_MINUTES_KEY, value) }
        }

    var shortsVertical: Boolean
        get() = preferences?.getBoolean(SHORTS_VERTICAL_KEY, true) ?: true
        set(value) {
            preferences?.edit { putBoolean(SHORTS_VERTICAL_KEY, value) }
        }

    /** What the feed searches, blank for a mix */
    var shortsQuery: String
        get() = preferences?.getString(SHORTS_QUERY_KEY, null).orEmpty()
        set(value) {
            preferences?.edit { putString(SHORTS_QUERY_KEY, value) }
        }

    /** Empty for all sites */
    var shortsSites: List<String>
        get() = getList(SHORTS_SITES_KEY).orEmpty()
        set(value) = setList(SHORTS_SITES_KEY, value)

    private fun getList(key: String): List<String>? =
        preferences?.getString(key, null)?.split("\n")?.filter { it.isNotBlank() }

    private fun setList(key: String, value: List<String>) {
        preferences?.edit { putString(key, value.joinToString("\n")) }
    }
}
