package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.PluginExtras

/** Some pages do not tell the title of their video, only the list they were found in does. The
 * plugins forget it when the app is closed, but the card is still on the homepage. */
object KnownTitles {
    private const val MAX_SIZE = 600

    private val titles = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) =
            size > MAX_SIZE
    }

    fun put(url: String, title: String) {
        if (isTitle(title)) synchronized(titles) { titles[url] = title }
    }

    /** Some pages have nothing but such a word if the site did not answer as expected */
    private val empty = setOf("none", "null", "error", "undefined", "no title", "untitled")

    fun isTitle(text: String?) = !text.isNullOrBlank() && text.trim().lowercase() !in empty

    /** The best name that is known for this video, [name] if there is no better one */
    fun nameOf(url: String, name: String, vararg others: String?): String =
        if (isTitle(name)) name else others.firstOrNull { isTitle(it) }
            ?: synchronized(titles) { titles[url] } ?: name

    /** Has to be called before the page is loaded */
    fun tell(api: MainAPI, url: String) {
        val title = synchronized(titles) { titles[url] } ?: return
        PluginExtras.rememberTitle(api, url, title)
    }
}
