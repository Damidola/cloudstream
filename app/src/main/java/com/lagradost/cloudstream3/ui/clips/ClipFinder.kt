package com.lagradost.cloudstream3.ui.clips

/** Many sites have a short clip of each video that their own page plays on a touch. Plugins do not
 * know about it, but it is in the same page that they read the results from. */
object ClipFinder {
    /** @param keys What the video can be found with, see [pageKey] and [posterKey] */
    data class Found(val keys: List<String>, val url: String)

    private val clip = Regex(
        """\s(data-[\w:-]+)\s*=\s*(["'])([^"'<>\s]+?\.(mp4|webm|gif|webp)(?:[?#/][^"'<>\s]*)?)\2""",
        RegexOption.IGNORE_CASE
    )
    private val href = Regex("""\shref\s*=\s*["']([^"'<>\s]+)["']""", RegexOption.IGNORE_CASE)
    private val poster = Regex(
        """\s(?:src|data-[\w-]+)\s*=\s*["']([^"'<>\s]+?\.(?:jpe?g|png|webp|avif)(?:[?#/][^"'<>\s]*)?)["']""",
        RegexOption.IGNORE_CASE
    )

    /** These are also used for normal pictures */
    private val pictureTypes = setOf("gif", "webp")
    private val clipNames = listOf("preview", "gif", "anim", "video", "webm", "trailer")

    /** The largest distance between a clip and its link */
    private const val MAX_DISTANCE = 3000

    fun find(html: String, pageUrl: String): List<Found> {
        val out = ArrayList<Found>()
        for (match in clip.findAll(html)) {
            val name = match.groupValues[1].lowercase()
            if (match.groupValues[4].lowercase() in pictureTypes &&
                clipNames.none { it in name }
            ) continue

            val tagStart = html.lastIndexOf('<', match.range.first)
            val tagEnd = html.indexOf('>', match.range.last)
            if (tagStart < 0 || tagEnd < 0) continue

            // The link is either the tag itself, around it or the next one
            val before = html.lastIndexOf("<a ", tagStart, ignoreCase = true)
            val isInside = before >= 0 && tagStart - before < MAX_DISTANCE &&
                    html.lastIndexOf("</a", tagStart, ignoreCase = true) < before
            val linkStart = if (isInside) before
            else html.indexOf("<a ", tagEnd, ignoreCase = true)
                .takeIf { it in 0..(tagEnd + MAX_DISTANCE) } ?: continue
            val linkTagEnd = html.indexOf('>', linkStart).takeIf { it > 0 } ?: continue
            val link = href.find(html.substring(linkStart, linkTagEnd))?.groupValues?.get(1)

            val start = minOf(linkStart, tagStart)
            val end = html.indexOf("</a", maxOf(linkTagEnd, tagEnd), ignoreCase = true)
                .takeIf { it in 0..(start + 2 * MAX_DISTANCE) } ?: linkTagEnd
            val posters = poster.findAll(html.substring(start, maxOf(end, tagEnd)))
                .map { posterKey(it.groupValues[1], pageUrl) }

            val keys = (listOf(link?.let { pageKey(it, pageUrl) }) + posters)
                .filterNotNull().distinct()
            if (keys.isNotEmpty()) out += Found(keys, absolute(match.groupValues[3], pageUrl))
        }
        return out
    }

    private fun absolute(url: String, pageUrl: String): String {
        val clean = url.replace("&amp;", "&")
        if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
        if (clean.startsWith("//")) return "https:$clean"
        val scheme = pageUrl.substringBefore("://", "https")
        val host = pageUrl.substringAfter("://").substringBefore('/')
        return "$scheme://$host/${clean.trimStart('/')}"
    }

    /** Without the subdomain, as plugins often use another one than the site */
    private fun key(url: String): String? {
        if (!url.startsWith("http")) return null
        val rest = url.substringAfter("://").substringBefore('#')
        val host = rest.substringBefore('/').substringBefore(':')
            .split('.').takeLast(2).joinToString(".").lowercase()
        val path = rest.substringAfter('/', "").trimEnd('/')
        return if (path.isEmpty()) null else "$host/$path"
    }

    fun pageKey(url: String, pageUrl: String = ""): String? =
        if (url.startsWith("#") || url.startsWith("javascript", ignoreCase = true)) null
        else key(absolute(url, pageUrl))

    fun posterKey(url: String, pageUrl: String = ""): String? =
        key(absolute(url, pageUrl).substringBefore('?'))

    private val screenshot =
        Regex("""^(.*videos_screenshots/.*/)(\d{1,2})(\.(?:jpe?g|webp|png))((?:[?/].*)?)$""")
    private val numbered = Regex("""^(.*[0-9a-f]{16,}[^/]*\.)(\d{1,2})(\.jpe?g)((?:\?.*)?)$""")

    /** Sites without clips often have numbered pictures of different moments instead */
    fun framesOf(poster: String): List<String> {
        val match = screenshot.find(poster) ?: numbered.find(poster) ?: return emptyList()
        val (start, _, extension, end) = match.destructured
        val step = if ("videos_screenshots" in poster) 1 else 3
        return (0 until 10).map { "$start${1 + it * step}$extension$end" }
    }
}
