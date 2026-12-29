package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Every length that was found once is still known after a restart, sites only tell it in some of
 * their lists. Only has the hashes of the links. */
object LengthStore {
    private const val FILE = "plus_lengths"
    private const val MAX_SIZE = 20_000

    data class Length(val seconds: Int, val exact: Boolean)

    /** The last used are at the end. Those that are not exact are negative. */
    private val known = LinkedHashMap<Int, Int>(1024, 0.75f, true)
    private var isRead = false
    private var isChanged = false

    private fun file() = context?.let { File(it.filesDir, FILE) }

    fun toText(lengths: Map<Int, Int>): String =
        lengths.entries.joinToString("\n") { "${it.key.toString(36)} ${it.value}" }

    fun fromText(text: String): Map<Int, Int> = text.lineSequence().mapNotNull { line ->
        val hash = line.substringBefore(' ').toIntOrNull(36) ?: return@mapNotNull null
        val value = line.substringAfter(' ').toIntOrNull()?.takeIf { it != 0 }
            ?: return@mapNotNull null
        hash to value
    }.toMap()

    @Synchronized
    fun read() {
        if (isRead) return
        val file = file() ?: return
        isRead = true
        safe { if (file.exists()) known.putAll(fromText(file.readText())) }
    }

    @Synchronized
    operator fun get(url: String): Length? {
        read()
        return known[url.hashCode()]?.let { Length(kotlin.math.abs(it), it > 0) }
    }

    @Synchronized
    fun put(url: String, seconds: Int, exact: Boolean) {
        if (seconds <= 0) return
        read()
        val old = known[url.hashCode()]
        val new = if (exact) seconds else -seconds
        if (old == new || old != null && old > 0 && !exact) return
        known[url.hashCode()] = new
        isChanged = true
    }

    /** Null if there is nothing new */
    @Synchronized
    private fun changes(): Map<Int, Int>? {
        if (!isChanged) return null
        isChanged = false
        val first = known.keys.iterator()
        while (known.size > MAX_SIZE && first.hasNext()) {
            first.next()
            first.remove()
        }
        return LinkedHashMap(known)
    }

    private val writing = Any()

    /** Every card that comes on screen asks for its length, so none may wait for the file */
    fun save() = synchronized(writing) {
        val lengths = changes() ?: return@synchronized
        safe {
            val file = file() ?: return@safe
            val temp = File(file.path + ".tmp")
            temp.writeText(toText(lengths))
            if (!temp.renameTo(file)) temp.delete()
        }
    }
}

/** Opens the page of a video that stays on screen without its length, once for each. The same for
 * sites that only tell there what the video is about, those that are left out go then. */
object MissingLengths {
    private const val WAIT_MS = 2_500L
    private const val CHECK_WAIT_MS = 700L
    private const val TIMEOUT_MS = 15_000L
    private const val MAX_FAILURES = 4
    private const val MAX_PAUSE_MS = 6_000L
    private val limit = Semaphore(3)
    private val tried: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val failures = ConcurrentHashMap<String, Int>()

    private val urgent = AtomicInteger()
    private var urgentSince = 0L

    /** The next cards of a row are loading, they get everything the phone has */
    val isPaused get() = urgent.get() > 0 && System.currentTimeMillis() - urgentSince < MAX_PAUSE_MS

    fun pause(isPaused: Boolean) {
        if (isPaused) urgentSince = System.currentTimeMillis()
        urgent.addAndGet(if (isPaused) 1 else -1)
    }

    /** If it may be a video that is left out */
    fun needsCheck(item: SearchResponse): Boolean {
        if ("${item.apiName}|${item.url}" in tried) return false
        return PluginExtras.hasUnchecked(getApiFromNameNull(item.apiName) ?: return false)
    }

    /** Finds out before anybody sees it if the video is left out */
    suspend fun mayStay(item: SearchResponse): Boolean {
        if (needsCheck(item) && !isBroken(item.apiName)) limit.withPermit {
            val api = getApiFromNameNull(item.apiName) ?: return@withPermit
            val page = withTimeoutOrNull(TIMEOUT_MS) {
                APIRepository(api).load(item.url, isQuick = true, isAhead = true)
            }
            tried += "${item.apiName}|${item.url}"
            if (remember(item, page)) return false
            val tags = (page as? Resource.Success)?.value?.tags.orEmpty()
            if (HiddenVideos.isStopped(item.apiName, item.name, tags)) return false
        }
        return HiddenVideos.filter(listOf(item)).isNotEmpty()
    }

    /** @return If the page has told that the video is left out */
    private fun remember(item: SearchResponse, page: Resource<LoadResponse>?): Boolean {
        val minutes = (page as? Resource.Success)?.value?.duration
        val isRefused = page is Resource.Failure && HiddenVideos.isRefusal(page.errorString)
        if (page !is Resource.Success && !isRefused)
            failures.merge(item.apiName, 1) { old, one -> old + one }
        if (minutes != null && minutes > 0) SearchMetaStore.put(
            item, SearchMeta(durationSeconds = minutes * 60, fromList = true)
        )
        return isRefused
    }

    fun find(item: SearchResponse) {
        if (item.type == TvType.Live || item.type == TvType.Torrent) return
        val key = "${item.apiName}|${item.url}"
        if (key in tried || isBroken(item.apiName)) return
        ioSafe {
            // What is on screen comes first
            val needsCheck = needsCheck(item)
            delay(if (needsCheck) CHECK_WAIT_MS else WAIT_MS)
            while (isPaused) delay(250)
            limit.withPermit {
                if (isBroken(item.apiName) ||
                    !needsCheck && SearchMetaStore[item]?.durationSeconds != null
                ) return@ioSafe
                var isShown = false
                main { isShown = SearchMetaStore.isShown(item) }.join()
                val api = getApiFromNameNull(item.apiName) ?: return@ioSafe
                if (!isShown || !tried.add(key)) return@ioSafe
                val page = withTimeoutOrNull(TIMEOUT_MS) {
                    APIRepository(api).load(item.url, isQuick = true)
                }
                remember(item, page)
            }
        }
    }

    private fun isBroken(site: String) = (failures[site] ?: 0) >= MAX_FAILURES
}
