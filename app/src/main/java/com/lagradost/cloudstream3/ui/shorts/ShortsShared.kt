package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.utils.PlusSettings

/** Settings for all shorts plugins, and the overrides of single plugins.
 * A plugin without an override uses the shared value. */
object ShortsShared {
    /** Shared genres, empty for the default genre of every plugin */
    var genres: List<String>
        get() = PlusSettings.sharedShortsGenres
        set(value) {
            PlusSettings.sharedShortsGenres = value
        }

    /** Genres a plugin had before shared genres existed stay its own */
    fun genresOverridden(site: String): Boolean =
        PlusSettings.shortsGenreOverride(site) ?: PlusSettings.shortsGenres(site).isNotEmpty()

    fun setGenresOverride(site: String, genres: List<String>?) {
        if (genres == null) {
            PlusSettings.setShortsGenreOverride(site, false)
            PlusSettings.setShortsGenres(site, emptyList())
        } else {
            PlusSettings.setShortsGenreOverride(site, true)
            PlusSettings.setShortsGenres(site, genres)
        }
    }

    private fun sameGenre(a: String, b: String) = a == b ||
        (a in setOf("bondage", "tied-up") && b in setOf("bondage", "tied-up"))

    /** The genres the feed asks this plugin for */
    fun genresFor(site: String, api: com.lagradost.cloudstream3.MainAPI?): List<String> {
        if (genresOverridden(site)) return PlusSettings.shortsGenres(site)
        val shared = genres
        if (shared.isEmpty() || api == null) return emptyList()
        val own = PluginExtras.shortsGenres(api)
        val mapped = own.filter { (slug, _) -> shared.any { sameGenre(it, slug) } }.map { it.first }
        // Nothing of this site fits the shared choice, so it keeps its default genre
        return mapped
    }

    fun stopWordsOverridden(site: String) = PlusSettings.shortsStopOverride(site)

    /** Length in seconds, 0 for any */
    fun seconds(site: String) = PlusSettings.shortsOverrideSeconds(site) ?: PlusSettings.shortsSeconds
    fun minSeconds(site: String) = PlusSettings.shortsOverrideMinSeconds(site) ?: PlusSettings.shortsMinSeconds
    fun minQuality(site: String) = PlusSettings.shortsOverrideMinQuality(site) ?: PlusSettings.shortsMinQuality
    fun maxQuality(site: String) = PlusSettings.shortsOverrideMaxQuality(site) ?: PlusSettings.shortsMaxQuality
    fun vertical(site: String) = PlusSettings.shortsOverrideVertical(site) ?: PlusSettings.shortsVertical

    private val observedSiteTags = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    private val tagAffinity = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Records positive (+2 watched/liked) or negative (-1 quick skip) local affinity for neutral tag ranking */
    fun recordTagAffinity(tags: Collection<String>, delta: Int) {
        if (tags.isEmpty() || delta == 0) return
        for (raw in tags) {
            val norm = normalizeTagKey(raw)
            if (norm.length < 2) continue
            if (tagAffinity.size >= 400 && !tagAffinity.containsKey(norm)) continue
            val next = ((tagAffinity[norm] ?: 0) + delta).coerceIn(-20, 100)
            tagAffinity[norm] = next
        }
    }

    fun affinityScore(tagOrLabel: String): Int {
        val norm = normalizeTagKey(tagOrLabel)
        return if (norm.isEmpty()) 0 else (tagAffinity[norm] ?: 0)
    }

    /** Record real tags observed on videos from a shorts site so users can pick them */
    fun recordSiteTags(site: String, tags: Collection<String>) {
        if (tags.isEmpty()) return
        val set = observedSiteTags.getOrPut(site) {
            java.util.Collections.synchronizedSet(LinkedHashSet())
        }
        for (raw in tags) {
            val clean = raw.trim()
            if (clean.length in 2..32 && set.size < 500) set.add(clean)
        }
    }

    private const val LIVE_TAGS_TTL_MS = 24L * 60L * 60L * 1000L
    private const val MAX_LIVE_TAGS = 2500
    private val WS_REGEX = Regex("\\s+")
    private val COUNT_SUFFIX_REGEX = Regex("\\s*\\([0-9.,kKmM]+\\)$")
    private val NORM_KEY_REGEX = Regex("[^a-z0-9а-яё]+")

