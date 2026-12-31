package com.lagradost.cloudstream3.ui

import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.search.PluginSearchSettings
import com.lagradost.cloudstream3.ui.search.SearchFilters
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.utils.DataStoreHelper
import java.util.concurrent.atomic.AtomicInteger

/** Videos that should not be shown again, see [WatchType.HIDDEN] */
object HiddenVideos {
    private val keysLock = Any()

    @Volatile
    private var keys: Set<String>? = null

    private val counter = AtomicInteger()
    private val listCounter = AtomicInteger()
    /** Changes when the list of hidden videos may have changed */
    val listRevision: Int get() = listCounter.get()
    private val _version = MutableLiveData(0)

    /** Changes when something was hidden or is shown again */
    val version: LiveData<Int> get() = _version

    private fun notifyVersionNow() {
        val next = counter.incrementAndGet()
        safe {
            val isMain = try {
                Looper.getMainLooper() != null && Looper.myLooper() == Looper.getMainLooper()
            } catch (_: Throwable) {
                false
            }
            if (isMain) _version.value = next else _version.postValue(next)
        }
    }

    /** Has to be called when a video may have been hidden, or with another account */
    fun reload() {
        val changed = synchronized(keysLock) {
            val old = keys
            val new = load()
            keys = new
            listCounter.incrementAndGet()
            old != new
        }
        if (changed) changed()
    }

    /** Takes it out everywhere at once, it still has to be saved */
    fun hide(site: String, url: String, name: String) {
        synchronized(keysLock) {
            keys = (keys ?: load()) + keysOf(site, url, name)
            listCounter.incrementAndGet()
        }
        notifyVersionNow()
    }

    /** Test hook to reset in-memory hidden keys without touching persistent storage */
    internal fun setKeysForTest(testKeys: Set<String>?) {
        synchronized(keysLock) {
            keys = testKeys
            listCounter.incrementAndGet()
        }
    }

    private const val REFUSED_KEY = "plus_refused_videos"
    private const val MAX_REFUSED = 1500

    /** Videos whose page has shown that they belong to something that is left out */
    private val refused: LinkedHashSet<String> by lazy {
        LinkedHashSet(getKey<Array<String>>(REFUSED_KEY)?.toList().orEmpty())
    }

    private val refusal = Regex("(?iu)скрыто фильтром|hidden by category filter")

    fun isRefusal(error: String) = refusal.containsMatchIn(error)

    /** Found out before anybody has opened them. Their cards stay until something new is loaded,
     * nothing goes away while somebody looks at it. */
    private val refusedLater = LinkedHashSet<String>()

    /** Has to be called when new videos are loaded */
    fun applyRefused() {
        val keys = synchronized(this) {
            refusedLater.toList().also { refusedLater.clear() }.filter { refused.add(it) }
        }
        if (keys.isNotEmpty()) save()
    }

    private fun save() = setKey(REFUSED_KEY, synchronized(this) {
        while (refused.size > MAX_REFUSED) refused.remove(refused.first())
        refused.toTypedArray()
    })

    fun refuse(site: String, url: String, isLater: Boolean = false) {
        val key = keysOf(site, url, "").first()
        if (isLater) {
            synchronized(this) { if (key !in refused) refusedLater.add(key) }
            return
        }
        synchronized(this) { if (!refused.add(key)) return }
        save()
        changed()
    }

    /** What is left out has changed, so all of them have to be looked at again */
    fun forgetRefused() {
        synchronized(this) {
            refused.clear()
            refusedLater.clear()
        }
        removeKey(REFUSED_KEY)
    }

    private fun isRefused(card: SearchResponse) = !SearchFilters.isUnfiltered &&
            synchronized(this) { keysOf(card.apiName, card.url, "").first() in refused }

    /** Has to be called when something else may have to be hidden */
    fun changed() = _version.postValue(counter.incrementAndGet())

    /** @param words The beginning of a word is enough, as most languages change the end */
    fun hasStopWord(words: List<String>, name: String, tags: List<String>): Boolean {
        if (words.isEmpty()) return false
        val texts = tags + name
        return words.any { word ->
            texts.any { text ->
                var index = text.indexOf(word, ignoreCase = true)
                while (index > 0 && text[index - 1].isLetterOrDigit())
                    index = text.indexOf(word, index + 1, ignoreCase = true)
                index >= 0
            }
        }
    }

