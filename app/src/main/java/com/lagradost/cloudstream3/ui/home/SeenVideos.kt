package com.lagradost.cloudstream3.ui.home

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import java.util.concurrent.ConcurrentLinkedQueue

/** What was on a card before, so that the homepage has something else the next time.
 * Only remembers the hashes of the links. */
object SeenVideos {
    private const val KEY = "plus_seen_videos"
    private const val LIMIT = 3000

    /** The newest are at the end */
    private val seen = LinkedHashSet<Int>()
    /** Lock-free queue so main-thread card binding never blocks on background split() or SharedPrefs read */
    private val pending = ConcurrentLinkedQueue<Int>()
    private var isRead = false
    private var isChanged = false

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    private fun read() {
        if (isRead) return
        isRead = true
        safe {
            preferences?.getString(KEY, null)?.split(',')
                ?.mapNotNullTo(seen) { it.toIntOrNull(36) }
        }
    }

    private fun drainPending() {
        while (true) {
            val hash = pending.poll() ?: break
            seen.remove(hash)
            seen += hash
            isChanged = true
        }
    }

    fun add(url: String) {
        pending.add(url.hashCode())
    }

    @Synchronized
    fun save() {
        read()
        drainPending()
        if (!isChanged) return
        isChanged = false
        while (seen.size > LIMIT) seen.remove(seen.first())
        val text = seen.joinToString(",") { it.toString(36) }
        preferences?.edit { putString(KEY, text) }
    }

    /** Those that were never on screen, and all others with the oldest first */
    @Synchronized
    fun <T> split(items: List<T>, url: (T) -> String): Pair<List<T>, List<T>> {
        read()
        drainPending()
        val (old, new) = items.partition { url(it).hashCode() in seen }
        if (old.isEmpty()) return new to old
        val ages = seen.withIndex().associate { it.value to it.index }
        return new to old.sortedBy { ages[url(it).hashCode()] }
    }
}
