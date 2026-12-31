package com.cloudextensions.shorts

/** Anti-spam and safety filters shared by all Shorts plugins. */
internal object ShortsContentFilters {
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

    /** Posts that advertise something else: "link in profile", Telegram leak channels and the like */
    fun isSpam(text: String): Boolean = SPAM.containsMatchIn(text)

    /** Content that points to minors or to leaked, hidden or secret camera material is never shown */
    fun isUnsafe(text: String): Boolean = UNSAFE.containsMatchIn(text)

    fun isSpam(texts: Array<out String?>): Boolean =
        isSpam(texts.filterNotNull().joinToString(" "))

    fun isUnsafe(texts: Array<out String?>): Boolean =
        isUnsafe(texts.filterNotNull().joinToString(" "))
}
