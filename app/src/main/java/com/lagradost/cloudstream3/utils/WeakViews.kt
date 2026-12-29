package com.lagradost.cloudstream3.utils

/** A copy of what is still there. Everything in a WeakHashMap may disappear at any moment, also
 * between asking for its size and reading it, which makes toList crash. */
fun <K : Any, V> Map<K, V>.alive(): List<Pair<K, V>> {
    val all = ArrayList<Pair<K, V>>()
    for (entry in this) {
        val key: K? = entry.key
        if (key != null) all += key to entry.value
    }
    return all
}
