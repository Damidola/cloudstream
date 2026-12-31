package com.lagradost.cloudstream3.ui.player

import android.os.SystemClock
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory TTL cache of pre-extracted stream links (e.g. warmed right when a user adds a URL
 * via Library's '+' Add-by-URL button) so tapping the card starts playback immediately.
 */
object PreExtractedLinkCache {
    private const val TTL_MS = 25L * 60L * 1000L // 25 minutes
    private const val MAX_ENTRIES = 64

    data class Entry(
        val links: List<ExtractorLink>,
        val subtitles: List<SubtitleData> = emptyList(),
        val savedAtMs: Long = SystemClock.uptimeMillis(),
    )

    private val cache = ConcurrentHashMap<String, Entry>()

    fun put(url: String, links: List<ExtractorLink>, subtitles: List<SubtitleData> = emptyList()) {
        if (url.isBlank() || links.isEmpty()) return
        if (cache.size >= MAX_ENTRIES) {
            val now = SystemClock.uptimeMillis()
            cache.entries.removeIf { now - it.value.savedAtMs > TTL_MS }
            if (cache.size >= MAX_ENTRIES) {
                cache.keys.take(MAX_ENTRIES / 4).forEach { cache.remove(it) }
            }
        }
        cache[url] = Entry(links = links.toList(), subtitles = subtitles.toList())
    }

    fun get(url: String?): Entry? {
        if (url.isNullOrBlank()) return null
        val entry = cache[url] ?: return null
        if (SystemClock.uptimeMillis() - entry.savedAtMs > TTL_MS) {
            cache.remove(url)
            return null
        }
        return entry
    }

    fun remove(url: String?) {
        if (!url.isNullOrBlank()) cache.remove(url)
    }
}
