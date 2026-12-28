package com.lagradost.cloudstream3.ui.search

private const val MAX_WORDS = 5
private val word = Regex("[\\p{L}\\p{N}]+(['’&-][\\p{L}\\p{N}]+)*")
private val noSpace = Regex("([,;|/])(?=[\\p{L}\\p{N}])")

/** Only the beginning of a long title, the page of the video has all of it */
fun cardTitle(name: String): String {
    // Some sites have a list of tags without any space as the title
    val title = name.replace('_', ' ').replace(noSpace, "$1 ").trim()
    val last = word.findAll(title).take(MAX_WORDS + 1).toList()
    if (last.size <= MAX_WORDS) return title
    return title.substring(0, last[MAX_WORDS - 1].range.last + 1) + "…"
}
