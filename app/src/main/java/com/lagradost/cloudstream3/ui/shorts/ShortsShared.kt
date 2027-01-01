package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.APIHolder.apis
import kotlinx.coroutines.launch
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.PlusSettings

/** Settings for all feed/shorts plugins, and the overrides of single plugins.
 * A plugin without an override uses the shared value. */
object ShortsShared {
    /** Shared genres/tags, empty for the default genre of every plugin */
    var genres: List<String>
        get() = PlusSettings.sharedShortsGenres
        set(value) {
            PlusSettings.sharedShortsGenres = value
        }

    /** Ordered list of pinned global tags (#1 = index 0, #2 = index 1, ...) */
    var pinnedGenres: List<String>
        get() = PlusSettings.sharedShortsPinnedTags
        set(value) {
            PlusSettings.sharedShortsPinnedTags = value
        }

    /** Global manually added custom priority ("good") tags */
    var customGlobalTags: List<String>
        get() = PlusSettings.sharedShortsCustomTags
        set(value) {
            PlusSettings.sharedShortsCustomTags = value
        }

    /** Ordered list of pinned per-plugin tags (#1 = index 0, #2 = index 1, ...) */
    fun pinnedTagsFor(site: String): List<String> = PlusSettings.shortsPinnedTags(site)

    fun setPinnedTags(site: String, tags: List<String>) {
        PlusSettings.setShortsPinnedTags(site, tags)
    }

