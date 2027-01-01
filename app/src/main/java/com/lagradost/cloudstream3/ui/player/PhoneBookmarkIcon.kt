package com.lagradost.cloudstream3.ui.player

import androidx.annotation.DrawableRes
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.WatchType

/**
 * Pure icon + tint mapping for the regular phone player's Library bookmark button.
 * - Not in Library -> empty outline bookmark
 * - Favorites (WatchType.WATCHING) -> filled heart
 * - Hidden -> visibility_off icon
 * - Any other Library folder -> filled bookmark
 * - TikTok-liked only (not in WatchType) -> TikTok icon
 */
object PhoneBookmarkIcon {
    const val FAVORITE_TINT: Int = 0xFFFF2D55.toInt()

    enum class TintStyle { NONE, FAVORITE, SAVED }

    data class IconState(
        @DrawableRes val drawableRes: Int,
        val tintStyle: TintStyle,
    )

    fun resolve(watchType: WatchType, isTikTokLiked: Boolean = false): IconState = when (watchType) {
        WatchType.WATCHING -> IconState(R.drawable.ic_baseline_favorite_24, TintStyle.FAVORITE)
        WatchType.HIDDEN -> IconState(R.drawable.visibility_off_24px, TintStyle.SAVED)
        WatchType.COMPLETED,
        WatchType.ONHOLD,
        WatchType.DROPPED,
        WatchType.PLANTOWATCH,
        WatchType.IMPORTED -> IconState(R.drawable.ic_baseline_bookmark_24, TintStyle.SAVED)
        WatchType.NONE -> if (isTikTokLiked) {
            IconState(R.drawable.shorts_24, TintStyle.FAVORITE)
        } else {
            IconState(R.drawable.ic_baseline_bookmark_border_24, TintStyle.NONE)
        }
    }
}
