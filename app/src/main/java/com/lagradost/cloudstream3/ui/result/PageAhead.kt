package com.lagradost.cloudstream3.ui.result

import android.content.Context
import android.net.ConnectivityManager
import android.util.LruCache
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.clips.PageLinks
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.shorts.ShortsViewModel
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.CancellationException

/** The pages of the cards on screen are loaded while nothing else happens. So a page opens with its
 * tags, its first related videos and their covers in the same moment. */
object PageAhead {
    /** A page is asked for again after this */
    private const val AGE_MS = 9 * 60 * 1000L

    /** Cards of one screen */
    private const val MOST = 10
    private const val MOST_MOBILE = 4
    private val loaded = LruCache<String, Long>(300)

    /** Every megabyte may cost something */
    fun isMetered(context: Context): Boolean = safe {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        manager.isActiveNetworkMetered
    } != false

    @Volatile
    var isPaused: Boolean = false

    private suspend fun waitIfPaused() {
        var waited = 0
        while (isPaused && waited < 4000) {
            kotlinx.coroutines.delay(150)
            waited += 150
        }
    }

    fun limit(context: Context): Int = if (isMetered(context)) MOST_MOBILE else MOST

    fun isMissing(card: SearchResponse): Boolean {
        if ((loaded[card.url] ?: 0) > System.currentTimeMillis() - AGE_MS) return false
        return getApiFromNameNull(card.apiName)?.let { PluginExtras.isOurs(it) } == true
    }

    /** The covers have to be in the memory in the size that the page needs */
    fun relatedCovers(context: Context, cards: List<SearchResponse>): List<Covers.Cover> {
        val isWide = cards.isNotEmpty() && cards.all { it.type == TvType.NSFW }
        val columns = if (com.lagradost.cloudstream3.ui.settings.Globals.isLayout(
                com.lagradost.cloudstream3.ui.settings.Globals.TV)) context.getSpanCount(isWide)
            else PlusSettings.relatedColumns
        val size = SearchAdapter.coverSizeIn(
            context.resources.displayMetrics.widthPixels - 16.toPx,
            columns, isWide
        )
        return cards.mapNotNull { Covers.of(it, size) }
    }

    suspend fun load(context: Context, card: SearchResponse) = tried { loadPage(context, card) }

    /** After all pages, as nothing on them waits for it */
    suspend fun loadLinks(card: SearchResponse) = tried { findLinks(card) }

    private suspend fun tried(work: suspend () -> Unit) = try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        logError(t)
    }

    private suspend fun loadPage(context: Context, card: SearchResponse) {
        waitIfPaused()
        val api = getApiFromNameNull(card.apiName) ?: return
        loaded.put(card.url, System.currentTimeMillis())
        val page = (APIRepository(api).loadFirst(card.url, isAhead = true) as? Resource.Success)
            ?.value ?: return
        val related = page.recommendations.orEmpty().take(PlusSettings.firstRelated)
        for (cover in relatedCovers(context, related)) Covers.prepare(context, cover)
        RelatedPreview.start(page.recommendations.orEmpty())
    }

    /** The resolution is on the page too, and the video starts at once */
    private suspend fun findLinks(card: SearchResponse) {
        waitIfPaused()
        val api = getApiFromNameNull(card.apiName) ?: return
        val page = (APIRepository(api).peek(card.url) as? Resource.Success)?.value ?: return
        val data = ShortsViewModel.dataOf(page) ?: return
        val links = PageLinks.of(api, data)
        PageLinks.bestQuality(api, data)?.let {
            PageLinks.remember(card.url, it)
            PageLinks.remember(page.url, it)
        }
        links.filter { it.type == com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO }
            .maxByOrNull { it.quality }
            ?.let { bestLink ->
                PageLinks.probeSizeBytes(card.url, bestLink)?.let { bytes ->
                    PageLinks.rememberSize(page.url, bytes)
                }
            }
    }
}
