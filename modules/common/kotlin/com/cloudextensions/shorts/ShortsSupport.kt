package com.cloudextensions.shorts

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

    companion object {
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
