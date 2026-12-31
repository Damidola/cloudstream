package com.lagradost.cloudstream3.ui.search

import android.widget.Toast
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.TouchPoint
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_PLAY_FILE
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup.handleDownloadClick
import com.lagradost.cloudstream3.ui.download.DownloadClickEvent
import com.lagradost.cloudstream3.ui.result.START_ACTION_LOAD_EP
import com.lagradost.cloudstream3.ui.result.START_ACTION_PLAY
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.ui.KnownTitles
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects

object SearchHelper {
    @Suppress("DEPRECATION_ERROR", "DEPRECATION")
    fun card(url: String, apiName: String, name: String, poster: String? = null): com.lagradost.cloudstream3.SearchResponse =
        com.lagradost.cloudstream3.MovieSearchResponse(
            name = name, url = url, apiName = apiName, posterUrl = poster
        )

    /** Opens the player directly, pre-warming ExoPlayer so the 1st rendered frame is live video. */
    /** Cards of shorts plugins have no page of their own: their Result card is empty. They play in
     * the shorts player instead, starting with the touched video. */
    fun openShortsCard(
        card: com.lagradost.cloudstream3.SearchResponse,
        act: android.app.Activity? = activity
    ): Boolean {
        if (act == null || !isLayout(PHONE)) return false
        if (!com.lagradost.cloudstream3.plugins.PluginExtras.isShortsSource(card.apiName)) return false
        com.lagradost.cloudstream3.ui.shorts.LikedShortsFragment.openCards(act, listOf(card), card.url)
        return true
    }

    fun openDirect(
        card: com.lagradost.cloudstream3.SearchResponse,
        act: android.app.Activity? = activity
    ): Boolean {
        if (act == null) return false
        if (openShortsCard(card, act)) return true
        return com.lagradost.cloudstream3.ui.player.WarmPlayerHandoff.openDirect(card, act)
    }

    fun playOnTap(
        card: com.lagradost.cloudstream3.SearchResponse,
        place: PlusSettings.PlayOnTapPlace,
        act: android.app.Activity? = activity
    ): Boolean {
        if (PlusSettings.playActionFor(place, isLayout(PHONE)) != START_ACTION_PLAY) return false
        return openDirect(card, act)
    }

    fun handleSearchClickCallback(
        callback: SearchClickCallback,
        place: PlusSettings.PlayOnTapPlace = PlusSettings.PlayOnTapPlace.HOME
    ) {
        val card = callback.card
        when (callback.action) {
            SEARCH_ACTION_LOAD -> {
                PlusSettings.recordPluginOpen(card.apiName)
                if (openShortsCard(card)) return
                val isDirectOrUnknownPlugin =
                    card.apiName == com.lagradost.cloudstream3.ui.library.LibraryUrlAdder.DIRECT_LINK_API ||
                        com.lagradost.cloudstream3.APIHolder.getApiFromNameNull(card.apiName) == null
                if (isDirectOrUnknownPlugin) {
                    if (openDirect(card)) return
                }
                val action = PlusSettings.playActionFor(place, isLayout(PHONE))
                if (action == START_ACTION_PLAY && isLayout(PHONE)) {
                    if (!openDirect(card)) loadSearchResult(card, action)
                } else {
                    loadSearchResult(card)
                }
            }

            SEARCH_ACTION_PLAY_FILE -> {
                if (card is DataStoreHelper.ResumeWatchingResult) {
                    if (!card.isFromDownload && playOnTap(card, place)) {
                        PlusSettings.recordPluginOpen(card.apiName)
                        return
                    }
                    val id = card.id
                    if (id == null) {
                        showToast(R.string.error_invalid_id, Toast.LENGTH_SHORT)
                    } else {
                        if (card.isFromDownload) {
                            handleDownloadClick(
                                DownloadClickEvent(
                                    DOWNLOAD_ACTION_PLAY_FILE,
                                    DownloadObjects.DownloadEpisodeCached(
                                        name = card.name,
                                        poster = card.posterUrl,
                                        episode = card.episode ?: 0,
                                        season = card.season,
                                        id = id,
                                        parentId = card.parentId ?: return,
                                        score = null,
                                        description = null,
                                        cacheTime = System.currentTimeMillis(),
                                    )
                                )
                            )
                        } else {
                            loadSearchResult(card, START_ACTION_LOAD_EP, id)
                        }
                    }
                } else {
                    handleSearchClickCallback(
                        SearchClickCallback(SEARCH_ACTION_LOAD, callback.view, -1, callback.card),
                        place
                    )
                }
            }

            SEARCH_ACTION_SHOW_METADATA -> {
                (activity as? MainActivity?)?.apply {
                    if (callback.view.id == R.id.card_menu)
                        loadPopup(callback.card, anchor = TouchPoint.of(callback.view))
                    else loadPopup(callback.card)
                } ?: kotlin.run {
                    showToast(callback.card.name, Toast.LENGTH_SHORT)
                }
            }
        }
    }
}
internal object TappedPlayerCover {
    private var key: String? = null
    private var drawable: android.graphics.drawable.Drawable? = null
    private var at = 0L

    fun remember(card: com.lagradost.cloudstream3.SearchResponse, view: android.view.View) {
        val image = (if (view.id == com.lagradost.cloudstream3.R.id.imageView) view as? android.widget.ImageView else null)
            ?: view.findViewById<android.widget.ImageView>(com.lagradost.cloudstream3.R.id.imageView)
        val d = image?.drawable
        key = card.apiName + "|" + card.url
        at = android.os.SystemClock.uptimeMillis()
        drawable = null
        if (d == null) return
        if (d is android.graphics.drawable.BitmapDrawable) {
            val b = d.bitmap
            if (b != null && !b.isRecycled)
                drawable = android.graphics.drawable.BitmapDrawable(view.resources, b)
        } else {
            drawable = runCatching { d.constantState?.newDrawable(view.resources)?.mutate() }.getOrNull()
        }
    }

    fun get(apiName: String, url: String): android.graphics.drawable.Drawable? {
        if (key != apiName + "|" + url) return null
        if (android.os.SystemClock.uptimeMillis() - at > 30_000L) {
            clear()
            return null
        }
        val d = drawable
        if (d is android.graphics.drawable.BitmapDrawable && d.bitmap.isRecycled) return null
        return d
    }

    fun clear() {
        key = null
        drawable = null
    }
}
