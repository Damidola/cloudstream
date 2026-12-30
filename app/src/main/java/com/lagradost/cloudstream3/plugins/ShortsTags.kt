package com.lagradost.cloudstream3.plugins

/** Every shorts tag once, also for plugins and saved videos from before this change */
object ShortsTags {
    fun clean(tags: List<String>): List<String> {
        val out = ArrayList<String>()
        val positions = HashMap<String, Int>()
        for (raw in tags) {
            var text = raw
            // Some sites encode the same character twice, e.g. &amp;amp;
            for (i in 0 until 3) {
                if ('&' !in text) break
                val decoded = runCatching {
                    org.jsoup.parser.Parser.unescapeEntities(text, false)
                }.getOrDefault(text)
                if (decoded == text) break
                text = decoded
            }
            text = com.lagradost.cloudstream3.utils.HtmlTextCleaner.clean(text)
            val clean = StringBuilder()
            var space = false
            for (c in text) {
                if (c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\u2060' || c == '\uFEFF') continue
                if (c.isWhitespace() || Character.isSpaceChar(c)) {
                    if (clean.isNotEmpty()) space = true
                } else {
                    if (space) clean.append(' ')
                    space = false
                    clean.append(c)
                }
            }
            val tag = clean.toString().trimStart('#', ' ').trim()
            if (tag.isEmpty() || tag == "null" ||
                tag.none { it.isLetterOrDigit() }) continue
            val key = normalizedKey(tag)
            val at = positions[key]
            if (at == null) {
                positions[key] = out.size
                out += tag
            } else if (score(tag) > score(out[at])) {
                // Keep the place of the first one, but prefer readable separated words
                out[at] = tag
            }
        }
        return out
    }

    fun key(raw: String): String {
        // Fast path for ordinary tags
        if ('&' !in raw && '<' !in raw && '>' !in raw) return normalizedKey(raw.trim().trimStart('#', ' ').trim())
        return clean(listOf(raw)).firstOrNull()?.let { normalizedKey(it) }.orEmpty()
    }

    private fun normalizedKey(tag: String): String {
        val normalized = java.text.Normalizer.normalize(tag, java.text.Normalizer.Form.NFKC).lowercase()
        val key = normalized.filterNot {
            it.isWhitespace() || Character.isSpaceChar(it) || it == '_' ||
                it == '-' || it in '\u2010'..'\u2015' || it == '\u2212'
        }.ifEmpty { normalized }
        return key
    }

    private fun score(tag: String): Int = when {
        ' ' in tag -> 3
        '-' in tag || '_' in tag -> 1
        else -> 0
    }
}
