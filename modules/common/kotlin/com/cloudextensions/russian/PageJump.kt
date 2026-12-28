package com.cloudextensions.russian

import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** Addresses of any page of a list, made from the link to its second page. */
object PageJump {
    private val pageKey = Regex("(?i)p|pg|page|paged|pageno|page_num|page_number|from|from_.+")
    private val offsetKey = Regex("(?i)start|offset|skip")
    private val pathNumber = Regex("""(?<!\d)0?2(?!\d)""")

    /** Null if the link does not say how its pages are numbered. */
    fun to(first: String, second: PageRequest, page: Int): PageRequest? {
        if (page < 2) return null
        if (page == 2) return second
        if (second.data != null) return null
        val url = second.url.toHttpUrlOrNull() ?: return null
        val old = first.toHttpUrlOrNull() ?: return null
        val builder = url.newBuilder()
        var changed = false
        for (name in url.queryParameterNames) {
            val value = url.queryParameter(name)
            val number = value?.toIntOrNull() ?: continue
            // A filter that every page has
            if (old.queryParameter(name) == value) continue
            val target =
                when {
                    pageKey.matches(name) && number == 2 -> page
                    pageKey.matches(name) && number == 1 -> page - 1
                    offsetKey.matches(name) && number > 2 -> number * (page - 1)
                    else -> continue
                }
            builder.setQueryParameter(name, target.toString())
            changed = true
        }
        if (changed) return second.copy(url = builder.build().toString())

        val path = url.encodedPath
        val matches = pathNumber.findAll(path).toList()
        if (matches.size <= pathNumber.findAll(old.encodedPath).count()) return null
        val place = matches.last().range
        val target = path.replaceRange(place, page.toString())
        return second.copy(url = url.newBuilder().encodedPath(target).build().toString())
    }
}

/** Links to the second pages, kept so that a list does not have to be opened from its beginning. */
class PageRoutes(private val file: File?) {
    private val routes by lazy {
        val saved = BoundedMap<String, String>(ROUTE_LIMIT)
        try {
            val json = file?.takeIf { it.exists() }?.let { JSONObject(it.readText()) }
            for (key in json?.keys() ?: emptyList<String>().iterator()) {
                saved[key] = json!!.getString(key)
            }
        } catch (_: Exception) {
            // It is only a shortcut
        }
        saved
    }

    @Synchronized
    fun get(list: String, origin: String): PageRequest? =
        routes[list]
            ?.takeIf { it.toHttpUrlOrNull()?.host == origin.toHttpUrlOrNull()?.host }
            ?.let { PageRequest(it) }

    @Synchronized
    fun set(list: String, next: PageRequest?) {
        val url = next?.takeIf { it.data == null && it.headers.isEmpty() }?.url
        val old = if (url == null) routes.remove(list) else routes.put(list, url)
        if (old == url || file == null) return
        try {
            val target = File(file.path + ".tmp")
            target.writeText(JSONObject(routes.toMap()).toString())
            target.renameTo(file)
        } catch (_: Exception) {
            // Asked for again the next time
        }
    }

    private companion object {
        const val ROUTE_LIMIT = 200
    }
}
