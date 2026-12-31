package com.cloudextensions.russian

/** Apply the same category rules to titles and individual tags. */
object ContentPolicy {
    @Volatile var enabled = true

    /** If the page of a video is opened before it is listed */
    @Volatile var checksVideos = true
    val blockedWords =
        listOf(
            "cuckolding",
            "куколдство",
            "куколдинг",
            "куколдский",
            "транс",
            "трансы",
            "cuckold",
            "cuckolds",
            "куколд",
            "куколды",
            "куколда",
            "куколдом",
            "trans",
            "пеггинг",
            "пегинг",
            "gay",
            "gays",
            "gaysex",
            "gay sex",
            "homosexual",
            "homosexuals",
            "homosexuality",
            "male on male",
            "man on man",
            "male male",
            "male butt",
            "male butts",
            "faggot",
            "faggots",
            "m/m",
            "transgender",
            "transgenders",
            "transsexual",
            "transsexuals",
            "shemale",
            "shemales",
            "ladyboy",
            "ladyboys",
            "lady boy",
            "futanari",
            "anime",
            "animation",
            "hebntai",
            "hentai",
            "ai generated",
            "ai",
            "asmr",
            "асмр",
            "3d",
            "3dporn",
            "3d animated",
            "3danimated",
            "black man",
            "bbc",
            "pregnant",
            "granny",
            "grandmother",
            "grandmothers",
            "grand mother",
            "grand mothers",
            "scat",
            "furry",
            "femboy",
            "femboys",
            "sissy",
            "sissies",
            "female domination",
            "dominatrix",
            "pegging",
            "pegged",
            "strapon",
            "strap-on",
            "tranny",
            "trannies",
            "tgirl",
            "tgirls",
            "t-girl",
            "transvestite",
            "transvestites",
            "twink",
            "twinks",
            "gayporn",
            "gay porn",
            "ballbasting",
            "ball basting",
            "ballbusting",
            "ball busting",
            "ballbuster",
            "ballbusters",
            "ball buster",
            "ball busters",
            "гей",
            "геи",
            "геев",
            "геями",
            "гейский",
            "гейское",
            "гейские",
            "гомосексуал",
            "гомосексуалы",
            "гомосексуальный",
            "гомосексуальное",
            "гомосексуальность",
            "трансгендер",
            "трансгендеры",
            "трансгендерный",
            "транссексуал",
            "транссексуалы",
            "транссексуальный",
            "шимейл",
            "шимейлы",
            "ледибой",
            "ледибои",
            "футанари",
            "фембой",
            "фембои",
            "сисси",
            "фем дом",
            "женское доминирование",
            "домина",
            "доминатрикс",
        )
    private val allowed =
        Regex(
            "(?iu)(?<![\\p{L}\\p{N}])(?:lesbians?|girls|лесби|лесбиян(?:ка|ки|ок|ке|ку|кой|кам|" +
                "ками|ках|ский|ская|ское|ские)?|девуш(?:ки|ек|кам|ками|ках)|дівчат(?:а|ам|ами|" +
                "ах)?)(?![\\p{L}\\p{N}])"
        )
    private val blockedTags =
        listOf(
            "pee",
            "drain",
            "farting",
            "толстушки",
            "urethra",
            "eat poop",
            "high heels",
            "pierced cock",
        )
    private val cyrillic = Regex("[А-Яа-яЁё]")

    /** English words are only for English sites and Russian ones for Russian sites */
    enum class Words {
        ALL,
        ENGLISH,
        RUSSIAN,
    }

    /** Written the same in both languages */
    private val sameWords = setOf("3d")

    private fun Words.has(word: String) =
        this == Words.ALL ||
            word in sameWords ||
            (this == Words.RUSSIAN) == cyrillic.containsMatchIn(word)

    /** Nothing makes up for these, unlike for all others. Only for the tags of Russian sites. */
    private val bannedTags =
        linkedMapOf(
            "большой член" to """больш\p{L}*(?:[\s_-]+\p{L}+)?[\s_-]+член\p{L}*""",
            "парни (соло)" to
                """(?:пар(?:ни|ней|ень|ня)[\s_(-]+соло|соло[\s_(-]+пар(?:ни|ней|ень|ня))""",
        )

    /** What the user has changed: words that are allowed again and new ones. Those that are allowed
     * here can also be words of all sites. */
    data class Changes(
        val allowed: Set<String> = emptySet(),
        val added: Set<String> = emptySet(),
        val allowedHere: Set<String> = emptySet(),
        val addedHere: Set<String> = emptySet(),
    )

    private class Rules(val words: Words, val changes: Changes) {
        private val allowed = changes.allowed + changes.allowedHere

        private fun List<String>.left() = filter { words.has(it) && it !in allowed }

        val blocked = pattern(blockedWords.left())
        val blockedTag = pattern(blockedTags.left())
        val blockedDescription = pattern(listOf("hentai").left())
        val bannedTag =
            bannedTags
                .takeIf { words == Words.RUSSIAN }
                ?.filterKeys { it !in allowed }
                ?.values
                ?.takeIf { it.isNotEmpty() }
                ?.let { Regex("""(?iu)(?<![\p{L}\p{N}])(?:${it.joinToString("|")})""") }