    /** Toggles long-press pin (#1, #2, #3...) for a tag/category in a specific plugin */
    fun togglePluginPin(site: String, rawKey: String): List<String> {
        val next = ShortsTagEngine.togglePin(pinnedTagsFor(site), rawKey)
        setPinnedTags(site, next)
        return next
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

    /** The genres the feed asks this plugin for, with pinned tags first and flexible synonym matching */
    fun genresFor(site: String, api: MainAPI?): List<String> {
        // Own genres plus the plugin's mainPage categories, so formerly regular plugins map global tags too
        val own = api?.let { a -> PluginExtras.shortsGenres(a).ifEmpty { ownCategoriesAndTags(a) } }.orEmpty()
        val blocked = blockedNormForFiltering(site)
        if (genresOverridden(site)) {
            val saved = PlusSettings.shortsGenres(site)
            val sitePins = pinnedTagsFor(site)
            if (sitePins.isEmpty() && pinnedGenres.isEmpty()) return saved
            val out = LinkedHashSet<String>()
            // 1. Plugin's own pinned items first in exact pin order
            for (pin in sitePins) {
                saved.firstOrNull { ShortsTagEngine.tagsMatch(pin, it) }?.let { out.add(it) }
            }
            // 2. If plugin has no pins of its own, also bubble up matching global pinned genres
            if (sitePins.isEmpty() && pinnedGenres.isNotEmpty() && own.isNotEmpty()) {
                val mappedGlobal = ShortsTagEngine.mapGenresForSite(own, pinnedGenres, emptySet(), blocked)
                out.addAll(mappedGlobal)
            }
            out.addAll(saved)
            return out.toList()
        }
        val globalPinned = pinnedGenres
        val globalIncluded = (genres + customGlobalTags).map { normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet()
        if ((globalPinned.isEmpty() && globalIncluded.isEmpty()) || api == null) return emptyList()
        // Nothing of this site fits the shared choice -> empty list, so it keeps its default genre safely
        return ShortsTagEngine.mapGenresForSite(own, globalPinned, globalIncluded, blocked)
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
        var changed = false
        for (raw in tags) {
            val clean = raw.trim()
            if (clean.length in 2..32 && set.size < 500 && set.add(clean)) changed = true
        }
        if (changed) invalidateGlobalTags(urgent = false)
    }

    private const val LIVE_TAGS_TTL_MS = 24L * 60L * 60L * 1000L
    private const val MAX_LIVE_TAGS = 2500
    private val WS_REGEX = Regex("\\s+")
    private val COUNT_SUFFIX_REGEX = Regex("\\s*\\([0-9.,kKmM]+\\)$")

    /** Canonical dedup key so "big-tits", "Big Tits", "#bigtits", and "tag:big-tits" never duplicate */
    fun normalizeTagKey(raw: String): String = ShortsTagEngine.normalizeKey(raw)

    fun addCustomTag(site: String, raw: String): Pair<String, String>? {
        val clean = raw.trim().removePrefix("#").trim()
        if (clean.length < 2) return null
        PlusSettings.addShortsCustomTag(site, clean)
        val slug = "tag:" + clean.lowercase().replace(WS_REGEX, "-")
        return slug to "#$clean"
    }

    private val liveFetchedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val liveCache = java.util.concurrent.ConcurrentHashMap<String, List<Pair<String, String>>>()

    private fun liveUrlsFor(api: MainAPI): List<String> {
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

    /** Dynamically fetches and caches real site categories & tags for a plugin (24h TTL) */
    suspend fun refreshLiveCategoriesIfNeeded(api: MainAPI): List<Pair<String, String>> {
        val now = System.currentTimeMillis()
        val last = liveFetchedAt[api.name] ?: 0L
        if (now - last < LIVE_TAGS_TTL_MS && liveCache[api.name] != null) {
            return siteCategoriesAndTags(api)
        }
        val found = LinkedHashMap<String, String>()
        val skip = setOf(
            "tags", "categories", "category", "all", "home", "login", "signup", "register",
            "search", "trending", "popular", "new", "latest", "best", "top", "random", "upload",
            "live", "cams", "models", "pornstars", "channels", "contact", "terms", "privacy",
            "dmca", "faq", "help", "about", "menu", "next", "prev", "more", "videos", "shorts"
        )
        for (url in liveUrlsFor(api)) {
            if (found.size >= MAX_LIVE_TAGS) break
            try {
                val doc = com.lagradost.cloudstream3.app.get(url, timeout = 8).document
                for (a in doc.select("a[href]")) {
                    if (found.size >= MAX_LIVE_TAGS) break
                    val href = a.attr("href").trim().lowercase()
                    val isTagLink = href.contains("/tag/") || href.contains("/tags/") ||
                        href.contains("/category/") || href.contains("/categories/") ||
                        href.contains("/cat/") || href.contains("/niche") ||
                        href.contains("/topic") || href.contains("/genre") ||
                        href.contains("/search/tag")
                    if (!isTagLink) continue
                    val rawText = a.text().trim()
                        .replace(COUNT_SUFFIX_REGEX, "")
                        .replace(WS_REGEX, " ")
                        .trimStart('#').trim()
                    if (rawText.length !in 2..36) continue
                    val lower = rawText.lowercase()
                    if (lower in skip || lower.all { it.isDigit() }) continue
                    val slug = "tag:" + lower.replace(WS_REGEX, "-")
                    found.putIfAbsent(slug, "#$rawText")
                }
            } catch (_: Throwable) {
            }
        }
        if (found.isNotEmpty()) {
            val updated = found.map { it.key to it.value }
            val changed = liveCache[api.name] != updated
            liveCache[api.name] = updated
            liveFetchedAt[api.name] = now
            if (changed) invalidateGlobalTags(urgent = false)
        }
        return siteCategoriesAndTags(api)
    }

    /** Real categories + tags available for a specific plugin (deduplicated across all sources + custom tags) */
    fun siteCategoriesAndTags(api: MainAPI): List<Pair<String, String>> =
        ownCategoriesAndTags(api, withGlobal = true)

    /** Categories and tags a plugin really has itself (without the curated global tags) */
    fun ownCategoriesAndTags(api: MainAPI): List<Pair<String, String>> =
        ownCategoriesAndTags(api, withGlobal = false)

    private fun ownCategoriesAndTags(api: MainAPI, withGlobal: Boolean): List<Pair<String, String>> {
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
        // Cross-site global tags, so every plugin (also formerly regular ones) has tags to pick.
        // The "tag:" prefix keeps them out of the genres a shorts plugin is asked for.
        if (withGlobal) for ((norm, label) in ShortsTagEngine.CURATED_GLOBAL_TAGS) {
            addUnique("tag:$norm", label)
        }
        if (withGlobal) for (custom in customGlobalTags) {
            val slug = "tag:" + custom.lowercase().replace(WS_REGEX, "-")
            addUnique(slug, "#$custom")
        }
        return out.map { it.key to it.value }
    }

    /** Selected #tags for a shorts site (from siteCategoriesAndTags + custom tags) */
    fun selectedTagsFor(site: String): Set<String> {
        val out = LinkedHashSet<String>()
        for (g in PlusSettings.shortsGenres(site)) {
            val clean = g.removePrefix("tag:").trim().lowercase()
            if (clean.isNotEmpty() && clean != "all" && clean != "vertical") out.add(clean)
        }
        for (c in PlusSettings.shortsCustomTags(site)) {
            val clean = c.trim().lowercase()
            if (clean.isNotEmpty()) out.add(clean)
        }
        return out
    }

    /** Raw blocked slugs/keys (2nd tap = red) for a site */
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

    /**
     * Normalized blocked tags combining:
     * - global red tags (sharedShortsBlockedTags)
     * - per-plugin red tags (blockedRawFor)
     * - per-plugin manual stop words (including long-press tag block)
     * - shared Shorts stop words
     */
    /** Blocked keys used for filtering: the full strict set only when the strict toggle is on, else per-plugin red tags as before v49 */
    fun blockedNormForFiltering(site: String): Set<String> =
        if (PlusSettings.strictTagBlocking) effectiveBlockedNormFor(site)
        else blockedTagsFor(site).map { normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet()

    fun effectiveBlockedNormFor(site: String): Set<String> {
        val out = HashSet<String>()
        // Global red tags apply to every site only while strict blocking is on
        val globalRed = if (PlusSettings.strictTagBlocking) PlusSettings.sharedShortsBlockedTags else emptySet()
        for (k in globalRed) {
            normalizeTagKey(k).takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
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

    /** Builds the effective TagProfile for [site] combining per-plugin pins/tags and global pins/tags */
    fun effectiveTagProfileFor(site: String): ShortsTagEngine.TagProfile {
        val pluginPinned = pinnedTagsFor(site).map { normalizeTagKey(it) }.filter { it.isNotEmpty() }
        val pluginIncluded = selectedTagsFor(site).map { normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet()
        val globalPinned = pinnedGenres.map { normalizeTagKey(it) }.filter { it.isNotEmpty() }
        val globalIncluded = (genres + customGlobalTags)
            .map { normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet()
        val blocked = blockedNormForFiltering(site)
        return ShortsTagEngine.TagProfile(
            pluginPinned = pluginPinned,
            pluginIncluded = pluginIncluded,
            globalPinned = globalPinned,
            globalIncluded = globalIncluded,
            blocked = blocked,
        )
    }

    /** True if [site] actually supports/exposes at least one of the user's active global tags */
    fun siteHasAnyGlobalTag(site: String): Boolean {
        val globalPinned = pinnedGenres
        val globalIncluded = (genres + customGlobalTags).map { normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet()
        if (globalPinned.isEmpty() && globalIncluded.isEmpty()) return false
        val api = getApiFromNameNull(site) ?: return false
        val catalog = siteCategoriesAndTags(api)
        if (catalog.isEmpty()) return false
        return ShortsTagEngine.sitePriorityMultiplier(catalog, globalPinned, globalIncluded) > 1.0
    }

    /** True if tag filtering/prioritization should run for [site] */
    fun hasActiveTagFilters(site: String): Boolean {
        val p = effectiveTagProfileFor(site)
        if (p.blocked.isNotEmpty() || p.hasPluginPriority) return true
        return p.hasGlobalPriority && siteHasAnyGlobalTag(site)
    }

    /** Super-priority score for a video/category on [site] */
    fun tagScoreFor(site: String, name: String, tags: Collection<String>): Int =
        ShortsTagEngine.scoreMatch(name, tags, effectiveTagProfileFor(site))

    /** Super-priority score for a SearchResponse card on [site] */
    fun cardTagScore(site: String, card: SearchResponse): Int {
        val listed = if (PluginExtras.isShortsSource(site)) PluginExtras.shortsInfo(site, card.url) else null
        val tags = (SearchMetaStore[card]?.tags.orEmpty() + listed?.tags.orEmpty()).distinct()
        return tagScoreFor(site, card.name, tags)
    }

    /** SitePool weight multiplier: strongly boosts sites that have matching global/pinned tags, leaves others at 1.0x */
    fun siteTagBoost(site: String): Double {
        val globalPinned = pinnedGenres
        val globalIncluded = (genres + customGlobalTags).map { normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet()
        if (globalPinned.isEmpty() && globalIncluded.isEmpty()) return 1.0
        val api = getApiFromNameNull(site) ?: return 1.0
        val catalog = siteCategoriesAndTags(api)
        return ShortsTagEngine.sitePriorityMultiplier(catalog, globalPinned, globalIncluded)
    }

    /** Top pinned/selected tags converted to search queries for SiteFeed when fetching from a site */
    fun preferredSearchQueriesFor(site: String, api: MainAPI): List<Pair<String, Double>> {
        val profile = effectiveTagProfileFor(site)
        if (!profile.hasAnyPriority) return emptyList()
        val labelByNorm = HashMap<String, String>()
        for ((norm, label) in ShortsTagEngine.CURATED_GLOBAL_TAGS) {
            labelByNorm[norm] = label.lowercase()
        }
        for (custom in customGlobalTags + PlusSettings.shortsCustomTags(site)) {
            val n = normalizeTagKey(custom)
            if (n.isNotEmpty()) labelByNorm[n] = custom.trim().lowercase()
        }
        for ((slug, label) in siteCategoriesAndTags(api)) {
            val n = normalizeTagKey(label).ifEmpty { normalizeTagKey(slug) }
            if (n.isNotEmpty()) labelByNorm.putIfAbsent(n, label.removePrefix("#").trim().lowercase())
        }
        val out = LinkedHashMap<String, Double>()
        fun addQuery(norm: String, weight: Double) {
            val q = (labelByNorm[norm] ?: norm).trim()
            if (q.length < 2 || q in out) return
            out[q] = weight
        }
        profile.pluginPinned.take(3).forEachIndexed { i, k -> addQuery(k, (0.95 - i * 0.08).coerceAtLeast(0.70)) }
        profile.globalPinned.take(3).forEachIndexed { i, k -> addQuery(k, (0.88 - i * 0.08).coerceAtLeast(0.65)) }
        profile.pluginIncluded.take(2).forEach { addQuery(it, 0.58) }
        if (siteHasAnyGlobalTag(site)) {
            profile.globalIncluded.take(2).forEach { addQuery(it, 0.52) }
        }
        return out.entries.take(5).map { it.key to it.value }
    }

    /**
     * Global tags list combining our curated popular tags, user's custom global good tags,
     * and common tags discovered across installed Shorts plugins (deduplicated by normalized key).
     */
    private class GlobalTagCache(
        val plugins: List<MainAPI>,
        val version: Long,
        val tags: List<Pair<String, String>>,
        val counts: Map<String, Int>,
        val ownKeys: List<Set<String>>,
        val pluginsByKey: Map<String, MutableSet<Int>>,
    )

    @Volatile private var globalTagCache: GlobalTagCache? = null
    private val globalTagVersion = java.util.concurrent.atomic.AtomicLong(0)
    private val globalTagBuildLock = Any()
    private val globalTagWarming = java.util.concurrent.atomic.AtomicBoolean(false)
    private val globalTagUrgent = java.util.concurrent.atomic.AtomicBoolean(false)
    private val globalTagScope by lazy {
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
        )
    }

    fun invalidateGlobalTags(urgent: Boolean = true) {
        globalTagVersion.incrementAndGet()
        if (urgent) globalTagUrgent.set(true)
        prewarmGlobalTags()
    }

    private fun globalTagsCurrent(cache: GlobalTagCache?): Boolean {
        if (cache == null || cache.version != globalTagVersion.get()) return false
        return apis.withLock {
            if (apis.size != cache.plugins.size) false
            else {
                var same = true
                var i = 0
                for (api in apis) {
                    if (i >= cache.plugins.size || api !== cache.plugins[i]) {
                        same = false
                        break
                    }
                    i++
                }
                same
            }
        }
    }

    private fun countPlugins(index: Map<String, Set<Int>>, norm: String, label: String): Int? {
        val key = normalizeTagKey(norm).ifEmpty { normalizeTagKey(label) }
        if (key.isEmpty()) return null
        val syns = ShortsTagEngine.synonymsFor(key)
        if (syns.size == 1) return index[syns.first()]?.size ?: 0
        val matched = HashSet<Int>()
        for (syn in syns) index[syn]?.let { matched.addAll(it) }
        return matched.size
    }

    private fun rebuildGlobalTags(): GlobalTagCache = synchronized(globalTagBuildLock) {
        globalTagCache?.let { if (globalTagsCurrent(it)) return@synchronized it }
        // Every installed plugin, also formerly regular ones: their mainPage categories count too
        val version = globalTagVersion.get()
        val shortsApis = apis.withLock { apis.toList() }
        val perPlugin = shortsApis.map { ownCategoriesAndTags(it) }
        val base = ShortsTagEngine.buildGlobalTagList(perPlugin)
        val custom = customGlobalTags
        val tags = if (custom.isEmpty()) base.toList() else {
            val out = LinkedHashMap<String, String>()
            for ((norm, label) in base) out[norm] = label
            for (c in custom) {
                val norm = normalizeTagKey(c)
                if (norm.isNotEmpty() && norm !in out) out[norm] = c
            }
            out.entries.map { it.key to it.value }
                .sortedBy { it.second.removePrefix("#").lowercase() }
        }

        val index = HashMap<String, MutableSet<Int>>()
        val normalization = HashMap<String, String>()
        val synonymCache = HashMap<String, Set<String>>()
        val ownKeys = perPlugin.mapIndexed { plugin, categories ->
            val keys = HashSet<String>()
            for ((slug, label) in categories) {
                for (raw in arrayOf(slug, label)) {
                    val n = normalization.getOrPut(raw) { normalizeTagKey(raw) }
                    if (n.isNotEmpty()) keys.addAll(synonymCache.getOrPut(n) { ShortsTagEngine.synonymsFor(n) })
                }
            }
            for (key in keys) index.getOrPut(key) { HashSet() }.add(plugin)
            keys
        }
        val counts = HashMap<String, Int>()
        for ((norm, label) in tags) {
            countPlugins(index, norm, label)?.let { counts[norm] = it }
        }
        GlobalTagCache(shortsApis, version, tags, counts, ownKeys, index).also {
            globalTagCache = it
        }
    }

    fun prewarmGlobalTags() {
        if (!globalTagWarming.compareAndSet(false, true)) return
        globalTagScope.launch {
            try {
                // Coalesce bursts of tags discovered while the feed is loading.
                if (!globalTagUrgent.getAndSet(false)) kotlinx.coroutines.delay(300L)
                var rounds = 0
                do {
                    rebuildGlobalTags()
                    rounds++
                    if (globalTagsCurrent(globalTagCache)) break
                    kotlinx.coroutines.delay(if (globalTagUrgent.getAndSet(false)) 0L else 1_000L)
                } while (rounds < 3)
            } catch (e: Exception) {
                com.lagradost.cloudstream3.mvvm.logError(e)
            } finally {
                globalTagWarming.set(false)
            }
        }
    }

    private fun onUiThread(): Boolean =
        android.os.Looper.getMainLooper() != null &&
            android.os.Looper.myLooper() == android.os.Looper.getMainLooper()

    private fun globalTagSnapshot(): GlobalTagCache? {
        val cache = globalTagCache
        if (globalTagsCurrent(cache)) return cache
        if (onUiThread()) {
            prewarmGlobalTags()
            return cache
        }
        return rebuildGlobalTags()
    }

    fun hasGlobalTagCache(): Boolean = globalTagCache != null

    fun commonGenresAndTags(): List<Pair<String, String>> {
        val cache = globalTagSnapshot()
        if (cache != null) return cache.tags
        // Cold start: never block the UI. The dialog is opened after background preparation.
        return ShortsTagEngine.CURATED_GLOBAL_TAGS
    }

    fun whenGlobalTagsReady(activity: android.app.Activity, action: () -> Unit) {
        if (globalTagCache != null) {
            globalTagSnapshot()
            action()
            return
        }
        globalTagScope.launch {
            try {
                rebuildGlobalTags()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    if (!activity.isFinishing && !activity.isDestroyed) action()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                com.lagradost.cloudstream3.mvvm.logError(e)
            }
        }
    }

    /**
     * Propagates Pinned (#1, #2, #3...), Green (included), Red (blocked), and Neutral global tag states
     * to every Shorts plugin that has a matching tag (flexible synonym matching).
     * Plugins that do NOT have a tag are left untouched so they keep working normally.
     */
    fun applyCommonTagStates(
        includedNorm: Set<String>,
        blockedNorm: Set<String>,
        allCommonNorm: Set<String>,
        pinnedNorm: List<String> = emptyList(),
    ) {
        val cleanPinned = pinnedNorm.map { normalizeTagKey(it) }.filter { it.isNotEmpty() && it !in blockedNorm }.distinct()
        val orderedIncluded = (cleanPinned + includedNorm.filterNot { it in cleanPinned || it in blockedNorm }).distinct()
        genres = orderedIncluded
        pinnedGenres = cleanPinned
        PlusSettings.sharedShortsBlockedTags = blockedNorm

        // Propagate to per-plugin overrides on a background thread with O(N) hash-indexed matching
        // so tapping OK / adding custom tags NEVER blocks the main thread or causes ANR.
        val snapshotApis = apis.withLock { apis.toList() }
        val activeCommon = (orderedIncluded + blockedNorm).toSet()
        ioSafe {
            propagateCommonTagStatesToPlugins(
                shortsApis = snapshotApis,
                orderedIncluded = orderedIncluded,
                blockedNorm = blockedNorm,
                allCommonNorm = allCommonNorm,
                activeCommon = activeCommon,
                cleanPinned = cleanPinned,
            )
        }
    }

    internal fun propagateCommonTagStatesToPlugins(
        shortsApis: List<MainAPI>,
        orderedIncluded: List<String>,
        blockedNorm: Set<String>,
        allCommonNorm: Set<String>,
        activeCommon: Set<String>,
        cleanPinned: List<String>,
    ) {
        val includedSet = orderedIncluded.toSet()
        // Precompute synonym sets for each common tag once
        val commonSynByNorm = HashMap<String, Set<String>>(allCommonNorm.size * 2)
        for (norm in allCommonNorm) {
            if (norm.isNotEmpty()) commonSynByNorm[norm] = ShortsTagEngine.synonymsFor(norm)
        }

        for (api in shortsApis) {
            // Only the plugin's own categories: curated global tags are added to every picker
            val siteItems = ownCategoriesAndTags(api)
            if (siteItems.isEmpty()) continue

            // Index site items once in O(siteItems.size): normalized key -> list of raw slugs
            val slugsByNorm = HashMap<String, MutableList<String>>(siteItems.size * 2)
            for ((slug, label) in siteItems) {
                val nSlug = normalizeTagKey(slug)
                if (nSlug.isNotEmpty()) slugsByNorm.getOrPut(nSlug) { ArrayList(2) }.add(slug)
                val nLabel = normalizeTagKey(label)
                if (nLabel.isNotEmpty() && nLabel != nSlug) {
                    slugsByNorm.getOrPut(nLabel) { ArrayList(2) }.add(slug)
                }
            }

            // Fast O(commonTags) lookup via synonym hash index instead of O(commonTags * siteItems) regex scans
            val matchedSlugsByCommon = LinkedHashMap<String, List<String>>()
            for ((norm, syns) in commonSynByNorm) {
                var found: LinkedHashSet<String>? = null
                for (syn in syns) {
                    val list = slugsByNorm[syn] ?: continue
                    if (found == null) found = LinkedHashSet(list.size)
                    found.addAll(list)
                }
                if (found != null && found.isNotEmpty()) {
                    matchedSlugsByCommon[norm] = found.toList()
                }
            }
            if (matchedSlugsByCommon.isEmpty()) continue

            val curIncluded = genresFor(api.name, api).toMutableList()
            val curBlocked = blockedRawFor(api.name).toMutableSet()
            val hadOverride = genresOverridden(api.name)
            // If this plugin had no override and none of the active included/blocked tags matched it, skip writes
            if (!hadOverride && curBlocked.isEmpty() && matchedSlugsByCommon.keys.none { it in activeCommon }) {
                continue
            }

            val allManagedSlugs = HashSet<String>()
            for ((_, slugs) in matchedSlugsByCommon) allManagedSlugs.addAll(slugs)
            curIncluded.removeAll { it in allManagedSlugs }
            curBlocked.removeAll { it in allManagedSlugs }

            for ((norm, slugs) in matchedSlugsByCommon) {
                when {
                    norm in blockedNorm -> curBlocked.addAll(slugs)
                    norm in includedSet -> {
                        for (s in slugs) if (s !in curIncluded) curIncluded.add(s)
                    }
                }
            }

            // Reorder curIncluded so plugin pins come first, then global pins in exact #1, #2, #3... order
            val sitePins = pinnedTagsFor(api.name)
            val reordered = ArrayList<String>(curIncluded.size)
            for (pin in sitePins) {
                curIncluded.filter { ShortsTagEngine.tagsMatch(pin, it) }.forEach { if (it !in reordered) reordered.add(it) }
            }
            for (gPin in cleanPinned) {
                curIncluded.filter { ShortsTagEngine.tagsMatch(gPin, it) }.forEach { if (it !in reordered) reordered.add(it) }
            }
            for (item in curIncluded) {
                if (item !in reordered) reordered.add(item)
            }

            if (reordered.isNotEmpty() || hadOverride) {
                setGenresOverride(api.name, reordered)
                PluginExtras.useShortsGenres(api, reordered.filterNot { it.startsWith("tag:") })
            }
            setBlockedTags(api.name, curBlocked)
        }
    }

    /** Normalized keys (with synonyms) of the categories/tags a plugin really has itself */
    private fun ownTagKeys(api: MainAPI): Set<String> {
        val keys = HashSet<String>()
        for ((slug, label) in ownCategoriesAndTags(api)) {
            for (raw in listOf(slug, label)) {
                val n = normalizeTagKey(raw)
                if (n.isNotEmpty()) keys.addAll(ShortsTagEngine.synonymsFor(n))
            }
        }
        return keys
    }

    /**
     * How many installed plugins really have each global tag (by normalized key),
     * so the Global Tags chips can show which tags overlap across sites.
     */
    fun globalTagPluginCounts(tags: List<Pair<String, String>>): Map<String, Int> {
        val cache = globalTagSnapshot() ?: return emptyMap()
        if (tags == cache.tags) return cache.counts
        val out = HashMap<String, Int>()
        for ((norm, label) in tags) {
            val cached = cache.counts[norm]
            if (cached != null) out[norm] = cached
            else countPlugins(cache.pluginsByKey, norm, label)?.let { out[norm] = it }
        }
        return out
    }

    /**
     * Active global tags (pinned or selected, not blocked) that match this plugin's own
     * categories/tags, as normalized keys with their synonyms.
     */
    fun activeGlobalTagKeysFor(api: MainAPI): Set<String> {
        val blocked = PlusSettings.sharedShortsBlockedTags.map { normalizeTagKey(it) }.toSet()
        val active = (pinnedGenres + genres + customGlobalTags)
            .map { normalizeTagKey(it) }
            .filter { it.isNotEmpty() && it !in blocked }
        if (active.isEmpty()) return emptySet()
        val cache = globalTagSnapshot()
        val pluginIndex = cache?.plugins?.indexOfFirst { it === api } ?: -1
        val own = if (cache != null && pluginIndex >= 0) cache.ownKeys[pluginIndex]
            else if (onUiThread()) {
                // Only this plugin is needed if the global cache has not been prepared yet.
                ownTagKeys(api)
            } else ownTagKeys(api)
        val out = HashSet<String>()
        for (tag in active) {
            val syns = ShortsTagEngine.synonymsFor(tag)
            if (syns.any { it in own }) out.addAll(syns)
        }
        return out
    }

    /** Every genre of the installed plugins, once, for the shared choice */
    fun allGenres(): List<Pair<String, String>> {
        val all = LinkedHashMap<String, String>()
        for (api in apis.withLock { apis.toList() }) {
            for ((slug, name) in PluginExtras.shortsGenres(api)) {
                val key = if (slug == "tied-up") "bondage" else slug
                if (key == "vertical" || key == "all") continue
                all.putIfAbsent(key, name)
            }
        }
        return all.map { it.key to it.value }
    }
}
