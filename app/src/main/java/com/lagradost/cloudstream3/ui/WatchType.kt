package com.lagradost.cloudstream3.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.PlusSettings

enum class WatchType(val internalId: Int, @StringRes val stringRes: Int, @DrawableRes val iconRes: Int) {
    /** Shown as the favourites, phones have no other list for them */
    WATCHING(0, R.string.type_watching, R.drawable.ic_baseline_favorite_24),
    COMPLETED(1, R.string.type_completed, R.drawable.ic_baseline_bookmark_24),
    ONHOLD(2, R.string.type_on_hold, R.drawable.ic_baseline_bookmark_24),
    DROPPED(3, R.string.type_dropped, R.drawable.ic_baseline_bookmark_24),
    PLANTOWATCH(4, R.string.type_plan_to_watch, R.drawable.ic_baseline_bookmark_24),

    /** Everything that was taken over from a backup, nothing else gets there */
    IMPORTED(7, R.string.type_imported, R.drawable.ic_baseline_bookmark_24),

    /** Such videos are left out everywhere but in the library, see [HiddenVideos] */
    HIDDEN(6, R.string.type_hidden, R.drawable.ic_baseline_bookmark_24),
    NONE(5, R.string.type_none, R.drawable.ic_baseline_add_24);

    /** Some are only there if they are turned on in the settings */
    val isOn: Boolean
        get() = when (this) {
            COMPLETED, ONHOLD, DROPPED -> PlusSettings.allWatchTypes
            else -> true
        }

    companion object {
        fun fromInternalId(id: Int?) = entries.find { value -> value.internalId == id } ?: NONE

        /** What can be selected for a video that is [current] */
        fun optionsFor(current: WatchType) = entries.filter {
            it == current || it.isOn && it != IMPORTED
        }
    }
}

enum class SyncWatchType(val internalId: Int, @StringRes val stringRes: Int, @DrawableRes val iconRes: Int) {
    NONE(-1, R.string.type_none, R.drawable.ic_baseline_add_24),
    WATCHING(0, R.string.type_watching, R.drawable.ic_baseline_bookmark_24),
    COMPLETED(1, R.string.type_completed, R.drawable.ic_baseline_bookmark_24),
    ONHOLD(2, R.string.type_on_hold, R.drawable.ic_baseline_bookmark_24),
    DROPPED(3, R.string.type_dropped, R.drawable.ic_baseline_bookmark_24),
    PLANTOWATCH(4, R.string.type_plan_to_watch, R.drawable.ic_baseline_bookmark_24),
    REWATCHING(5, R.string.type_re_watching, R.drawable.ic_baseline_bookmark_24);

    companion object {
        fun fromInternalId(id: Int?) = entries.find { value -> value.internalId == id } ?: NONE
    }
}
