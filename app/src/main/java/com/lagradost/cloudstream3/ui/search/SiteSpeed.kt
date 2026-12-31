package com.lagradost.cloudstream3.ui.search

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Remembers how fast every site has answered, so the slow ones do not hold up the others */
object SiteSpeed {
    private const val KEY = "plus_site_speed"
    private const val SLOW_MS = 4_000
    private const val BROKEN_MS = 12_000

    /** What a site without any answer counts as */
    const val NO_ANSWER_MS = 20_000

    private val times: ConcurrentHashMap<String, Int> by lazy {
        ConcurrentHashMap(decode(preferences?.getString(KEY, null).orEmpty()))
    }

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    fun decode(text: String): Map<String, Int> = text.lines().mapNotNull { line ->
        val time = line.substringAfterLast('=', "").toIntOrNull() ?: return@mapNotNull null
        line.substringBeforeLast('=') to time
    }.toMap()

    fun encode(times: Map<String, Int>) = times.entries.joinToString("\n") { "${it.key}=${it.value}" }

    /** The last answer counts as much as all the others before it */
    fun next(old: Int?, millis: Int) = if (old == null) millis else (old + millis) / 2

    /** 0 for normal sites, 1 for slow ones and 2 if they mostly do not answer */
    fun groupOf(millis: Int?) = when {
        millis == null || millis < SLOW_MS -> 0
        millis < BROKEN_MS -> 1
        else -> 2
    }

    fun groupOf(name: String) = groupOf(times[name])

    /** Milliseconds, null if it was never asked */
    fun of(name: String): Int? = times[name]

    fun textOf(name: String): String? = of(name)?.let { time ->
        // It did not answer in time
        if (time >= BROKEN_MS) "—" else "%.1f s".format(Locale.ROOT, time / 1000f)
    }

    /** Until the first cards of the current search were there */
    private val last = ConcurrentHashMap<String, Long>()

    fun lastOf(name: String): String? =
        last[name]?.let { "%.1f s".format(Locale.ROOT, it / 1000f) }

    fun begin() = last.clear()

    /** Of the search that is on screen */
    var lastTimes: Map<String, Long>
        get() = last.toMap()
        set(value) {
            last.putAll(value)
        }

    fun shown(name: String, millis: Long) {
        last[name] = millis
        answered(name, millis)
    }

    fun answered(name: String, millis: Long) {
        val time = millis.coerceIn(0L, NO_ANSWER_MS.toLong()).toInt()
        times[name] = next(times[name], time)
    }

    fun save() {
        preferences?.edit { putString(KEY, encode(times)) }
    }

    private const val CONNECT_PARALLEL = 8

    /** The connection stays open for five minutes */
    private const val CONNECTED_MS = 240_000L
    private val connected = ConcurrentHashMap<String, Long>()

    /** Quietly warms up DNS/TLS connections to the top-5 fastest enabled sites after startup */
    fun warmUpTopSites() {
        ioSafe {
            val apis = com.lagradost.cloudstream3.APIHolder.apis
            if (apis.isEmpty()) return@ioSafe
            val top5 = apis
                .filter { it.mainUrl.startsWith("https://") }
                .sortedBy { times[it.name] ?: Int.MAX_VALUE }
                .take(5)
                .map { it.mainUrl }
            if (top5.isNotEmpty()) connect(top5)
        }
    }

    /** Finding the address of a site and agreeing on a key with it takes as long as the search
     * itself, so this is done while the words are still typed */
    fun connect(addresses: Collection<String>) {
        val now = System.currentTimeMillis()
        val missing = addresses.distinct().filter { address ->
            address.startsWith("https://") && now - (connected[address] ?: 0L) > CONNECTED_MS
        }
        if (missing.isEmpty()) return
        missing.forEach { connected[it] = now }
        ioSafe {
            val client = app.baseClient.newBuilder().callTimeout(5, TimeUnit.SECONDS)
                .followRedirects(false).build()
            val limit = Semaphore(CONNECT_PARALLEL)
            coroutineScope {
                missing.map { address ->
                    async {
                        limit.withPermit {
                            runCatching {
                                client.newCall(Request.Builder().url(address).head().build())
                                    .execute().close()
                            }
                        }
                    }
                }.awaitAll()
            }
        }
    }
}
