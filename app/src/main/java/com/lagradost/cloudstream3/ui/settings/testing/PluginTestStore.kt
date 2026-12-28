package com.lagradost.cloudstream3.ui.settings.testing

import androidx.core.content.edit
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import org.json.JSONObject

/** Remembers the results and what is left, so that the test continues if the app was closed */
object PluginTestStore {
    /** @param success Null if it has not finished
     * @param attempts How often it was started without finishing */
    class Entry(
        val success: Boolean?, val message: String?, val level: String?, val attempts: Int
    )

    /** One that closes the app every time would never let the others finish */
    const val MAX_ATTEMPTS = 2
    private const val MAX_AGE_MS = 60L * 60 * 1000
    private const val TIME = "time"

    private val preferences get() = context?.getSharedPreferences("plugin_tests", 0)

    private fun toJson(entry: Entry) = JSONObject().put("success", entry.success)
        .put("message", entry.message).put("level", entry.level).put("attempts", entry.attempts)
        .toString()

    operator fun get(name: String): Entry? = safe {
        val json = JSONObject(preferences?.getString("test_$name", null) ?: return@safe null)
        Entry(
            if (json.has("success")) json.getBoolean("success") else null,
            json.optString("message").ifBlank { null },
            json.optString("level").ifBlank { null },
            json.optInt("attempts")
        )
    }

    /** Written at once, as the app could be closed a moment later */
    private fun put(name: String, entry: Entry) {
        preferences?.edit(commit = true) {
            putString("test_$name", toJson(entry))
            putLong(TIME, System.currentTimeMillis())
        }
    }

    fun start(names: List<String>) {
        preferences?.edit(commit = true) {
            clear()
            for (name in names) putString("test_$name", toJson(Entry(null, null, null, 0)))
            putLong(TIME, System.currentTimeMillis())
        }
    }

    fun started(name: String) {
        put(name, Entry(null, null, null, (get(name)?.attempts ?: 0) + 1))
    }

    fun finished(name: String, success: Boolean, message: String?, level: String) {
        put(name, Entry(success, message, level, 0))
    }

    /** Keeps the results, but nothing is left to do */
    fun cancel() {
        val all = preferences?.all?.keys.orEmpty().filter { it.startsWith("test_") }
        val unfinished = all.filter { get(it.removePrefix("test_"))?.success == null }
        preferences?.edit(commit = true) { unfinished.forEach { remove(it) } }
    }

    /** False if the test was stopped so long ago that nobody waits for it */
    val isRecent: Boolean
        get() = System.currentTimeMillis() - (preferences?.getLong(TIME, 0) ?: 0) < MAX_AGE_MS
}
