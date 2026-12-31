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
    fun handleSearchClickCallback(
        callback: SearchClickCallback,
        place: PlusSettings.PlayOnTapPlace = PlusSettings.PlayOnTapPlace.HOME
    ) {
        val card = callback.card
        when (callback.action) {
            SEARCH_ACTION_LOAD -> {
                PlusSettings.recordPluginOpen(card.apiName)
                val action = PlusSettings.playActionFor(place, isLayout(PHONE))
                if (action == START_ACTION_PLAY && isLayout(PHONE)) {
                    KnownTitles.put(card.url, card.name)
                    com.lagradost.cloudstream3.ui.APIRepository.startOpening(card.apiName, card.url)
                    val act = activity
                    if (act != null) {
                        // Start link extraction at t=0ms in parallel with Navigation + Fragment inflation + ExoPlayer setup
                        val generator = com.lagradost.cloudstream3.ui.player.DirectPlayGenerator(card).preStart()
                        act.runOnUiThread {
                            act.navigate(
                                R.id.global_to_navigation_player,
                                com.lagradost.cloudstream3.ui.player.GeneratorPlayer.newInstance(
                                    generator,
                                    0
                                )
                            )
                        }
                    } else {
                        loadSearchResult(card, action)
                    }
                } else {
                    loadSearchResult(card)
                }
            }

            SEARCH_ACTION_PLAY_FILE -> {
                if (card is DataStoreHelper.ResumeWatchingResult) {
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
                        SearchClickCallback(SEARCH_ACTION_LOAD, callback.view, -1, callback.card)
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