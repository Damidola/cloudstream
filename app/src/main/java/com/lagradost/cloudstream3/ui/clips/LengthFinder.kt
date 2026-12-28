package com.lagradost.cloudstream3.ui.clips

import com.lagradost.cloudstream3.ui.search.SearchFilterEngine
import java.util.concurrent.ConcurrentHashMap

/** Most sites write the length on the picture of each video, but plugins do not pass it on. So it
 * is read from the same page, then the page of the video does not have to be opened for it. */
object LengthFinder {
    private const val MAX_DISTANCE = 3000
    private const val MAX_SIZE = 20_000
    private val clock = Regex(""">\s*(?:[^<>\d:]{1,8}\s)?(\d{1,3}:\d{2}(?::\d{2})?)\s*<""")
    private val href = Regex("""\shref\s*=\s*["']([^"'<>\s]+)["']""", RegexOption.IGNORE_CASE)
    private val tag = Regex(
        """<(/?)(?:div|li|article|section|span|p|figure|ul|td|tr|time|var|b|strong|em|i|small|h\d)\b""",
        RegexOption.IGNORE_CASE
    )

    private val known = ConcurrentHashMap<String, Int>()

    fun secondsOf(url: String): Int? = ClipFinder.pageKey(url)?.let { known[it] }

    fun read(html: String, pageUrl: String): Boolean {
        val found = find(html, pageUrl)
        if (known.size > MAX_SIZE) known.clear()
        known.putAll(found)
        return found.isNotEmpty()
    }

    /** How many elements that were open at the start of [html] are closed in it */
    private fun closed(html: String): Int {
        var depth = 0
        var lowest = 0
        for (match in tag.findAll(html)) {
            if (match.groupValues[1].isEmpty()) depth++ else depth--
            lowest = minOf(lowest, depth)
        }
        return -lowest
    }

    /** Page of the video to its length in seconds */
    fun find(html: String, pageUrl: String): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (match in clock.findAll(html)) {
            val seconds = SearchFilterEngine.parseClock(match.groupValues[1]) ?: continue
            if (seconds <= 0) continue
            val start = match.range.first
            val end = match.range.last

            fun keyAt(link: Int): String? {
                val linkEnd = html.indexOf('>', link).takeIf { it > 0 } ?: return null
                return href.find(html.substring(link, linkEnd))?.groupValues?.get(1)
                    ?.let { ClipFinder.pageKey(it, pageUrl) }
            }

            val before = html.lastIndexOf("<a ", start, ignoreCase = true)
                .takeIf { it >= 0 && start - it < MAX_DISTANCE }
            val beforeEnd = html.lastIndexOf("</a", start, ignoreCase = true)
            val key = if (before != null && beforeEnd < before) keyAt(before)
            else {
                val after = html.indexOf("<a ", end, ignoreCase = true)
                    .takeIf { it in 0..(end + MAX_DISTANCE) }
                // The link of the same video is closer in the page than that of another one
                val upBefore = if (before == null) Int.MAX_VALUE
                else closed(html.substring(beforeEnd + 4, start))
                val upAfter = if (after == null) Int.MAX_VALUE
                else closed(html.substring(end, after)) - 1
                (if (upBefore <= upAfter) before ?: after else after)?.let { keyAt(it) }
            }
            if (key != null) out.putIfAbsent(key, seconds)
        }
        return out
    }
}
