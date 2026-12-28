package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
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

    @Synchronized
    fun save() {
        if (!isChanged) return
        isChanged = false
        val first = known.keys.iterator()
        while (known.size > MAX_SIZE && first.hasNext()) {
            first.next()
            first.remove()
        }
        safe {
            val file = file() ?: return@safe
            val temp = File(file.path + ".tmp")
            temp.writeText(toText(known))
            if (!temp.renameTo(file)) temp.delete()
        }
    }
}

/** Opens the page of a video that stays on screen without its length, once for each */
object MissingLengths {
    private const val WAIT_MS = 2_500L
    private const val TIMEOUT_MS = 15_000L
    private const val MAX_FAILURES = 4
    private val limit = Semaphore(2)
    private val tried: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val failures = ConcurrentHashMap<String, Int>()

    fun find(item: SearchResponse) {
        if (item.type == TvType.Live || item.type == TvType.Torrent) return
        val key = "${item.apiName}|${item.url}"
        if (key in tried || isBroken(item.apiName)) return
        ioSafe {
            // What is on screen comes first
            delay(WAIT_MS)
            limit.withPermit {
                if (isBroken(item.apiName) || SearchMetaStore[item]?.durationSeconds != null) return@ioSafe
                var isShown = false
                main { isShown = SearchMetaStore.isShown(item) }.join()
                val api = getApiFromNameNull(item.apiName) ?: return@ioSafe
                if (!isShown || !tried.add(key)) return@ioSafe
                val page = withTimeoutOrNull(TIMEOUT_MS) {
                    APIRepository(api).load(item.url, isQuick = true)
                }
                val minutes = (page as? Resource.Success)?.value?.duration
                if (page !is Resource.Success)
                    failures.merge(item.apiName, 1) { old, one -> old + one }
                if (minutes != null && minutes > 0) SearchMetaStore.put(
                    item, SearchMeta(durationSeconds = minutes * 60, fromList = true)
                )
            }
        }
    }

    private fun isBroken(site: String) = (failures[site] ?: 0) >= MAX_FAILURES
}
