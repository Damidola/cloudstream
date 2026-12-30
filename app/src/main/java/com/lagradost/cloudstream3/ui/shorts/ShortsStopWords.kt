package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.StopWords
import com.lagradost.cloudstream3.ui.search.SearchFilters
import com.lagradost.cloudstream3.utils.PlusSettings
import java.util.concurrent.ConcurrentHashMap

/** Stop words of the shorts group in the feed: the defaults that the plugins bring and the changes
 * of the user, as the regular plugins apply them themselves. */
object ShortsStopWords {
    enum class Kind { BOTH, TAG_ONLY, EXACT_TAG }

    private val lesbian = Regex(
        "(?iu)(?<![\\p{L}\\p{N}])(?:lesbians?|girls|лесби|лесбиян(?:ка|ки|ок|ке|ку|кой|кам|" +
            "ками|ках|ский|ская|ское|ские)?|девуш(?:ки|ек|кам|ках)|дівчат(?:а|ам|ами|ах)?)(?![\\p{L}\\p{N}])"
    )

    class Rules(
        both: List<String>,
        tagOnly: List<String>,
        val exactTags: List<String>,
        private val added: List<String>,
    ) {
        private val addedKeys = added.map { com.lagradost.cloudstream3.plugins.ShortsTags.key(it) }
            .filter { it.isNotEmpty() }.toSet()
        private val bothPattern = pattern(both)
        private val tagPattern = pattern(tagOnly)

        fun stops(name: String, tags: List<String>): Boolean {
            if (HiddenVideos.hasStopWord(added, name, tags)) return true
            // The feed shows equivalent spellings of a tag only once; blocking one blocks all of them
            if (addedKeys.isNotEmpty() && tags.any {
                    com.lagradost.cloudstream3.plugins.ShortsTags.key(it) in addedKeys
                }) return true
            val fields = listOf(name) + tags
            // As in the regular plugins: lesbian videos are not left out by the default words
            if (fields.any { lesbian.containsMatchIn(it) }) return false
            if (bothPattern != null && fields.any { bothPattern.containsMatchIn(it) }) return true
            if (tagPattern != null && tags.any { tagPattern.containsMatchIn(it) }) return true
            return tags.any { tag ->
                val clean = tag.trim().trimStart('#').trim().lowercase()
                exactTags.any { it == clean }
            }
        }

        private fun pattern(words: List<String>): Regex? {
            val list = words.filter { it.isNotBlank() }
            if (list.isEmpty()) return null
            return Regex(
                "(?iu)(?<![\\p{L}\\p{N}])(?:" +
                    list.joinToString("|") { word ->
                        word.split(' ').joinToString("[\\s_-]+") { Regex.escape(it) }
                    } +
                    ")(?![\\p{L}\\p{N}])"
            )
        }
    }

    private class Cached(val version: Int, val api: Any?, val rules: Rules)

    private val cache = ConcurrentHashMap<String, Cached>()

    /** The stop words the user set for shorts always apply */
    fun active(site: String): Boolean = true

    private fun rules(site: String): Rules {
        val version = StopWords.version
        val api = getApiFromNameNull(site)
        cache[site]?.let { if (it.version == version && it.api === api) return it.rules }
        val words = api?.let { PluginExtras.userStopWords(it) }
        // A plugin with its own stop words does not use the shared ones
        // Own words of the site are added to the shared shorts list, they no longer replace it
        val common = StopWords.shorts
        val own = StopWords.ofSite(site)
        val allowed = (common.removed + own.removed).toSet()
        val defaults = (words?.first.orEmpty() + words?.second.orEmpty()).distinct()
            .filter { it !in allowed }
        val types = api?.let { PluginExtras.shortsTagStopWords(it) }.orEmpty()
        val both = ArrayList<String>()
        val tagOnly = ArrayList<String>()
        val exact = ArrayList<String>()
        for (word in defaults) {
            when (types[word]) {
                Kind.TAG_ONLY -> tagOnly += word
                Kind.EXACT_TAG -> exact += word.lowercase()
                else -> both += word
            }
        }
        val rules = Rules(both, tagOnly, exact, StopWords.addedFor(site))
        cache[site] = Cached(version, api, rules)
        return rules
    }

    fun isStopped(site: String, name: String, tags: List<String>): Boolean {
        if (!PluginExtras.isShortsSource(site)) return HiddenVideos.isStopped(site, name, tags)
        if (!active(site) || SearchFilters.isUnfiltered) return false
        return rules(site).stops(name, tags)
    }
}
