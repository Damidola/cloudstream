package com.lagradost.cloudstream3.ui

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.search.PluginSearchSettings
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap

/** Words that leave out a video. The plugins bring some, for all sites and for their own, and the
 * user can take those away and add more. Only the changes are saved, so that new words of a plugin
 * are not lost. */
object StopWords {
    private const val KEY = "plus_stop_words"
    private const val SHORTS_KEY = "plus_shorts_stop_words"
    private const val SHORTS_CLEARED_KEY = "plus_shorts_stop_words_cleared_v1"
    private const val SHORTS_SOURCES_KEY = "plus_stop_words_shorts_sources"

    @Volatile
    private var shortsSources: Set<String>? = null

    /** @param removed Words of the plugins that do not count anymore */
    data class Changes(val removed: List<String> = emptyList(), val added: List<String> = emptyList()) {
        /** @param own What the plugin brings */
        fun of(own: List<String>) = added + own.filter { it !in removed }

        fun plus(words: List<String>, own: List<String>) = Changes(
            removed - words.toSet(), (words.filter { it !in own } + added).distinct()
        )

        fun minus(word: String, own: List<String>) = Changes(
            if (word in own) (removed + word).distinct() else removed, added - word
        )
    }

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    @Volatile
    private var saved: Changes? = null

    /** For all sites together */
    var common: Changes
        get() = saved ?: load().also { saved = it }
        set(value) {
            // Preserve the initial shorts list before the regular one changes
            shorts
            saved = value
            preferences?.edit {
                putString(
                    KEY, JSONObject()
                        .put("removed", JSONArray(value.removed))
                        .put("added", JSONArray(value.added)).toString()
                )
            }
            changed()
        }

    private fun encode(value: Changes): String = JSONObject()
        .put("removed", JSONArray(value.removed))
        .put("added", JSONArray(value.added)).toString()

    @Volatile
    private var savedShorts: Changes? = null

    /** Independent list for all shorts plugins, empty unless the user adds words */
    var shorts: Changes
        @Synchronized get() {
            savedShorts?.let { return it }
            val prefs = preferences ?: return Changes()
            val value = if (prefs.getBoolean(SHORTS_CLEARED_KEY, false)) safe {
                val json = JSONObject(prefs.getString(SHORTS_KEY, null) ?: "{}")
                Changes(json.words("removed"), json.words("added"))
            } ?: Changes() else Changes().also {
                prefs.edit {
                    putString(SHORTS_KEY, encode(it))
                    putBoolean(SHORTS_CLEARED_KEY, true)
                }
            }
            savedShorts = value
            return value
        }
        @Synchronized set(value) {
            savedShorts = value
            preferences?.edit { putString(SHORTS_KEY, encode(value)) }
            changed()
        }

    /** Saved videos of the feed can be read before the plugins are loaded */
    @Synchronized
    private fun rememberShorts(api: MainAPI) {
        val known = knownShorts()
        if (api.name !in known) {
            val next = known + api.name
            shortsSources = next
            preferences?.edit { putStringSet(SHORTS_SOURCES_KEY, next) }
        }
    }

    @Synchronized
    private fun knownShorts(): Set<String> {
        shortsSources?.let { return it }
        val initial = preferences?.getStringSet(SHORTS_SOURCES_KEY, null)?.toSet()
            ?: setOf("Eporner FAPS", "Tik.Porn", "TubeBDSM Shorts", "Waptap",
                "xHamster Shorts", "XNXX Shorts", "XXXTik")
        if (preferences != null) shortsSources = initial
        return initial
    }

    fun sharedFor(api: MainAPI): Changes {
        if (PluginExtras.isShortsSource(api)) {
            if (shortsSources?.contains(api.name) != true) rememberShorts(api)
            return shorts
        }
        return common
    }

    fun sharedFor(site: String): Changes {
        val api = getApiFromNameNull(site)
        if (api != null) return sharedFor(api)
        return if (site in knownShorts()) shorts else common
    }

    fun ofSite(name: String) = PluginSearchSettings[name].let { Changes(it.allowedWords, it.stopWords) }

    private fun load(): Changes = safe {
        val json = JSONObject(preferences?.getString(KEY, null) ?: return@safe null)
        Changes(json.words("removed"), json.words("added"))
    } ?: Changes()

    fun JSONObject.words(key: String): List<String> = optJSONArray(key)?.let { words ->
        (0 until words.length()).map { words.getString(it) }
    }.orEmpty()

    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var version = 0
        private set

    fun listen(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun unlisten(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /** Some videos may be allowed again and others not anymore */
    fun changed() {
        version++
        told.clear()
        mainHandler.post { listeners.forEach { it() } }
        HiddenVideos.forgetRefused()
        HiddenVideos.changed()
    }

    private val cyrillic = Regex("\\p{IsCyrillic}")

    /** The words of the user that count for this site */
    fun addedFor(site: String): List<String> {
        val settings = PluginSearchSettings[site]
        val shared = sharedFor(site)
        if (shared.added.isEmpty()) return settings.stopWords
        val api = getApiFromNameNull(site)
        return settings.stopWords +
                commonAdded(api, api?.let { PluginExtras.stopWords(it) }?.first, shared)
                    .filter { it !in settings.allowedWords }
    }

    /** @param words Those for all sites that the plugin brings, null if it does not know any */
    private fun commonAdded(api: MainAPI?, words: List<String>?, shared: Changes): List<String> = when {
        words != null && words.isEmpty() && !(api != null && PluginExtras.isShortsSource(api)) -> emptyList()
        // English words are only for English sites and the other way round
        api?.lang == "ru" -> shared.added.filter { cyrillic.containsMatchIn(it) }
        else -> shared.added
    }

    /** The words for all sites that count for this one, also those that were taken away only here */
    fun commonFor(api: MainAPI): List<String> {
        val words = PluginExtras.userStopWords(api)?.first
        val shared = sharedFor(api)
        return (commonAdded(api, words, shared) + shared.of(words.orEmpty()).filter { it !in shared.added })
            .distinct()
    }

    private val told: MutableMap<MainAPI, Boolean> = Collections.synchronizedMap(WeakHashMap())

    /** The plugin reads the tags of every page, the app only knows some. Costs nothing if it
     * already knows them. */
    fun tell(api: MainAPI) {
        if (told.put(api, true) == true) return
        val words = PluginExtras.stopWords(api) ?: return
        val site = ofSite(api.name)
        val all = if (words.first.isEmpty() && !PluginExtras.isShortsSource(api)) Changes() else sharedFor(api)
        PluginExtras.changeStopWords(
            api, listOf(all.removed, all.added, site.removed, site.added)
        )
    }
}
