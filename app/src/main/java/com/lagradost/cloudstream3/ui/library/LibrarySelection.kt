package com.lagradost.cloudstream3.ui.library

import com.lagradost.cloudstream3.syncproviders.SyncAPI

/** The videos of the lists that were chosen to do something with all of them */
class LibrarySelection {
    private val chosen = LinkedHashMap<String, SyncAPI.LibraryItem>()

    /** A touch chooses a video and does not open it */
    var isOn = false
        set(value) {
            field = value
            if (!value) chosen.clear()
        }

    val items get() = chosen.values.toList()

    private fun keyOf(item: SyncAPI.LibraryItem) = "${item.apiName}|${item.url}"

    operator fun contains(item: SyncAPI.LibraryItem) = isOn && keyOf(item) in chosen

    fun toggle(item: SyncAPI.LibraryItem) {
        val key = keyOf(item)
        if (chosen.remove(key) == null) chosen[key] = item
    }

    /** Again if all of them are chosen, then none is */
    fun toggleAll(items: List<SyncAPI.LibraryItem>) {
        val isAll = items.all { keyOf(it) in chosen }
        for (item in items) if (isAll) chosen -= keyOf(item) else chosen[keyOf(item)] = item
    }
}