    /** If the user does not want such videos from this site */
    fun isStopped(site: String, name: String, tags: List<String>) =
        !SearchFilters.isUnfiltered && hasStopWord(StopWords.addedFor(site), name, tags)

    private fun load(): Set<String> = safe {
        DataStoreHelper.getAllWatchStateIds().orEmpty()
            .filter { DataStoreHelper.getResultWatchState(it) == WatchType.HIDDEN }
            .flatMap { id ->
                val video = DataStoreHelper.getBookmarkedData(id)
                video?.let { keysOf(it.apiName, it.url, it.name) }.orEmpty() +
                        getKey<Array<String>>(folder, id.toString()).orEmpty()
            }.toSet()
    }.orEmpty()

    private val folder get() = "${DataStoreHelper.currentAccount}/plus_hidden_cards"

    /** The card may have another link and title than the page that was opened with it */
    fun rememberCard(id: Int, site: String, url: String, name: String) {
        setKey(folder, id.toString(), keysOf(site, url, name).toTypedArray())
        listCounter.incrementAndGet()
    }

    /** Everything that is hidden, the newest first */
    fun all(): List<DataStoreHelper.BookmarkedData> = safe {
        DataStoreHelper.getAllWatchStateIds().orEmpty()
            .filter { DataStoreHelper.getResultWatchState(it) == WatchType.HIDDEN }
            .mapNotNull { DataStoreHelper.getBookmarkedData(it) }
            .map { if (KnownTitles.isTitle(it.name)) it else it.copy(name = nameOf(it)) }
            .sortedByDescending { it.latestUpdatedTime }
    }.orEmpty()

    private fun nameOf(video: DataStoreHelper.BookmarkedData): String =
        KnownTitles.nameOf(video.url, video.name, titleOf(video.id)).takeIf { KnownTitles.isTitle(it) }
        // The address mostly has the name in it
            ?: video.url.substringBefore('?').trimEnd('/').substringAfterLast('/')
                .substringBeforeLast('.').replace(Regex("[-_]+"), " ").trim().ifBlank { video.url }

    /** The name of the card that was hidden, its page may not have had one */
    private fun titleOf(id: Int?): String? = safe {
        getKey<Array<String>>(folder, id.toString())
            ?.firstNotNullOfOrNull { it.substringAfter("\n\n", "").ifBlank { null } }
            ?.replaceFirstChar { it.uppercase() }
    }

    /** They are in no list after this, [reload] has to be called */
    fun forget(ids: Collection<Int>) {
        listCounter.incrementAndGet()
        for (id in ids) {
            DataStoreHelper.deleteBookmarkedData(id)
            removeKey(folder, id.toString())
        }
    }

    fun restore(ids: List<Int>) {
        forget(ids)
        reload()
        MainActivity.bookmarksUpdatedEvent(true)
        MainActivity.reloadLibraryEvent(true)
    }

    /** The page may have another link than the card, but then it still has the same name */
    fun keysOf(site: String, url: String, name: String): List<String> {
        val trimmedSite = site.trim()
        val trimmedUrl = url.trim().substringBefore('#')
        val path = trimmedUrl.substringAfter("://").substringAfter('/').trimEnd('/').ifBlank { trimmedUrl }
        val title = name.trim().lowercase()
        return listOfNotNull(
            "$trimmedSite\n$path", if (title.length >= 12) "$trimmedSite\n\n$title" else null
        )
    }

    private fun currentKeys(): Set<String> = keys ?: synchronized(keysLock) {
        keys ?: load().also { keys = it }
    }

    /** Only the videos that were hidden by hand, without the stop words */
    fun isHidden(card: SearchResponse): Boolean {
        val hidden = currentKeys()
        return isRefused(card) ||
            (hidden.isNotEmpty() && keysOf(card.apiName, card.url, card.name).any { it in hidden })
    }

    fun filter(list: List<SearchResponse>): List<SearchResponse> {
        val hidden = currentKeys()
        return list.filter { card ->
            !isRefused(card) && (hidden.isEmpty() || keysOf(card.apiName, card.url, card.name).none { it in hidden }) &&
                    !isStopped(card.apiName, card.name, SearchMetaStore[card]?.tags.orEmpty())
        }
    }
}
