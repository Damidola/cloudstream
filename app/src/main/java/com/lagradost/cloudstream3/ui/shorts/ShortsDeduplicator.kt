package com.lagradost.cloudstream3.ui.shorts

import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe atomic multi-key deduplicator for TikTok/Shorts feed.
 * Prevents duplicate clips across 10 parallel workers, ShortsReserve, source cycling,
 * and expiring CDN stream URLs with rotating query tokens.
 */
internal class ShortsDeduplicator {
    private val claimedPages = ConcurrentHashMap.newKeySet<String>()
    private val claimedMedia = ConcurrentHashMap.newKeySet<String>()
    private val claimedTitles = ConcurrentHashMap.newKeySet<String>()
    private val visitedSourcePages = ConcurrentHashMap.newKeySet<String>()
    private val retriedCards = HashSet<String>()

    companion object {
        private val TRACKING_PARAMS = setOf(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
            "fbclid", "gclid", "ref", "src", "source", "token", "sig", "signature",
            "expires", "exp", "hash", "h", "t", "ts", "time", "rnd", "rand", "_"
        )

        /** Normalize a video page URL: strip scheme, trailing slash, fragment, and tracking params. */
        fun normalizePageUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return try {
                val uri = URI(trimmed)
                val host = (uri.host ?: "").lowercase().removePrefix("www.")
                val path = (uri.path ?: "").trimEnd('/').lowercase()
                val keptQuery = uri.rawQuery
                    ?.split('&')
                    ?.filter { it.isNotBlank() }
                    ?.filter { part ->
                        val key = part.substringBefore('=').lowercase()
                        key !in TRACKING_PARAMS && !key.startsWith("utm_")
                    }
                    ?.sorted()
                    ?.joinToString("&")
                    ?.takeIf { it.isNotEmpty() }
                if (host.isEmpty() && path.isEmpty()) {
                    trimmed.lowercase().substringBefore('#').trimEnd('/')
                } else {
                    buildString {
                        append(host)
                        append(path)
                        if (keptQuery != null) {
                            append('?')
                            append(keptQuery)
                        }
                    }
                }
            } catch (_: Throwable) {
                trimmed.lowercase()
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .removePrefix("www.")
                    .substringBefore('#')
                    .trimEnd('/')
            }
        }

        /** Normalize a CDN media/stream URL: host + path only (drops expiring token/hash query params). */
        fun normalizeMediaUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return try {
                val uri = URI(trimmed)
                val host = (uri.host ?: "").lowercase().removePrefix("www.")
                val path = (uri.path ?: "").trimEnd('/').lowercase()
                if (host.isEmpty() && path.isEmpty()) null else "$host$path"
            } catch (_: Throwable) {
                trimmed.lowercase()
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .removePrefix("www.")
                    .substringBefore('?')
                    .substringBefore('#')
                    .trimEnd('/')
                    .takeIf { it.isNotEmpty() }
            }
        }

        /** Fallback (apiName, normalizedTitle) key when titles are specific (> 6 chars). */
        fun normalizeTitleKey(apiName: String?, title: String?): String? {
            val site = apiName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val clean = title?.trim()
                ?.lowercase()
                ?.replace(Regex("[^\\p{L}\\p{N}]+"), " ")
                ?.trim()
                ?.takeIf { it.length > 6 }
                ?: return null
            return "$site|$clean"
        }
    }

    @Synchronized fun isSeen(apiName: String?, pageUrl: String?, title: String?, mediaUrl: String? = null): Boolean {
        normalizePageUrl(pageUrl)?.let { if (it in claimedPages) return true }
        normalizeMediaUrl(mediaUrl)?.let { if (it in claimedMedia) return true }
        normalizeTitleKey(apiName, title)?.let { if (it in claimedTitles) return true }
        return false
    }

    /** Atomically claim a card before extraction; returns false if already claimed by any worker. */
    @Synchronized fun tryClaimCard(apiName: String?, pageUrl: String?, title: String?): Boolean {
        val pageKey = normalizePageUrl(pageUrl)
        val titleKey = normalizeTitleKey(apiName, title)
        if (pageKey != null && !claimedPages.add(pageKey)) return false
        if (titleKey != null && !claimedTitles.add(titleKey)) {
            if (pageKey != null) claimedPages.remove(pageKey)
            return false
        }
        return true
    }

    /** Release a card that never reached the feed, at most once, so a later round can retry it. */
    @Synchronized
    fun releaseForRetry(apiName: String?, pageUrl: String?, title: String?): Boolean {
        val pageKey = normalizePageUrl(pageUrl)
        val titleKey = normalizeTitleKey(apiName, title)
        val retryKey = pageKey ?: titleKey ?: return false
        if (!retriedCards.add(retryKey)) return false
        pageKey?.let { claimedPages.remove(it) }
        titleKey?.let { claimedTitles.remove(it) }
        return true
    }

    /** Atomically claim a resolved stream/media URL; returns false if another page points to the same media. */
    @Synchronized fun tryClaimMedia(mediaUrl: String?): Boolean {
        val mediaKey = normalizeMediaUrl(mediaUrl) ?: return true
        return claimedMedia.add(mediaKey)
    }

    /** Record an already-present item (e.g., restored saved items) without rejecting it. */
    @Synchronized fun markSeen(apiName: String?, pageUrl: String?, title: String?, mediaUrl: String? = null) {
        normalizePageUrl(pageUrl)?.let { claimedPages.add(it) }
        normalizeTitleKey(apiName, title)?.let { claimedTitles.add(it) }
        normalizeMediaUrl(mediaUrl)?.let { claimedMedia.add(it) }
    }

    /** Atomically claim a (site, sourceKey, page) fetch so parallel workers/cycles never re-fetch the same page. */
    @Synchronized fun tryClaimSourcePage(site: String, sourceKey: String, page: Int): Boolean =
        visitedSourcePages.add("$site|$sourceKey|$page")

    @Synchronized fun clear() {
        claimedPages.clear()
        claimedMedia.clear()
        claimedTitles.clear()
        visitedSourcePages.clear()
        retriedCards.clear()
    }
}
