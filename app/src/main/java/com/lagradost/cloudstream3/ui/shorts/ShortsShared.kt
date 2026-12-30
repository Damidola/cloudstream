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
    fun minQuality(site: String) = PlusSettings.shortsOverrideMinQuality(site) ?: PlusSettings.shortsMinQuality
    fun maxQuality(site: String) = PlusSettings.shortsOverrideMaxQuality(site) ?: PlusSettings.shortsMaxQuality
    fun vertical(site: String) = PlusSettings.shortsOverrideVertical(site) ?: PlusSettings.shortsVertical

    private val observedSiteTags = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()

    /** Record real tags observed on videos from a shorts site so users can pick them */
    fun recordSiteTags(site: String, tags: Collection<String>) {
        if (tags.isEmpty()) return
        val set = observedSiteTags.getOrPut(site) {
            java.util.Collections.synchronizedSet(LinkedHashSet())
        }
        for (raw in tags) {
            val clean = raw.trim()
            if (clean.length in 2..32 && set.size < 80) set.add(clean)
        }
    }

    /** Real categories + tags available for a specific shorts plugin */
    fun siteCategoriesAndTags(api: com.lagradost.cloudstream3.MainAPI): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        for ((slug, name) in PluginExtras.shortsGenres(api)) {
            out.putIfAbsent(slug, name)
        }
        for (mp in api.mainPage) {
            val slug = mp.data.ifBlank { mp.name.lowercase().replace(' ', '-') }
            out.putIfAbsent(slug, mp.name)
        }
        for (tag in observedSiteTags[api.name].orEmpty()) {
            val slug = "tag:" + tag.lowercase()
            out.putIfAbsent(slug, "#$tag")
        }
        return out.map { it.key to it.value }
    }

    /** Selected #tags for a shorts site (from siteCategoriesAndTags) */
    fun selectedTagsFor(site: String): Set<String> =
        PlusSettings.shortsGenres(site)
            .filter { it.startsWith("tag:") }
            .map { it.removePrefix("tag:").lowercase() }
            .toSet()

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
