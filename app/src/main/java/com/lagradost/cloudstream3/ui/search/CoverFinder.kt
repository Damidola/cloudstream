package com.lagradost.cloudstream3.ui.search

import android.view.View
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/** The pictures in the lists of some sites do not work, but those on the pages of the videos do */
object CoverFinder {
    class Cover(val url: String, val headers: Map<String, String>?)

    private const val MAX_FAILURES = 5
    private val found = ConcurrentHashMap<String, Cover>()
    private val tried: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val failures = ConcurrentHashMap<String, Int>()
    private val limit = Semaphore(3)

    /** What every card shows, only used on the main thread */
    private val shown = WeakHashMap<View, String>()

    private fun key(card: SearchResponse) = "${card.apiName}|${card.url}"

    /** Has to be called for every card, also if its picture works */
    fun attach(view: View, card: SearchResponse): Cover? {
        shown[view] = key(card)
        return found[key(card)]
    }

    internal fun peek(card: SearchResponse): Cover? = found[key(card)]

    /** If the view still has this card */
    fun isShown(view: View, card: SearchResponse) = shown[view] == key(card)

    /** Without a connection the picture itself is fine */
    fun isBroken(error: Throwable) = generateSequence(error) { it.cause }.take(5).none {
        it is UnknownHostException || it is InterruptedIOException || it is SocketException ||
                it is SSLException || it is CancellationException
    }

    /** @param isBroken It has a picture that does not open
     * @param onFound Called on the main thread if the card is still there */
    fun find(view: View, card: SearchResponse, isBroken: Boolean, onFound: (Cover) -> Unit) {
        val key = key(card)
        if (key in tried || (failures[card.apiName] ?: 0) >= MAX_FAILURES) return
        val api = getApiFromNameNull(card.apiName) ?: return
        ioSafe {
            limit.withPermit {
                // It was only scrolled past
                var isShown = false
                main { isShown = shown[view] == key }.join()
                if (!isShown || !tried.add(key)) return@ioSafe
                val repo = APIRepository(api)
                card.posterUrl?.takeIf { isBroken && it.isNotBlank() }?.let {
                    PluginExtras.coverFailed(api, card.url, it)
                    repo.forget(card.url)
                }
                val page = (repo.load(card.url, isQuick = true) as? Resource.Success)?.value
                if (page == null) {
                    failures.merge(card.apiName, 1) { old, one -> old + one }
                    return@ioSafe
                }
                failures.remove(card.apiName)
                val url = page.posterUrl?.takeIf { it.isNotBlank() } ?: return@ioSafe
                if (url == card.posterUrl && page.posterHeaders == card.posterHeaders) return@ioSafe
                val cover = Cover(url, page.posterHeaders)
                found[key] = cover
                main { if (shown[view] == key) onFound(cover) }
            }
        }
    }
}
