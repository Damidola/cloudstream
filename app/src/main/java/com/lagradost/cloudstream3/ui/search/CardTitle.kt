package com.lagradost.cloudstream3.ui.search

private const val MAX_WORDS = 5
private val spaces = Regex("\\s+")

/** Only the beginning of a long title, the page of the video has all of it */
fun cardTitle(name: String): String {
    val words = name.trim().split(spaces)
    if (words.size <= MAX_WORDS) return name
    return words.take(MAX_WORDS).joinToString(" ").trimEnd(' ', ',', '.', ':', ';', '-', '–', '—', '|') + "…"
}
