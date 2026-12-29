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

/** Decodes HTML5 named and numeric entities (including Cyrillic like &Scy; &yucy; &softcy;),
 * handling double-encoded values as well. */
fun decodeTitle(name: String): String {
    if ('&' !in name) return name
    var current = name
    repeat(2) {
        val next = Parser.unescapeEntities(current, false)
        if (next == current) return current
        current = next
        if ('&' !in current) return current
    }
    return current
}

private fun shorten(name: String): String {
    // Some sites have a list of tags without any space as the title
    val title = decodeTitle(name).replace('_', ' ').replace(noSpace, "$1 ").trim()
    val last = word.findAll(title).take(MAX_WORDS + 1).toList()
    if (last.size <= MAX_WORDS) return title
    return title.substring(0, last[MAX_WORDS - 1].range.last + 1) + "…"
}

/** The language decides where a word may be divided */
fun titleLocale(title: String): Locale = when {
    title.any { it in "іїєґІЇЄҐ" } -> Locale.forLanguageTag("uk")
    title.any { it in '\u0400'..'\u04FF' } -> Locale.forLanguageTag("ru")
    else -> Locale.US
}

/** Long words continue on the next line with a hyphen, not with a single letter */
fun TextView.setTitle(title: String) {
    val clean = decodeTitle(title)
    hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_FULL
    breakStrategy = Layout.BREAK_STRATEGY_HIGH_QUALITY
    val locale = titleLocale(clean)
    if (textLocale != locale) textLocale = locale
    // To measure it again is most of the work of a card
    if (!TextUtils.equals(text, clean)) text = clean
}