    /** Canonical dedup key so "big-tits", "Big Tits", "#bigtits", and "tag:big-tits" never duplicate */
    fun normalizeTagKey(raw: String): String =
        raw.removePrefix("tag:").removePrefix("#").trim().lowercase().replace(NORM_KEY_REGEX, "")

    fun addCustomTag(site: String, raw: String): Pair<String, String>? {
        val clean = raw.trim().removePrefix("#").trim()
        if (clean.length < 2) return null
        PlusSettings.addShortsCustomTag(site, clean)
        val slug = "tag:" + clean.lowercase().replace(WS_REGEX, "-")
        return slug to "#$clean"
    }
    private val liveFetchedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val liveCache = java.util.concurrent.ConcurrentHashMap<String, List<Pair<String, String>>>()

    private fun liveUrlsFor(api: com.lagradost.cloudstream3.MainAPI): List<String> {
        val base = api.mainUrl.trimEnd('/')
        return when {
            base.contains("tik.porn", true) -> listOf("$base/tags", "$base/")
            base.contains("waptap.com", true) -> listOf("$base/search/tags", "$base/categories")
            base.contains("xxxtik.com", true) -> listOf("$base/tags", "$base/categories", "$base/")
            base.contains("eporner.com", true) -> listOf("$base/categories/")
            base.contains("tubebdsm.com", true) -> listOf("$base/")
            base.contains("xnxx.com", true) -> listOf("$base/tags")
            base.contains("xhamster.com", true) -> listOf("$base/categories")
            base.contains("fapreel.com", true) -> listOf("$base/niches")
            base.contains("porntok.io", true) -> listOf("$base/")
            base.contains("tikpinay.com", true) -> listOf("$base/categories", "$base/tags")
            base.contains("ogfap.com", true) -> listOf("$base/explore")
            base.contains("sharesome.com", true) -> listOf("$base/topics")
            base.contains("erome.com", true) -> listOf("$base/explore")
            base.contains("epawg.com", true) -> listOf("$base/categories/", "$base/tags/")
            base.contains("javtrailers.com", true) -> listOf("$base/categories")
            base.contains("onlyscroll.com", true) || base.contains("sexreels.net", true) ||
                base.contains("swipefap.com", true) || base.contains("tik.cx", true) ||
                base.contains("fyptt.to", true) -> listOf("$base/")
            else -> listOf("$base/categories", "$base/tags", "$base/")
        }
    }

    /** Dynamically fetches and caches real site categories & tags for a Shorts plugin (24h TTL) */
    suspend fun refreshLiveCategoriesIfNeeded(api: com.lagradost.cloudstream3.MainAPI): List<Pair<String, String>> {
        val now = System.currentTimeMillis()
        val last = liveFetchedAt[api.name] ?: 0L
        if (now - last < LIVE_TAGS_TTL_MS && liveCache[api.name] != null) {
            return siteCategoriesAndTags(api)
        }
        val found = LinkedHashMap<String, String>()
        val skip = setOf(
            "tags", "categories", "category", "all", "home", "login", "signup", "register",
            "search", "trending", "popular", "new", "latest", "best", "top", "random", "upload",
            "privacy", "terms", "contact", "dmca", "help", "support", "about", "2257", "more"
        )
        for (url in liveUrlsFor(api)) {
            try {
                val doc = com.lagradost.cloudstream3.app.get(url, timeout = 8).document
                for (a in doc.select("a[href]")) {
                    val href = a.attr("href").trim()
                    val text = a.text().trim().replace(WS_REGEX, " ")
                    if (text.length !in 2..32 || text.any { it.isDigit() && text.length <= 4 }) continue
                    val lowerHref = href.lowercase()
                    val isCatOrTag = lowerHref.contains("/tag/") ||
                        lowerHref.contains("/tags/") ||
                        lowerHref.contains("/category/") ||
                        lowerHref.contains("/categories/") ||
                        lowerHref.contains("/cat/") ||
                        lowerHref.contains("/search/")
                    if (!isCatOrTag) continue
                    val rawSlug = href.substringBefore('?').substringBefore('#').trimEnd('/')
                        .substringAfterLast('/')
                        .substringBefore('.')
                        .lowercase()
                    if (rawSlug.length !in 2..40 || rawSlug in skip) continue
                    val cleanTitle = text.removePrefix("#").replace(COUNT_SUFFIX_REGEX, "").trim()
                    if (cleanTitle.length !in 2..28) continue
                    val key = if (lowerHref.contains("/tag") || lowerHref.contains("/search/")) "tag:$rawSlug" else rawSlug
                    val label = if (key.startsWith("tag:")) "#$cleanTitle" else cleanTitle
                    found.putIfAbsent(key, label)
                    if (found.size >= MAX_LIVE_TAGS) break
                }
            } catch (_: Throwable) {
                // Ignore individual endpoint failures; fallback list remains intact
            }
            if (found.size >= MAX_LIVE_TAGS) break
        }
        if (found.isNotEmpty()) {
            liveCache[api.name] = found.map { it.key to it.value }
            liveFetchedAt[api.name] = now
        }
        return siteCategoriesAndTags(api)
    }

