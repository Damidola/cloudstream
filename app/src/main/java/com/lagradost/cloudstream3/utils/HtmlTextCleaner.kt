package com.lagradost.cloudstream3.utils

object HtmlTextCleaner {
    private const val NAMES = "a|abbr|article|audio|b|big|blockquote|br|center|code|del|div|em|font|footer|h[1-6]|header|hr|i|iframe|img|ins|label|li|mark|ol|p|pre|s|script|section|small|source|span|strike|strong|style|sub|sup|table|tbody|td|th|tr|u|ul|video"
    private val entity = Regex("""&(?:#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]+);""")
    private val tag = Regex("""<!--[\s\S]*?-->|</?(?:$NAMES)(?:\s+[^<>]*?)?\s*/?>""", RegexOption.IGNORE_CASE)
    private val broken = Regex(
        """(?:/?\s*\b(?:font|span|div)|(?:font|span|div)\s+(?:style|class|color)\s*=[^<>]*)\s*>|</?(?:font|span|div)\s+(?:style|class|color)\s*=[^<>]*$""",
        RegexOption.IGNORE_CASE
    )
    private val spaces = Regex("""\s+""")

    /** Removes only HTML, also when it was encoded more than once. Normal text stays as it is. */
    fun clean(input: String): String {
        if ('<' !in input && '>' !in input && '&' !in input) return input
        var current = input
        var removed = false
        for (i in 0 until 4) {
            var next = current
            if ('&' in next) {
                next = entity.replace(next) {
                    runCatching { org.jsoup.parser.Parser.unescapeEntities(it.value, false) }
                        .getOrDefault(it.value)
                }
            }
            if ('<' in next) {
                val before = next
                next = tag.replace(next) { m ->
                    val name = m.value.removePrefix("<").removePrefix("/").takeWhile { it.isLetterOrDigit() }.lowercase()
                    if (name in setOf("br", "div", "p", "li", "tr", "hr")) " " else ""
                }
                if (next != before) removed = true
            }
            if ('>' in next || '<' in next) {
                val before = next
                next = broken.replace(next, " ")
                if (next != before) removed = true
            }
            if (next == current) break
            current = next
        }
        return if (removed) current.replace(spaces, " ").trim() else current
    }

    fun meaningful(text: String): Boolean = text.any { it.isLetterOrDigit() }

    fun isJunkTitle(input: String): Boolean = !meaningful(clean(input))

    /** "null", "undefined" and blank are not titles, but a video with such a name is still a video */
    fun isMissingTitle(input: String?): Boolean {
        if (input == null) return true
        val text = clean(input).trim()
        if (!meaningful(text)) return true
        return text.lowercase() in setOf("null", "undefined", "none", "nil")
    }

    fun title(input: String, fallback: String = "Video"): String {
        val cleaned = clean(input)
        return if (!isMissingTitle(cleaned)) cleaned else fallback
    }

    fun fallback(url: String, site: String): String {
        val slug = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        val decoded = runCatching { java.net.URLDecoder.decode(slug, "UTF-8") }.getOrDefault(slug)
        val words = clean(decoded).replace('_', ' ').replace('-', ' ').trim()
        val lower = words.lowercase()
        if ("font" in lower || "vertical align" in lower || "inherit" in lower) return site
        if (words.count { it.isLetter() } >= 3 && ' ' in words)
            return words.replaceFirstChar { it.uppercase() }
        return site
    }
}
