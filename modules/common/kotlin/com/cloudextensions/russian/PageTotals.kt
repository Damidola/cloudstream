package com.cloudextensions.russian

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val PROBES = 3
private const val PROBE_SLOTS = 3

/** An estimate within two percent is enough and saves requests. */
private const val PRECISION = 50
private const val TOTAL_AGE_MS = 7L * 24 * 60 * 60 * 1000

/** Finds the last page of a search, because the site does not say how many videos there are. */
class PageTotals(
    private val file: File?,
    private val pageSize: Int,
    private val pageLimit: Int,
    private val hasNext: suspend (query: String, page: Int) -> Boolean,
) {
    private val permits = Semaphore(PROBE_SLOTS)
    private val known = ConcurrentHashMap<String, Pair<Long, Int>>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val loading = Mutex()
    private var isLoaded = false

    suspend fun of(query: String): Int? {
        load()
        val key = query.lowercase()
        return locks.computeIfAbsent(key) { Mutex() }.withLock {
            val saved = known[key]
            if (saved != null && System.currentTimeMillis() - saved.first in 0 until TOTAL_AGE_MS)
                return@withLock saved.second
            val pages =
                try {
                    lastPage(query)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@withLock saved?.second
                }
            val total = pages * pageSize
            known[key] = System.currentTimeMillis() to total
            save()
            total
        }
    }

    suspend fun lastPage(query: String): Int = coroutineScope {
        // Page low exists, page high does not
        var low = 1
        var high = pageLimit + 1
        while (high - low > maxOf(1, low / PRECISION)) {
            val pages =
                (1..PROBES).map { low + (high - low) * it / (PROBES + 1) }
                    .filter { it in low until high }
                    .distinct()
            val results =
                pages.map { page -> async { permits.withPermit { hasNext(query, page) } } }
                    .awaitAll()
            // Page n has a button for page n + 1
            val end = results.indexOf(false)
            if (end != 0) low = pages[if (end < 0) pages.lastIndex else end - 1] + 1
            if (end >= 0) high = pages[end] + 1
        }
        low
    }

    private suspend fun load() =
        loading.withLock {
            if (isLoaded) return@withLock
            isLoaded = true
            withContext(Dispatchers.IO) {
                runCatching {
                    val json = JSONObject((file ?: return@runCatching).readText())
                    for (key in json.keys()) {
                        val entry = json.getJSONArray(key)
                        known[key] = entry.getLong(0) to entry.getInt(1)
                    }
                }
            }
        }

    private suspend fun save() =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = file ?: return@runCatching
                val json = JSONObject()
                for ((key, value) in known) json.put(key, JSONArray().put(value.first).put(value.second))
                target.parentFile?.mkdirs()
                val temp = File.createTempFile("totals", ".tmp", target.parentFile)
                temp.writeText(json.toString())
                temp.renameTo(target)
            }
        }
}
