package com.lagradost.cloudstream3.utils

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context

/** Settings that only this fork has, the same keys are used in UIPreferences */
object PlusSettings {
    private const val RANDOM_KEY = "plus_random_on_home"
    private const val CAST_KEY = "plus_cast_button"
    private const val PARALLEL_KEY = "plus_search_parallel"
    private const val COLUMNS_KEY = "plus_home_columns"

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
        get() = (preferences?.getInt(COLUMNS_KEY, 2) ?: 2).coerceIn(1, 4)
        set(value) {
            preferences?.edit { putInt(COLUMNS_KEY, value) }
        }
}
