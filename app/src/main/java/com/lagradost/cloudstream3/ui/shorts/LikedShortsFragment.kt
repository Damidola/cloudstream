package com.lagradost.cloudstream3.ui.shorts

import android.app.Activity
import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.fragment.app.viewModels
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.navigate

/** The liked videos in the same way as the feed, without the bar at the bottom */
class LikedShortsFragment : ShortsFragment() {
    companion object {
        private const val RANDOM = "random"
        private const val FIRST = "first"

        /** @param first Address of the video to begin with */
        fun open(activity: Activity?, isRandom: Boolean, first: String? = null) =
            activity.navigate(
                R.id.navigation_liked_shorts, bundleOf(RANDOM to isRandom, FIRST to first)
            )

        /** A video of a shorts plugin that was touched in a list (History, Library, Search...) */
        fun openCards(activity: Activity?, cards: List<com.lagradost.cloudstream3.SearchResponse>, first: String?) {
            if (activity == null || cards.isEmpty()) return
            pendingCards = cards
            activity.navigate(
                R.id.navigation_liked_shorts,
                bundleOf(RANDOM to false, FIRST to first, CARDS to true)
            )
        }

        private const val CARDS = "cards"
        private var pendingCards: List<com.lagradost.cloudstream3.SearchResponse>? = null
    }

    private val ownModel: ShortsViewModel by viewModels()
    override val viewModel: ShortsViewModel get() = ownModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ownModel.playlist != null) return
        val given = if (arguments?.getBoolean(CARDS) == true) pendingCards else null
        pendingCards = null
        val videos = given ?: LikedVideos.all()
        val first = arguments?.getString(FIRST)
        val ordered = if (arguments?.getBoolean(RANDOM) == true) videos.shuffled()
        else {
            val index = videos.indexOfFirst { it.url == first }.coerceAtLeast(0)
            videos.drop(index) + videos.take(index)
        }
        ownModel.playlist = ordered
        ordered.firstOrNull()?.let { ownModel.setPlaylistCover(it) }
    }
}
