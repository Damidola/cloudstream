package com.cloudextensions.shorts

import com.cloudextensions.russian.ContentPolicy

/** Shared by the shorts plugins. CloudStream+ finds them by [isShortsSource] and tells them the
 * genres that were picked for them, see PluginExtras in the app. */
abstract class ShortsProvider : com.lagradost.cloudstream3.MainAPI() {
    @Suppress("unused")
    fun isShortsSource(): Boolean = true

    /** "slug|Name" of every genre that can be picked, the default one first */
    @Suppress("unused")
    abstract fun shortsGenres(): Array<String>

    @Volatile
    protected var genres: List<String> = emptyList()

    /** Called by the app before the feed asks for videos, comma separated slugs */
    @Suppress("unused")
    fun useShortsGenres(value: String) {
        genres = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    protected fun genreList(): List<Pair<String, String>> =
        shortsGenres().map { it.substringBefore('|') to it.substringAfter('|') }

    /** The regular plugin of the same site, whose own stop words this one takes */
    private fun regularSource(): String? =
        when (runCatching { java.net.URI(mainUrl).host.orEmpty().removePrefix("www.") }.getOrDefault("")) {
            "eporner.com" -> "EPorner"
            "tubebdsm.com" -> "TubeBDSM"
            "xnxx.com" -> "Xnxx"
            "xhamster.com" -> "XHamster"
            else -> null
        }

    /** The same default stop words as the regular plugins: those of all sites and those of this site.
     * The app applies them, so that it can turn them on and off at once. */
    @Suppress("unused")
    fun stopWords(): List<List<String>> {
        val source = regularSource()
        // These sites show Russian and English titles in their regular plugins
        val words =
            when {
                source == "TubeBDSM" || source == "Xnxx" -> ContentPolicy.Words.ALL
                else -> ContentPolicy.wordsFor(lang, "")
            }
        return listOf(ContentPolicy.commonWords(words), ContentPolicy.wordsOf(source))
    }

    /** Which of the default words only count for tags: "word" or "=word" for a tag that is exactly that */
    @Suppress("unused")
    fun shortsTagStopWords(): Array<String> {
        val source = regularSource()
        val site = ContentPolicy.siteTagWords(source)
        return (ContentPolicy.tagOnlyWords() + site.map { if (source == "EPorner") "=" + it else it })
            .toTypedArray()
    }

    protected class ShortsInfo(
        val tags: List<String> = emptyList(),
        val description: String? = null,
        val author: String? = null,
        /** The same for the same video, even if it was posted again under another id or title */
        val media: String? = null,
    )

    private val shortsInfos = object : LinkedHashMap<String, ShortsInfo>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ShortsInfo>?): Boolean =
            size > 600
    }

    protected fun cleanShortsTags(tags: List<String>): List<String> =
        UniqueShortsTags.clean(tags.map { ShortsHtmlText.clean(it) }.filter { ShortsHtmlText.meaningful(it) })

    private object UniqueShortsTags {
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
                if (tag.isEmpty() || tag == "null") continue
                val normalized = java.text.Normalizer.normalize(tag, java.text.Normalizer.Form.NFKC).lowercase()
                val key = normalized.filterNot {
                    it.isWhitespace() || Character.isSpaceChar(it) || it == '_' ||
                        it == '-' || it in '\u2010'..'\u2015' || it == '\u2212'
                }.ifEmpty { normalized }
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

        private fun score(tag: String): Int = when {
            ' ' in tag -> 3
            '-' in tag || '_' in tag -> 1
            else -> 0
        }
    }

    protected fun shortsText(value: String?): String? =
        value?.let { runCatching { org.jsoup.parser.Parser.unescapeEntities(it, false) }.getOrDefault(it) }
            ?.replace(Regex("<[^>]+>"), " ")
            ?.split(Regex("\\s+"))?.joinToString(" ")?.trim()
            ?.takeIf { it.isNotEmpty() && it != "null" }

    protected fun jsonText(json: org.json.JSONObject?, key: String): String? =
        (json?.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }

    protected fun jsonNames(value: Any?): List<String> = when (value) {
        is org.json.JSONArray -> (0 until value.length()).flatMap { jsonNames(value.opt(it)) }
        is org.json.JSONObject -> {
            val own = listOf("name", "title", "username", "hashtag").firstNotNullOfOrNull { jsonText(value, it) }
            if (own != null) listOf(own) else value.keys().asSequence().flatMap { key ->
                val child = value.optJSONObject(key)
                if (child != null) jsonNames(child).asSequence() else emptySequence()
            }.toList()
        }
        is String -> value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        else -> emptyList()
    }

    /** Every field in which a site can list the tags, categories and keywords of a video */
    protected fun shortsJsonTags(json: org.json.JSONObject?): List<String> {
        if (json == null) return emptyList()
        val out = ArrayList<String>()
        fun collect(value: Any?) {
            when (value) {
                is org.json.JSONArray -> for (i in 0 until value.length()) collect(value.opt(i))
                is org.json.JSONObject -> {
                    val own = listOf("name", "title", "hashtag", "tag", "label", "slug", "nameEn")
                        .firstNotNullOfOrNull { jsonText(value, it) }
                    if (own != null) out += own
                    else for (key in value.keys()) {
                        val child = value.optJSONObject(key) ?: value.opt(key) as? String
                        if (child != null) collect(child)
                    }
                }
                is String -> out += value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            }
        }
        for (key in listOf("tags", "categories", "category", "keywords", "hashtags", "genres", "genre", "pornstars", "search_terms")) {
            val value = json.opt(key)
            if (key == "hashtags" && value is String) {
                out += shortsHashtags(value).ifEmpty { value.split(',').map { it.trim() } }
            } else collect(value)
        }
        out += shortsHashtags(jsonText(json, "description"))
        return cleanShortsTags(out)
    }

    protected fun rememberShortsInfo(
        url: String,
        tags: List<String> = emptyList(),
        description: String? = null,
        author: String? = null,
        media: String? = null,
    ) {
        val info = ShortsInfo(cleanShortsTags(tags), shortsText(description), shortsText(author), media?.ifBlank { null })
        if (info.tags.isEmpty() && info.description == null && info.author == null && info.media == null) return
        synchronized(shortsInfos) {
            val old = shortsInfos[url]
            shortsInfos[url] = ShortsInfo(
                cleanShortsTags(old?.tags.orEmpty() + info.tags),
                info.description ?: old?.description,
                info.author ?: old?.author,
                info.media ?: old?.media,
            )
        }
    }

    protected fun knownShortsInfo(url: String): ShortsInfo? = synchronized(shortsInfos) { shortsInfos[url] }

    /** Information that the listing already had, for CloudStream+ */
    @Suppress("unused")
    fun shortsInfo(url: String): String? {
        val info = knownShortsInfo(url) ?: return null
        return org.json.JSONObject()
            .put("tags", org.json.JSONArray(info.tags))
            .put("description", info.description ?: "")
            .put("author", info.author ?: "")
            .put("media", info.media ?: "")
            .toString()
    }

    /** Puts the known information into the page of the video. Null if it shows something unsafe. */
    protected fun withShortsInfo(
        response: com.lagradost.cloudstream3.LoadResponse,
        url: String,
        tags: List<String> = emptyList(),
        description: String? = null,
        author: String? = null,
    ): com.lagradost.cloudstream3.LoadResponse? {
        val known = knownShortsInfo(url)
        val text = known?.description ?: shortsText(description) ?: response.plot
        val all = cleanShortsTags(
            known?.tags.orEmpty() + tags + response.tags.orEmpty() +
                shortsHashtags(text) + shortsHashtags(shortsText(description))
        )
        val creator = shortsText(author) ?: known?.author
        if (isUnsafe(*all.toTypedArray()) ||
            isUnsafe(*(known?.tags.orEmpty() + tags + response.tags.orEmpty()).toTypedArray()) ||
            isUnsafe(text)) return null
        response.tags = all.takeIf { it.isNotEmpty() }
        response.plot = text
        rememberShortsInfo(url, all, text, creator)
        creator?.let {
            if (response.actors.isNullOrEmpty())
                response.actors = listOf(
                    com.lagradost.cloudstream3.ActorData(com.lagradost.cloudstream3.Actor(it))
                )
        }
        return response
    }

    /** Structured data of a video page that was already downloaded */
    protected fun htmlShortsInfo(document: org.jsoup.nodes.Document): ShortsInfo {
        val found = ArrayList<ShortsInfo>()
        fun visit(value: Any?) {
            when (value) {
                is org.json.JSONArray -> for (i in 0 until value.length()) visit(value.opt(i))
                is org.json.JSONObject -> {
                    if (value.optString("@type") == "VideoObject") {
                        found += ShortsInfo(
                            cleanShortsTags(
                                    jsonNames(value.opt("keywords")) + jsonNames(value.opt("genre")) +
                                        jsonNames(value.opt("about"))
                                ),
                            shortsText(jsonText(value, "description")),
                            shortsText(
                                (jsonNames(value.opt("author")) + jsonNames(value.opt("creator"))).firstOrNull()
                            ),
                        )
                    }
                    value.opt("@graph")?.let { visit(it) }
                }
            }
        }
        for (script in document.select("script[type=application/ld+json]")) {
            runCatching { visit(org.json.JSONTokener(script.data()).nextValue()) }
        }
        return ShortsInfo(
            cleanShortsTags(found.flatMap { it.tags }),
            found.firstNotNullOfOrNull { it.description },
            found.firstNotNullOfOrNull { it.author },
        )
    }

    protected fun shortsHashtags(text: String?): List<String> =
        Regex("#([\\p{L}\\p{N}_]+)").findAll(text.orEmpty()).map { it.groupValues[1] }.toList()

    /** The picked genres, or the first one */
    protected fun picked(): List<String> {
        val known = genreList().map { it.first }
        return genres.filter { it in known }.ifEmpty { listOf(known.first()) }
    }

    /** Content that points to minors or to leaked, hidden or secret camera material is never shown */
    protected fun isUnsafe(vararg texts: String?): Boolean {
        val text = texts.filterNotNull().joinToString(" ")
        return UNSAFE.containsMatchIn(text)
    }

    /** Posts that advertise something else: "link in profile", Telegram leak channels and the like */
    protected fun isSpam(vararg texts: String?): Boolean {
        val text = texts.filterNotNull().joinToString(" ")
        return SPAM.containsMatchIn(text)
    }

    companion object {
        private val SPAM = Regex(
            "(?iu)link\\s*(?:is\\s*)?in\\s*(?:my\\s*)?(?:profile|bio)|ссылка\\s*в\\s*(?:профиле|шапке)|" +
                "(?:website|site)\\s*in\\s*(?:my\\s*)?(?:profile|bio)|(?:come|go)\\s*to\\s*my\\s*profile|check\\s*(?:my\\s*)?(?:website|profile|bio)|" +
                "t\\.me/|telegram|телеграм|onlyfans\\s*leak|sliv|слив"
        )

        private val UNSAFE = Regex(
            "(?iu)(?<![\\p{L}\\p{N}])(?:teen|teens|teenager|schoolgirl|schoolgirls|school girl|" +
                "underage|under age|preteen|lolita|lolicon|jailbait|child|children|kids?|minor|" +
                "школьниц\\p{L}*|малолет\\p{L}*|несовершен\\p{L}*|подрост\\p{L}*|" +
                "leak|leaked|leaks|слив\\p{L}*|hidden cam\\p{L}*|hidden camera|spycam|spy cam|" +
                "upskirt|downblouse|voyeur\\p{L}*|скрыт\\p{L}*\\s+камер\\p{L}*|подгляд\\p{L}*)" +
                "(?![\\p{L}\\p{N}])"
        )
    }
}

object ShortsHtmlText {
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

    fun title(input: String, fallback: String = "Video"): String {
        val cleaned = clean(input)
        return if (meaningful(cleaned)) cleaned else fallback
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
