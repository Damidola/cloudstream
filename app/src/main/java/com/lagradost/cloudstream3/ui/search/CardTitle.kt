package com.lagradost.cloudstream3.ui.search

import android.text.Layout
import android.text.TextUtils
import android.util.LruCache
import android.widget.TextView
import org.jsoup.parser.Parser
import java.util.Locale

private const val MAX_WORDS = 5
private val word = Regex("[\\p{L}\\p{N}]+(['’&-][\\p{L}\\p{N}]+)*")
private val noSpace = Regex("([,;|/])(?=[\\p{L}\\p{N}])")

/** Every card asks for it several times, also while something is scrolled */
private val titles = LruCache<String, String>(2_000)

/** Only the beginning of a long title, the page of the video has all of it */
fun cardTitle(name: String): String =
    titles[name] ?: shorten(name).also { titles.put(name, it) }

fun cardTitle(card: com.lagradost.cloudstream3.SearchResponse): String {
    val cleaner = com.lagradost.cloudstream3.utils.HtmlTextCleaner
    val name = if (cleaner.isMissingTitle(card.name))
        com.lagradost.cloudstream3.ui.history.HistoryTitles.of(card) else card.name
    return cardTitle(name)
}

/** The whole title, for a card that has the room to show it */
internal fun fullCardTitle(card: com.lagradost.cloudstream3.SearchResponse): String {
    val cleaner = com.lagradost.cloudstream3.utils.HtmlTextCleaner
    val name = if (cleaner.isMissingTitle(card.name))
        com.lagradost.cloudstream3.ui.history.HistoryTitles.of(card) else card.name
    return cleaner.title(name, defaultTitle()).replace('_', ' ')
        .replace(noSpace, "$1 ").trim()
}

internal fun defaultTitle(): String =
    com.lagradost.cloudstream3.CloudStreamApp.context
        ?.getString(com.lagradost.cloudstream3.R.string.untitled_video) ?: "Video"

private fun shorten(name: String): String {
    // Some sites have a list of tags without any space as the title
    val title = com.lagradost.cloudstream3.utils.HtmlTextCleaner.title(
        name, defaultTitle()
    ).replace('_', ' ').replace(noSpace, "$1 ").trim()
    val last = word.findAll(title).take(MAX_WORDS + 1).toList()
    if (last.size <= MAX_WORDS) return title
    return title.substring(0, last[MAX_WORDS - 1].range.last + 1) + "…"
}

private val LOCALE_UK: Locale = Locale.forLanguageTag("uk")
private val LOCALE_RU: Locale = Locale.forLanguageTag("ru")

/** The language decides where a word may be divided */
fun titleLocale(title: String): Locale {
    var hasCyrillic = false
    for (i in 0 until title.length) {
        val c = title[i]
        if (c == 'і' || c == 'ї' || c == 'є' || c == 'ґ' || c == 'І' || c == 'Ї' || c == 'Є' || c == 'Ґ') {
            return LOCALE_UK
        }
        if (c in '\u0400'..'\u04FF') hasCyrillic = true
    }
    return if (hasCyrillic) LOCALE_RU else Locale.US
}

/** Card titles wrap between whole words, without adding hyphens */
fun TextView.setTitle(title: String, alreadyClean: Boolean = false) {
    val clean = if (alreadyClean) title
    else com.lagradost.cloudstream3.utils.HtmlTextCleaner.title(title, defaultTitle())
    if (hyphenationFrequency != Layout.HYPHENATION_FREQUENCY_NONE) {
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    }
    if (breakStrategy != Layout.BREAK_STRATEGY_HIGH_QUALITY) {
        breakStrategy = Layout.BREAK_STRATEGY_HIGH_QUALITY
    }
    val locale = titleLocale(clean)
    if (textLocale != locale) textLocale = locale
    // To measure it again is most of the work of a card
    if (!TextUtils.equals(text, clean)) text = clean
}
