package com.lagradost.cloudstream3.ui.result

import android.content.Context
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Only posters and lengths from the lists. The pages and links of related videos are not opened. */
object RelatedPreview {
    const val FIRST = 4
    const val WAIT_MS = 150L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun firstOf(cards: List<SearchResponse>): List<SearchResponse> {
        val site = cards.firstOrNull()?.apiName ?: return emptyList()
        return HiddenVideos.filter(cards.filter { it.apiName == site })
            .take(maxOf(FIRST, PlusSettings.relatedTarget))
    }

    fun length(card: SearchResponse) {
        if (SearchMetaStore[card]?.durationSeconds != null) return
        // A page that is already in the memory tells how long it is, nothing is asked of the site
        val minutes = com.lagradost.cloudstream3.ui.APIRepository.cachedDuration(card) ?: return
        if (card.type != TvType.Live && card.type != TvType.Torrent)
            com.lagradost.cloudstream3.ui.search.LengthStore.put(card.url, minutes * 60, exact = false)
    }

    fun start(cards: List<SearchResponse>) {
        if (cards.isEmpty() || PlusSettings.relatedTarget == 0) return
        val context = CloudStreamApp.context?.applicationContext ?: return
        scope.launch {
            safe {
                if (!isLayout(PHONE)) return@safe
                val first = firstOf(cards)
                prepare(context, first)
                first.forEach { length(it) }
            }
        }
    }

    /** The next batch, without opening any of the videos */
    fun later(cards: List<SearchResponse>) {
        if (cards.isEmpty()) return
        val context = CloudStreamApp.context?.applicationContext ?: return
        scope.launch {
            safe {
                if (!isLayout(PHONE)) return@safe
                val site = cards.firstOrNull()?.apiName ?: return@safe
                val next = HiddenVideos.filter(cards.filter { it.apiName == site }).take(40)
                prepare(context, next)
                next.forEach { length(it) }
            }
        }
    }

    fun prepare(context: Context, cards: List<SearchResponse>) {
        for (cover in PageAhead.relatedCovers(context, cards)) Covers.prepare(context, cover)
    }

    suspend fun waitFor(cards: List<SearchResponse>, millis: Long) {
        if (cards.isEmpty() || PlusSettings.relatedTarget == 0) return
        val context = CloudStreamApp.context?.applicationContext ?: return
        if (safe { isLayout(PHONE) } != true) return
        val first = safe { firstOf(cards) } ?: return
        safe { first.forEach { length(it) } }
        val covers = safe { PageAhead.relatedCovers(context, first) } ?: return
        Covers.prepareAll(context, covers, millis)
    }
}