    /** Real categories + tags available for a specific shorts plugin (deduplicated across all sources + custom tags) */
    fun siteCategoriesAndTags(api: com.lagradost.cloudstream3.MainAPI): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        val seenNorm = HashSet<String>()
        fun addUnique(slug: String, label: String) {
            val normLabel = normalizeTagKey(label)
            val normSlug = normalizeTagKey(slug)
            val canonical = normLabel.ifEmpty { normSlug }
            if (canonical.isEmpty()) return
            if (seenNorm.add(canonical)) {
                if (normSlug.isNotEmpty()) seenNorm.add(normSlug)
                out.putIfAbsent(slug, label)
            }
        }
        for ((slug, name) in PluginExtras.shortsGenres(api)) {
            addUnique(slug, name)
        }
        for (custom in PlusSettings.shortsCustomTags(api.name)) {
            val slug = "tag:" + custom.lowercase().replace(WS_REGEX, "-")
            addUnique(slug, "#$custom")
        }
        for (mp in api.mainPage) {
            val slug = mp.data.ifBlank { mp.name.lowercase().replace(' ', '-') }
            if (mp.name.isNotBlank()) addUnique(slug, mp.name)
        }
        for ((slug, name) in liveCache[api.name].orEmpty()) {
            addUnique(slug, name)
        }
        for (tag in observedSiteTags[api.name].orEmpty()) {
            val slug = "tag:" + tag.lowercase().replace(WS_REGEX, "-")
            addUnique(slug, "#$tag")
        }
        return out.map { it.key to it.value }
    }

    /** Selected #tags for a shorts site (from siteCategoriesAndTags) */
    fun selectedTagsFor(site: String): Set<String> =
        PlusSettings.shortsGenres(site)
            .filter { it.startsWith("tag:") }
            .map { it.removePrefix("tag:").lowercase() }
            .toSet()

    /** Raw blocked slugs/keys (2nd tap = red) for a shorts site */
    fun blockedRawFor(site: String): Set<String> = PlusSettings.shortsBlockedTags(site)

    /** Normalized lowercase blocked tag/category names for filtering */
    fun blockedTagsFor(site: String): Set<String> =
        PlusSettings.shortsBlockedTags(site)
            .map { it.removePrefix("tag:").removePrefix("#").trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun setBlockedTags(site: String, rawKeys: Set<String>) {
        PlusSettings.setShortsBlockedTags(site, rawKeys)
    }

    /** Normalized blocked tags combining 2nd-tap red tags + per-plugin manual stop words + shared Shorts stop words */
    fun effectiveBlockedNormFor(site: String): Set<String> {
        val out = HashSet<String>()
        for (k in blockedRawFor(site)) {
            normalizeTagKey(k).takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        for (w in com.lagradost.cloudstream3.ui.search.PluginSearchSettings[site].stopWords) {
            normalizeTagKey(w).takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        for (w in com.lagradost.cloudstream3.ui.StopWords.shorts.added) {
            normalizeTagKey(w).takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        return out
    }

    /** Removes tags that the user cycled out of Red from per-plugin & shared Shorts stop words so they stay in sync */
    fun unblockFromStopWords(site: String, unblockedNorms: Set<String>) {
        if (unblockedNorms.isEmpty()) return
        val cur = com.lagradost.cloudstream3.ui.search.PluginSearchSettings[site]
        val remainingSite = cur.stopWords.filterNot { normalizeTagKey(it) in unblockedNorms }
        if (remainingSite.size != cur.stopWords.size) {
            com.lagradost.cloudstream3.ui.search.PluginSearchSettings[site] =
                cur.copy(stopWords = remainingSite)
        }
        val sharedSw = com.lagradost.cloudstream3.ui.StopWords.shorts
        val remainingShared = sharedSw.added.filterNot { normalizeTagKey(it) in unblockedNorms }
        if (remainingShared.size != sharedSw.added.size) {
            com.lagradost.cloudstream3.ui.StopWords.shorts = sharedSw.copy(added = remainingShared)
        }
    }

    /** Common tags/categories shared across >= 2 installed Shorts plugins (deduplicated by normalized key) */
    fun commonGenresAndTags(): List<Pair<String, String>> {
        val shortsApis = apis.withLock { apis.toList() }.filter { PluginExtras.isShortsSource(it) }
        val pluginCountByNorm = LinkedHashMap<String, Int>()
        val labelByNorm = LinkedHashMap<String, String>()
        for (api in shortsApis) {
            val seenInPlugin = HashSet<String>()
            for ((slug, label) in siteCategoriesAndTags(api)) {
                val norm = normalizeTagKey(label).ifEmpty { normalizeTagKey(slug) }
                if (norm.isEmpty() || !seenInPlugin.add(norm)) continue
                pluginCountByNorm[norm] = (pluginCountByNorm[norm] ?: 0) + 1
                // Prefer clean non-hash title when available
                val prev = labelByNorm[norm]
                if (prev == null || (prev.startsWith("#") && !label.startsWith("#"))) {
                    labelByNorm[norm] = label
                }
            }
        }
        val minPlugins = if (shortsApis.size >= 2) 2 else 1
        return pluginCountByNorm
            .filter { it.value >= minPlugins }
            .keys
            .mapNotNull { norm -> labelByNorm[norm]?.let { norm to it } }
            .sortedBy { it.second.removePrefix("#").lowercase() }
    }

    /** Propagates Green (included), Red (blocked), and Neutral common-tag states to every Shorts plugin that has that tag */
    fun applyCommonTagStates(
        includedNorm: Set<String>,
        blockedNorm: Set<String>,
        allCommonNorm: Set<String>,
    ) {
        genres = includedNorm.toList()
        PlusSettings.sharedShortsBlockedTags = blockedNorm
        val shortsApis = apis.withLock { apis.toList() }.filter { PluginExtras.isShortsSource(it) }
        for (api in shortsApis) {
            val siteItems = siteCategoriesAndTags(api)
            val keyByNorm = HashMap<String, String>()
            for ((slug, label) in siteItems) {
                val norm = normalizeTagKey(label).ifEmpty { normalizeTagKey(slug) }
                if (norm.isNotEmpty()) keyByNorm.putIfAbsent(norm, slug)
            }
            val matchingCommon = allCommonNorm.filter { it in keyByNorm }
            if (matchingCommon.isEmpty()) continue

            val curIncluded = genresFor(api.name, api).toMutableList()
            val curBlocked = blockedRawFor(api.name).toMutableSet()

            for (norm in matchingCommon) {
                val siteKey = keyByNorm[norm] ?: continue
                // Remove old state for this common tag first
                curIncluded.removeAll { normalizeTagKey(it) == norm }
                curBlocked.removeAll { normalizeTagKey(it) == norm }
                when {
                    norm in includedNorm -> if (siteKey !in curIncluded) curIncluded.add(siteKey)
                    norm in blockedNorm -> curBlocked.add(siteKey)
                }
            }

            if (curIncluded.isNotEmpty() || genresOverridden(api.name)) {
                setGenresOverride(api.name, curIncluded)
                PluginExtras.useShortsGenres(api, curIncluded.filterNot { it.startsWith("tag:") })
            }
            setBlockedTags(api.name, curBlocked)
        }
    }

    /** Every genre of the shorts plugins, once, for the shared choice */
    fun allGenres(): List<Pair<String, String>> {
        val all = LinkedHashMap<String, String>()
        for (api in apis.withLock { apis.toList() }) {
            if (!PluginExtras.isShortsSource(api)) continue
            for ((slug, name) in PluginExtras.shortsGenres(api)) {
                val key = if (slug == "tied-up") "bondage" else slug
                if (key == "vertical" || key == "all") continue
                all.putIfAbsent(key, name)
            }
        }
        return all.map { it.key to it.value }
    }
}
