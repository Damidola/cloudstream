
package com.lagradost.cloudstream3.ui.stats

import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.plugins.ShortsTags
import com.lagradost.cloudstream3.ui.search.LengthStore
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.ui.shorts.ShortVideo
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.PlusSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

internal data class VideoMetadata(
    val tags: List<String> = emptyList(),
    val durationMs: Long = 0L,
    val author: String? = null,
) {
    val isEmpty get() = tags.isEmpty() && durationMs <= 0L && author.isNullOrBlank()

    fun merge(other: VideoMetadata?): VideoMetadata {
        if (other == null) return this
        return VideoMetadata(
            ShortsTags.clean(tags + other.tags),
            if (durationMs > 0L) durationMs else other.durationMs,
            author?.takeIf { it.isNotBlank() } ?: other.author?.takeIf { it.isNotBlank() },
        )
    }
}

/** Metadata already received for watched or liked videos. Nothing here loads from the network. */
internal object WatchMetadata {
    private val lock = Any()
    private val writing = Any()
    private var entries: HashMap<String, VideoMetadata>? = null
    private var changed = false

    fun key(apiName: String, url: String) = apiName + "\n" + url
    fun key(card: SearchResponse) = key(card.apiName, card.url)

    private fun file() = context?.let { File(it.filesDir, "plus_watch_metadata.json") }

    private fun read(): HashMap<String, VideoMetadata> = entries ?: HashMap<String, VideoMetadata>().also { all ->
        safe {
            val stored = file()
            if (stored?.exists() == true) {
                val json = JSONObject(stored.readText())
                for (key in json.keys()) {
                    val item = json.optJSONObject(key) ?: continue
                    val array = item.optJSONArray("tags")
                    val tags = if (array == null) emptyList() else
                        (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }
                    all[key] = VideoMetadata(
                        tags,
                        item.optLong("duration").coerceAtLeast(0L),
                        item.optString("author").takeIf { it.isNotBlank() },
                    )
                }
            }
        }
        entries = all
    }

    fun available(
        card: SearchResponse,
        video: ShortVideo? = null,
        response: LoadResponse? = null,
        includeSaved: Boolean = true,
    ): VideoMetadata = available(card.apiName, card.url, card, video, response, includeSaved)

    fun available(
        apiName: String,
        url: String,
        card: SearchResponse? = null,
        video: ShortVideo? = null,
        response: LoadResponse? = null,
        includeSaved: Boolean = true,
    ): VideoMetadata {
        val saved = if (includeSaved) synchronized(lock) { read()[key(apiName, url)] } else null
        val meta = card?.let { SearchMetaStore.cached(it) }
            ?: SearchMetaStore.cached(apiName, url)
        val info = if (saved != null && saved.tags.isNotEmpty() && saved.durationMs > 0L &&
            !saved.author.isNullOrBlank() && video == null && response == null
        ) null else PluginExtras.shortsInfo(apiName, url)
        val tags = ShortsTags.clean(
            saved?.tags.orEmpty() + video?.pageTags.orEmpty() + response?.tags.orEmpty() +
                meta?.tags.orEmpty() + info?.tags.orEmpty()
        )
        val length = LengthStore[url]
        val exact = length?.takeIf { it.exact && it.seconds > 0 }?.let { it.seconds * 1000L }
        val duration = listOfNotNull(
            video?.durationMs?.takeIf { it > 0L },
            saved?.durationMs?.takeIf { it > 0L },
            exact,
            meta?.durationSeconds?.takeIf { it > 0 }?.let { it * 1000L },
            length?.seconds?.takeIf { it > 0 }?.let { it * 1000L },
            response?.duration?.takeIf { it > 0 }?.let { it * 60_000L },
        ).firstOrNull() ?: 0L
        val author = listOf(video?.pageAuthor, saved?.author, info?.author)
            .firstOrNull { !it.isNullOrBlank() }?.trim()
        return VideoMetadata(tags, duration, author)
    }

    fun record(
        card: SearchResponse,
        video: ShortVideo? = null,
        response: LoadResponse? = null,
        save: Boolean = false,
    ) {
        if (PlusSettings.incognito) return
        safe {
            val value = available(card, video, response)
            if (value.isEmpty) return@safe
            synchronized(lock) {
                val all = read()
                val key = key(card)
                if (all[key] != value) {
                    all[key] = value
                    changed = true
                }
            }
            if (save) saveLater()
        }
    }

    fun stored(): Map<String, VideoMetadata> = synchronized(lock) { HashMap(read()) }

    fun remove(keys: Collection<String>, keep: Set<String> = emptySet()) {
        synchronized(lock) {
            val all = read()
            for (key in keys) {
                if (key !in keep && all.remove(key) != null) changed = true
            }
        }
    }

    fun removeIf(predicate: (String) -> Boolean) {
        synchronized(lock) {
            val iterator = read().keys.iterator()
            while (iterator.hasNext()) {
                if (predicate(iterator.next())) {
                    iterator.remove()
                    changed = true
                }
            }
        }
    }

    fun saveLater() = ioSafe { save() }

    fun save() = synchronized(writing) {
        val snapshot = synchronized(lock) {
            if (!changed) null else {
                changed = false
                HashMap(read())
            }
        }
        if (snapshot != null) {
            val result = safe {
                val json = JSONObject()
                for ((key, value) in snapshot) {
                    val item = JSONObject()
                        .put("tags", JSONArray(value.tags))
                        .put("duration", value.durationMs)
                    value.author?.let { item.put("author", it) }
                    json.put(key, item)
                }
                val target = file() ?: throw java.io.IOException("No context")
                val temporary = File(target.parentFile, target.name + ".tmp")
                temporary.writeText(json.toString())
                if (!temporary.renameTo(target)) target.writeText(json.toString())
            }
            if (result == null) synchronized(lock) { changed = true }
        }
    }

    fun normalized(text: String): String = text.trim().lowercase(Locale.ROOT)
}
