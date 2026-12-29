package com.cloudextensions.russian

/** Apply the same category rules to titles and individual tags. */
object ContentPolicy {
    @Volatile var enabled = true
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

    private class Rules(words: Words) {
        val blocked = pattern(blockedWords.filter { words.has(it) })
        val blockedTag = pattern(blockedTags.filter { words.has(it) })
        val blockedDescription = pattern(listOf("hentai").filter { words.has(it) })

        /** Nothing makes up for these, unlike for all others */
        val bannedTag =
            if (words != Words.RUSSIAN) null
            else
                Regex(
                    """(?iu)(?<![\p{L}\p{N}])больш\p{L}*(?:[\s_-]+\p{L}+)?[\s_-]+член\p{L}*"""
                )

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

    @Volatile private var rules = Rules(Words.ALL)

    fun use(words: Words) {
        rules = Rules(words)
    }

    /** @param titles The language the site shows its titles in, blank if it is the same */
    fun wordsFor(site: String, titles: String): Words =
        when {
            site == "ru" -> Words.RUSSIAN
            titles == "ru" -> Words.ALL
            else -> Words.ENGLISH
        }

    private fun Regex?.isIn(text: String) = this != null && containsMatchIn(text)

    private val wanking = Regex("""(?iu)(?<![\p{L}\p{N}])wanking(?![\p{L}\p{N}])""")
    private val strictSiteTags =
        mapOf(
            "BDSMStreak" to setOf("cbt", "femdom", "cbtfemdom"),
            "BDSMX" to setOf("femdom"),
            "BoundHub" to setOf("gags"),
            "HurtSex" to setOf("fat"),
            "SickR" to setOf("prolapse"),
            "Strip2" to setOf("дрока члена", "дрочка члена"),
        )

    fun enabledFor(source: String?): Boolean = enabled && source != "NoodleMagazine"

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
        if (!enabledFor(source)) return true
        if (
            source == "BDSMStreak" &&
                (wanking.containsMatchIn(title) ||
                    tags.any(wanking::containsMatchIn) ||
                    wanking.containsMatchIn(description.orEmpty()))
        )
            return false
        val sourceTags = strictSiteTags[source].orEmpty()
        if (
            tags.any { Metadata.clean(it).trimStart('#').trim().lowercase() in sourceTags }
        ) {
            return false
        }
        val siteTag =
            when (source) {
                "EPorner" -> "pornstar"
                else -> null
            }
        val fields = listOf(title) + tags
        val rules = rules
        return fields.any(allowed::containsMatchIn) ||
            (fields.none { rules.blocked.isIn(it) } &&
                tags.none {
                    rules.blockedTag.isIn(it) ||
                        Metadata.clean(it).equals(siteTag, ignoreCase = true)
                } &&
                !rules.blockedDescription.isIn(description.orEmpty()))
    }
}
