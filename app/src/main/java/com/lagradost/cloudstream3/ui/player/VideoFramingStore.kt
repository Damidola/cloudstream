package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.CloudStreamApp
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Remembers the two-finger pinch/pan framing of individual videos.
 * Translations are stored as fractions of the player size so a later open
 * restores the same framing on any screen size.
 */
object VideoFramingStore {
    const val FILE_NAME = "plus_video_framing.json"
    const val MAX_ENTRIES = 500
    const val RESET_SCALE = 1.02f
    const val RESET_PAN_FRACTION = 0.02f

    data class Framing(
        val scale: Float,
        val txFraction: Float,
        val tyFraction: Float,
    )

    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Framing>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Framing>?): Boolean =
            size > MAX_ENTRIES
    }
    @Volatile
    private var loaded = false
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CloudStream-VideoFraming").apply { isDaemon = true }
    }

    fun normalizeKey(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().substringBefore('#').trim()
    }

    /** True when the framing is effectively the untouched 1x picture. */
    fun isDefaultFraming(scale: Float, txFraction: Float, tyFraction: Float): Boolean =
        scale <= RESET_SCALE &&
            kotlin.math.abs(txFraction) <= RESET_PAN_FRACTION &&
            kotlin.math.abs(tyFraction) <= RESET_PAN_FRACTION

    fun get(key: String): Framing? {
        val normalized = normalizeKey(key)
        if (normalized.isEmpty()) return null
        ensureLoaded()
        synchronized(lock) { return entries[normalized] }
    }

    /** Saves [framing], or removes the entry when it is back at the default 1x framing. */
    fun put(key: String, framing: Framing) {
        val normalized = normalizeKey(key)
        if (normalized.isEmpty()) return
        ensureLoaded()
        synchronized(lock) {
            if (isDefaultFraming(framing.scale, framing.txFraction, framing.tyFraction)) {
                entries.remove(normalized)
            } else {
                entries[normalized] = framing
            }
        }
        persistAsync()
    }

    fun remove(key: String) {
        val normalized = normalizeKey(key)
        if (normalized.isEmpty()) return
        ensureLoaded()
        val removed = synchronized(lock) { entries.remove(normalized) != null }
        if (removed) persistAsync()
    }

    internal fun snapshot(): Map<String, Framing> = synchronized(lock) { LinkedHashMap(entries) }

    internal fun clearMemory() {
        synchronized(lock) {
            entries.clear()
            loaded = false
        }
    }

    internal fun serialize(map: Map<String, Framing>): String {
        val root = JSONObject()
        for ((key, framing) in map) {
            root.put(
                key,
                JSONObject()
                    .put("scale", framing.scale.toDouble())
                    .put("tx", framing.txFraction.toDouble())
                    .put("ty", framing.tyFraction.toDouble())
            )
        }
        return root.toString()
    }

    internal fun deserialize(json: String): LinkedHashMap<String, Framing> {
        val out = LinkedHashMap<String, Framing>()
        if (json.isBlank()) return out
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return out
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = root.optJSONObject(key) ?: continue
            val scale = obj.optDouble("scale", 1.0).toFloat()
            if (!scale.isFinite() || scale <= 0f) continue
            out[key] = Framing(
                scale = scale,
                txFraction = obj.optDouble("tx", 0.0).toFloat(),
                tyFraction = obj.optDouble("ty", 0.0).toFloat(),
            )
        }
        return out
    }

    private fun file(): File? = CloudStreamApp.context?.filesDir?.let { File(it, FILE_NAME) }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            loaded = true
            val text = runCatching { file()?.takeIf { it.exists() }?.readText() }.getOrNull() ?: return
            val parsed = deserialize(text)
            for ((key, framing) in parsed) entries[key] = framing
        }
    }

    private fun persistAsync() {
        val text = serialize(snapshot())
        io.execute {
            runCatching {
                val out = file() ?: return@execute
                val tmp = File(out.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(out)) {
                    out.writeText(text)
                    tmp.delete()
                }
            }
        }
    }
}
