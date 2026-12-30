package com.lagradost.cloudstream3.ui.history

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.HtmlTextCleaner

object HistoryTitles {
    fun of(card: SearchResponse): String = of(card.name, card.url, card.apiName)

    fun of(name: String, url: String, apiName: String): String {
        val cleaned = HtmlTextCleaner.clean(name).trim()
        if (!HtmlTextCleaner.isMissingTitle(cleaned)) return cleaned
        val info = PluginExtras.shortsInfo(apiName, url)
        val author = info?.author?.trim()?.takeIf { !HtmlTextCleaner.isMissingTitle(it) }
        if (author != null) return author
        val tags = info?.tags.orEmpty()
            .map { HtmlTextCleaner.clean(it).trim() }
            .filter { !HtmlTextCleaner.isMissingTitle(it) }
            .distinct()
            .take(3)
        if (tags.isNotEmpty()) return tags.joinToString(", ")
        val fallback = HtmlTextCleaner.fallback(url, siteTitle(apiName))
        return if (HtmlTextCleaner.isMissingTitle(fallback)) siteTitle(apiName) else fallback
    }
}
