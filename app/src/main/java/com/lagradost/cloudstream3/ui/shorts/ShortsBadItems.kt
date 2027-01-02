package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.utils.PlusSettings
import org.json.JSONObject

/** Videos that did not play (no picture, or an error). They are not restored from the saved
 * feed or the reserve for [TTL_MS], so a broken video does not come back on every start. */
object ShortsBadItems {
    private const val TTL_MS = 3L * 24 * 60 * 60 * 1000
    private const val MAX = 300

    private fun key(card: SearchResponse) = card.apiName + "|" + card.url

    private fun read(): JSONObject = try {
        JSONObject(PlusSettings.shortsBadItems ?: "{}")
    } catch (_: Exception) {
        JSONObject()
    }

    @Synchronized
    fun mark(card: SearchResponse) {
        val now = System.currentTimeMillis()
        val json = read()
        json.put(key(card), now)
        val keys = json.keys().asSequence().toList()
        for (k in keys) if (now - json.optLong(k) > TTL_MS) json.remove(k)
        val left = json.keys().asSequence().toList()
        if (left.size > MAX) left.sortedBy { json.optLong(it) }.take(left.size - MAX).forEach { json.remove(it) }
        PlusSettings.shortsBadItems = json.toString()
    }

    @Synchronized
    fun isBad(card: SearchResponse): Boolean {
        val at = read().optLong(key(card), 0L)
        return at > 0L && System.currentTimeMillis() - at <= TTL_MS
    }
}
