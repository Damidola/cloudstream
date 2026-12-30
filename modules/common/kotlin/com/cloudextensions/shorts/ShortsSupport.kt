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
