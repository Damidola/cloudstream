package com.lagradost.cloudstream3.ui.player

import android.os.SystemClock
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory TTL cache + lightweight disk persistence of pre-extracted stream links
 * (e.g. warmed right when a user adds a URL via Library's '+' Add-by-URL button)
 * so tapping the card starts playback immediately — even across app restarts.
 */
object PreExtractedLinkCache {
    private const val TTL_MS = 25L * 60L * 1000L // 25 minutes in RAM
    private const val PERSIST_TTL_MS = 14L * 24L * 60L * 60L * 1000L // 14 days on disk for DirectLink
    private const val MAX_ENTRIES = 64
    private const val MAX_PERSISTED = 120
    private const val DISK_FILE = "plus_preextracted_links.json"

    data class Entry(
        val links: List<ExtractorLink>,
        val subtitles: List<SubtitleData> = emptyList(),
        val savedAtMs: Long = SystemClock.uptimeMillis(),
    )

    private val cache = ConcurrentHashMap<String, Entry>()
    private val diskLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var diskLoaded = false
    private val persisted = ConcurrentHashMap<String, Pair<Long, List<ExtractorLink>>>()

    fun put(
        url: String,
        links: List<ExtractorLink>,
        subtitles: List<SubtitleData> = emptyList(),
        persist: Boolean = false
    ) {
        if (url.isBlank() || links.isEmpty()) return
        if (cache.size >= MAX_ENTRIES) {
            val now = SystemClock.uptimeMillis()
            cache.entries.removeIf { now - it.value.savedAtMs > TTL_MS }
            if (cache.size >= MAX_ENTRIES) {
                cache.keys.take(MAX_ENTRIES / 4).forEach { cache.remove(it) }
            }
        }
        val list = links.toList()
        cache[url] = Entry(links = list, subtitles = subtitles.toList())
        if (persist) {
            persisted[url] = System.currentTimeMillis() to list
            ioScope.launch { savePersistedToDisk() }
        }
    }

    fun get(url: String?): Entry? {
        if (url.isNullOrBlank()) return null
        val entry = cache[url]
        if (entry != null) {
            if (SystemClock.uptimeMillis() - entry.savedAtMs <= TTL_MS) return entry
            cache.remove(url)
        }
        ensureDiskLoaded()
        val disk = persisted[url] ?: return null
        if (System.currentTimeMillis() - disk.first > PERSIST_TTL_MS) {
            persisted.remove(url)
            return null
        }
        return Entry(links = disk.second).also { cache[url] = it }
    }

    fun remove(url: String?) {
        if (url.isNullOrBlank()) return
        cache.remove(url)
        if (persisted.remove(url) != null) {
            ioScope.launch { savePersistedToDisk() }
        }
    }

    private fun diskFile(): File? {
        val ctx = CloudStreamApp.context ?: return null
        return File(ctx.filesDir, DISK_FILE)
    }

    private fun ensureDiskLoaded() {
        if (diskLoaded) return
        synchronized(diskLock) {
            if (diskLoaded) return
            diskLoaded = true
            runCatching {
                val file = diskFile() ?: return
                if (!file.exists() || file.length() == 0L) return
                val root = JSONObject(file.readText())
                val now = System.currentTimeMillis()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val cardUrl = keys.next()
                    val obj = root.optJSONObject(cardUrl) ?: continue
                    val ts = obj.optLong("ts", 0L)
                    if (now - ts > PERSIST_TTL_MS) continue
                    val arr = obj.optJSONArray("links") ?: continue
                    val links = ArrayList<ExtractorLink>(arr.length())
                    for (i in 0 until arr.length()) {
                        val lo = arr.optJSONObject(i) ?: continue
                        val streamUrl = lo.optString("url")
                        if (streamUrl.isBlank()) continue
                        val typeName = lo.optString("type", ExtractorLinkType.VIDEO.name)
                        val type = runCatching { ExtractorLinkType.valueOf(typeName) }
                            .getOrDefault(ExtractorLinkType.VIDEO)
                        val headers = HashMap<String, String>()
                        val ho = lo.optJSONObject("headers")
                        if (ho != null) {
                            val hk = ho.keys()
                            while (hk.hasNext()) {
                                val k = hk.next()
                                headers[k] = ho.optString(k)
                            }
                        }
                        @Suppress("DEPRECATION")
                        links.add(
                            ExtractorLink(
                                source = lo.optString("source", "Direct"),
                                name = lo.optString("name", "Video"),
                                url = streamUrl,
                                referer = lo.optString("referer", cardUrl),
                                quality = lo.optInt("quality", 0),
                                type = type,
                                headers = headers,
                            )
                        )
                    }
                    if (links.isNotEmpty()) persisted[cardUrl] = ts to links
                }
            }
        }
    }

    private fun savePersistedToDisk() {
        synchronized(diskLock) {
            runCatching {
                val file = diskFile() ?: return
                val now = System.currentTimeMillis()
                val entries = persisted.entries
                    .filter { now - it.value.first <= PERSIST_TTL_MS && it.value.second.isNotEmpty() }
                    .sortedByDescending { it.value.first }
                    .take(MAX_PERSISTED)
                val root = JSONObject()
                for ((cardUrl, pair) in entries) {
                    val arr = JSONArray()
                    for (link in pair.second) {
                        val lo = JSONObject()
                        lo.put("source", link.source)
                        lo.put("name", link.name)
                        lo.put("url", link.url)
                        lo.put("referer", link.referer)
                        lo.put("quality", link.quality)
                        lo.put("type", link.type.name)
                        val ho = JSONObject()
                        link.headers.forEach { (k, v) -> ho.put(k, v) }
                        lo.put("headers", ho)
                        arr.put(lo)
                    }
                    val obj = JSONObject()
                    obj.put("ts", pair.first)
                    obj.put("links", arr)
                    root.put(cardUrl, obj)
                }
                val tmp = File(file.parentFile, "$DISK_FILE.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString())
                    tmp.delete()
                }
            }
        }
    }
}