        /** The beginning of a word is enough for those of the user, as in the app */
        val added =
            (changes.added.filter { words.has(it) && it !in changes.allowedHere } +
                    changes.addedHere)
                .takeIf { it.isNotEmpty() }
                ?.joinToString("|", transform = Regex::escape)
                ?.let { Regex("""(?iu)(?<![\p{L}\p{N}])(?:$it)""") }

        /** Null without any words, an empty pattern would be in every text */
        private fun pattern(words: List<String>): Regex? {
            if (words.isEmpty()) return null
            val text =
                words.joinToString("|") { word ->
                    word.split(' ').joinToString("[\\s_-]+", transform = Regex::escape)
                }
            return Regex("""(?iu)(?<![\p{L}\p{N}])(?:$text)(?![\p{L}\p{N}])""")
        }
    }

    @Volatile private var rules = Rules(Words.ALL, Changes())

    fun use(words: Words) {
        rules = Rules(words, rules.changes)
    }

    /** @return If something is different now */
    fun use(changes: Changes): Boolean {
        val old = rules
        if (old.changes == changes) return false
        rules = Rules(old.words, changes)
        return true
    }

    /** The words that all sites with these [words] have */
    fun commonWords(words: Words = rules.words): List<String> =
        (blockedWords + blockedTags + bannedTags.keys.filter { words == Words.RUSSIAN })
            .filter { words.has(it) }
            .distinct()

    /** Common words that only count for tags, and the words of this site that only count for tags */
    fun tagOnlyWords(): List<String> = blockedTags

    fun siteTagWords(source: String?): List<String> = wordsOf(source)

    /** The words that only this site has */
    fun wordsOf(source: String?): List<String> =
        strictSiteTags[source].orEmpty().toList() +
            listOfNotNull(siteTags[source], WANKING.takeIf { source == "BDSMStreak" })

    /** @param titles The language the site shows its titles in, blank if it is the same */
    fun wordsFor(site: String, titles: String): Words =
        when {
            site == "ru" -> Words.RUSSIAN
            titles == "ru" -> Words.ALL
            else -> Words.ENGLISH
        }

    private fun Regex?.isIn(text: String) = this != null && containsMatchIn(text)

    private const val WANKING = "wanking"
    private val wanking = Regex("""(?iu)(?<![\p{L}\p{N}])$WANKING(?![\p{L}\p{N}])""")
    private val siteTags = mapOf("EPorner" to "pornstar")
    private val strictSiteTags =
        mapOf(
            "BDSMStreak" to setOf("cbt", "femdom", "cbtfemdom"),
            "BDSMX" to setOf("femdom"),
            "BoundHub" to setOf("gags"),
            "HurtSex" to setOf("fat"),
            "SickR" to setOf("prolapse"),
            "ThisVid" to setOf("male"),
            "Strip2" to setOf("дрока члена", "дрочка члена"),
        )

    /** The words of all sites do not count here */
    fun hasCommonWords(source: String?): Boolean = source != "NoodleMagazine"

    fun enabledFor(source: String?): Boolean = enabled && hasCommonWords(source)

    /** Every source has these, even one without any other rules */
    private fun isBanned(tags: List<String>) = enabled && tags.any { rules.bannedTag.isIn(it) }

    /** A category without any video that is allowed is left out as well */
    fun acceptsSection(name: String, source: String? = null) =
        !isBanned(listOf(name)) && accepts(name, source = source)

    fun accepts(
        title: String,
        tags: List<String> = emptyList(),
        description: String? = null,
        source: String? = null,
    ): Boolean {
        if (isBanned(tags)) return false
        val rules = rules
        if (enabled && (rules.added.isIn(title) || tags.any { rules.added.isIn(it) })) return false
        if (!enabledFor(source)) return true
        val allowedHere = rules.changes.allowedHere
        if (
            source == "BDSMStreak" &&
                WANKING !in allowedHere &&
                (wanking.containsMatchIn(title) ||
                    tags.any(wanking::containsMatchIn) ||
                    wanking.containsMatchIn(description.orEmpty()))
        )
            return false
        val sourceTags = strictSiteTags[source].orEmpty() - allowedHere
        if (
            tags.any { Metadata.clean(it).trimStart('#').trim().lowercase() in sourceTags }
        ) {
            return false
        }
        val siteTag = siteTags[source]?.takeIf { it !in allowedHere }
        val fields = listOf(title) + tags
        return fields.any(allowed::containsMatchIn) ||
            (fields.none { rules.blocked.isIn(it) } &&
                tags.none {
                    rules.blockedTag.isIn(it) ||
                        Metadata.clean(it).equals(siteTag, ignoreCase = true)
                } &&
                !rules.blockedDescription.isIn(description.orEmpty()))
    }
}
