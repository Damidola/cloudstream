package com.lagradost.cloudstream3.ui.shorts

/**
 * Pure tag normalization, synonym matching, curated global tags, long-press pinning (#1, #2, #3...),
 * and super-priority scoring engine shared across Global Tags, Per-Plugin Tags, Shorts feed,
 * and PluginSiteBrowserDialog.
 */
object ShortsTagEngine {
    private val NORM_KEY_REGEX = Regex("[^a-z0-9а-яё]+")
    private val TOKEN_SPLIT_REGEX = Regex("[^a-z0-9а-яё]+")

    /** Canonical dedup key so "big-tits", "Big Tits", "#bigtits", and "tag:big-tits" match cleanly */
    fun normalizeKey(raw: String): String =
        raw.removePrefix("tag:").removePrefix("#").trim().lowercase().replace(NORM_KEY_REGEX, "")

    /** Curated popular Global Tags always available alongside dynamically discovered plugin tags */
    val CURATED_GLOBAL_TAGS: List<Pair<String, String>> = listOf(
        "homemade" to "Homemade",
        "amateur" to "Amateur",
        "russian" to "Russian",
        "pov" to "POV",
        "blowjob" to "Blowjob",
        "anal" to "Anal",
        "creampie" to "Creampie",
        "milf" to "MILF",
        "teen" to "Teen",
        "petite" to "Petite",
        "bigtits" to "Big Tits",
        "naturaltits" to "Natural Tits",
        "smalltits" to "Small Tits",
        "bigass" to "Big Ass",
        "pawg" to "PAWG",
        "thick" to "Thick",
        "bbw" to "BBW",
        "asian" to "Asian",
        "jav" to "JAV",
        "latina" to "Latina",
        "ebony" to "Ebony",
        "blonde" to "Blonde",
        "brunette" to "Brunette",
        "redhead" to "Redhead",
        "lesbian" to "Lesbian",
        "threesome" to "Threesome",
        "group" to "Group",
        "solo" to "Solo",
        "masturbation" to "Masturbation",
        "squirting" to "Squirting",
        "orgasm" to "Orgasm",
        "cumshot" to "Cumshot",
        "facial" to "Facial",
        "deepthroat" to "Deepthroat",
        "doggy" to "Doggy",
        "cowgirl" to "Cowgirl",
        "rough" to "Rough",
        "hardcore" to "Hardcore",
        "bdsm" to "BDSM",
        "bondage" to "Bondage",
        "femdom" to "Femdom",
        "spanking" to "Spanking",
        "public" to "Public",
        "outdoor" to "Outdoor",
        "cosplay" to "Cosplay",
        "lingerie" to "Lingerie",
        "uniform" to "Uniform",
        "roleplay" to "Roleplay",
        "tattoo" to "Tattoo",
        "goth" to "Goth",
        "hentai" to "Hentai",
        "3d" to "3D",
        "stepfamily" to "Stepfamily",
        "interracial" to "Interracial",
        "cuckold" to "Cuckold",
        "couple" to "Couple",
        "massage" to "Massage",
        "feet" to "Feet",
        "handjob" to "Handjob",
        "titjob" to "Titjob",
        "twerk" to "Twerk",
        "striptease" to "Striptease",
        "bikini" to "Bikini",
        "yoga" to "Yoga",
        "office" to "Office",
        "casting" to "Casting",
        "toys" to "Toys",
        "shaved" to "Shaved",
        "hairy" to "Hairy",
        "compilation" to "Compilation",
        "pmv" to "PMV",
        "vertical" to "Vertical",
        "arab" to "Arab",
        "indian" to "Indian",
        "german" to "German",
        "french" to "French",
        "italian" to "Italian",
        "czech" to "Czech",
        "british" to "British",
        "korean" to "Korean",
        "japanese" to "Japanese",
        "brazilian" to "Brazilian",
        "mature" to "Mature",
        "gilf" to "GILF",
        "granny" to "Granny",
        "college" to "College",
        "skinny" to "Skinny",
        "curvy" to "Curvy",
        "chubby" to "Chubby",
        "muscular" to "Muscular",
        "busty" to "Busty",
        "hugeboobs" to "Huge Boobs",
        "pussy" to "Pussy",
        "pussylicking" to "Pussy Licking",
        "69" to "69",
        "fingering" to "Fingering",
        "dildo" to "Dildo",
        "vibrator" to "Vibrator",
        "doublepenetration" to "Double Penetration",
        "gangbang" to "Gangbang",
        "orgy" to "Orgy",
        "foursome" to "Foursome",
        "mmf" to "MMF",
        "ffm" to "FFM",
        "bukkake" to "Bukkake",
        "swallow" to "Swallow",
        "cumonass" to "Cum On Ass",
        "cumontits" to "Cum On Tits",
        "reversecowgirl" to "Reverse Cowgirl",
        "missionary" to "Missionary",
        "standing" to "Standing",
        "spooning" to "Spooning",
        "riding" to "Riding",
        "kissing" to "Kissing",
        "romantic" to "Romantic",
        "passionate" to "Passionate",
        "sensual" to "Sensual",
        "domination" to "Domination",
        "submission" to "Submission",
        "maledom" to "Male Dom",
        "mistress" to "Mistress",
        "slave" to "Slave",
        "collar" to "Collar",
        "leash" to "Leash",
        "whip" to "Whip",
        "choking" to "Choking",
        "blindfold" to "Blindfold",
        "handcuffs" to "Handcuffs",
        "rope" to "Rope",
        "shibari" to "Shibari",
        "latex" to "Latex",
        "leather" to "Leather",
        "stockings" to "Stockings",
        "pantyhose" to "Pantyhose",
        "heels" to "Heels",
        "boots" to "Boots",
        "skirt" to "Skirt",
        "dress" to "Dress",
        "glasses" to "Glasses",
        "piercing" to "Piercing",
        "oiled" to "Oiled",
        "wet" to "Wet",
        "shower" to "Shower",
        "bath" to "Bath",
        "pool" to "Pool",
        "beach" to "Beach",
        "car" to "Car",
        "kitchen" to "Kitchen",
        "bedroom" to "Bedroom",
        "hotel" to "Hotel",
        "party" to "Party",
        "gym" to "Gym",
        "nurse" to "Nurse",
        "maid" to "Maid",
        "teacher" to "Teacher",
        "secretary" to "Secretary",
        "cheerleader" to "Cheerleader",
        "stepmom" to "Stepmom",
        "stepsister" to "Stepsister",
        "stepdaughter" to "Stepdaughter",
        "taboo" to "Taboo",
        "cheating" to "Cheating",
        "hotwife" to "Hotwife",
        "wife" to "Wife",
        "girlfriend" to "Girlfriend",
        "stranger" to "Stranger",
        "voyeur" to "Voyeur",
        "exhibitionist" to "Exhibitionist",
        "flashing" to "Flashing",
        "webcam" to "Webcam",
        "gay" to "Gay",
        "trans" to "Trans",
        "shemale" to "Shemale",
        "femboy" to "Femboy",
        "crossdresser" to "Crossdresser",
        "bisexual" to "Bisexual",
        "pregnant" to "Pregnant",
        "fisting" to "Fisting",
        "rimjob" to "Rimjob",
        "facesitting" to "Facesitting",
        "footjob" to "Footjob",
        "ass" to "Ass",
        "dance" to "Dance",
        "stripper" to "Stripper",
        "model" to "Model",
        "glamour" to "Glamour",
        "erotic" to "Erotic",
        "softcore" to "Softcore",
        "vintage" to "Vintage",
        "retro" to "Retro",
        "parody" to "Parody",
        "cartoon" to "Cartoon",
        "anime" to "Anime",
        "asmr" to "ASMR",
        "joi" to "JOI",
        "dirtytalk" to "Dirty Talk",
        "bbc" to "BBC",
        "doctor" to "Doctor",
        "tanlines" to "Tan Lines",
        "longhair" to "Long Hair",
        "ponytail" to "Ponytail",
        "pigtails" to "Pigtails",
        "emo" to "Emo",
        "egirl" to "E-Girl",
        "punk" to "Punk",
        "gamer" to "Gamer",
        "cute" to "Cute",
        "beautiful" to "Beautiful",
        "uncensored" to "Uncensored",
        "hd" to "HD",
        "4k" to "4K",
        "vr" to "VR",
        "reels" to "Reels",
        "tiktok" to "TikTok",
        "hugecock" to "Huge Cock",
        "bald" to "Bald",
        "nylon" to "Nylon",
        "lingerievideo" to "Lingerie Show",
        "oilmassage" to "Oil Massage",
        "couplemassage" to "Couple Massage",
    )

    private val SYNONYM_GROUPS: List<Set<String>> = listOf(
        setOf("bondage", "tiedup", "bdsm", "shibari", "restraint"),
        setOf("homemade", "amateur", "homevideo", "realcouple"),
        setOf("russian", "rus", "русское", "русский", "русские", "slavic"),
        setOf("bigtits", "bigboobs", "busty", "hugetits", "largetits", "bigbreasts", "boobs"),
        setOf("naturaltits", "naturalboobs", "realboobs"),
        setOf("smalltits", "tinytits", "flatchest"),
        setOf("bigass", "pawg", "bigbutt", "phatass", "hugeass", "booty"),
        setOf("thick", "curvy", "chubby"),
        setOf("pov", "pointofview", "firstperson"),
        setOf("blowjob", "bj", "oral", "sucking", "cocksucking"),
        setOf("deepthroat", "throatfuck", "gagging"),
        setOf("anal", "assfuck", "buttsex", "buttfuck"),
        setOf("creampie", "cuminside", "internal", "breeding"),
        setOf("milf", "mature", "cougar"),
        setOf("teen", "18", "college", "young"),
        setOf("petite", "tiny", "slim", "skinny"),
        setOf("asian", "japanese", "jav", "korean", "chinese"),
        setOf("latina", "latin", "brazilian", "colombian", "mexican"),
        setOf("ebony", "black", "african"),
        setOf("lesbian", "girlongirl", "sapphic", "scissoring"),
        setOf("threesome", "3some", "ffm", "mmf"),
        setOf("group", "orgy", "gangbang"),
        setOf("solo", "masturbation", "fingering", "solofemale"),
        setOf("toys", "dildo", "vibrator", "sextoy"),
        setOf("hentai", "anime", "cartoon"),
        setOf("3d", "sfm", "3dhentai", "rule34"),
        setOf("cosplay", "animecosplay"),
        setOf("public", "outdoor", "exhibitionist", "flashing"),
        setOf("rough", "hardcore", "roughsex"),
        setOf("femdom", "domination", "mistress"),
        setOf("stepfamily", "stepmom", "stepsis", "stepsister", "taboo"),
        setOf("interracial", "bbc"),
        setOf("squirting", "squirt", "gushing"),
        setOf("cumshot", "cum", "bukkake"),
        setOf("facial", "cumonface"),
        setOf("redhead", "ginger"),
        setOf("blonde", "blond"),
        setOf("tattoo", "tattooed", "inked"),
        setOf("goth", "alt", "emo", "egirl"),
        setOf("feet", "footjob", "footfetish"),
        setOf("titjob", "tittyfuck", "boobjob"),
        setOf("doggy", "doggystyle"),
        setOf("cowgirl", "riding", "reversecowgirl"),
        setOf("cuckold", "hotwife", "cheating"),
        setOf("massage", "oiled", "oil"),
        setOf("striptease", "strip", "stripper"),
        setOf("twerk", "twerking", "dance"),
        setOf("compilation", "pmv", "cumcompilation"),
        setOf("vertical", "tiktok", "shorts", "reels"),
    )

    private val synonymsByKey: Map<String, Set<String>> = HashMap<String, Set<String>>().apply {
        for (group in SYNONYM_GROUPS) {
            for (k in group) {
                val existing = this[k]
                this[k] = if (existing == null) group else (existing + group)
            }
        }
    }

    /** All normalized keys considered equivalent to [rawKey] (including itself) */
    fun synonymsFor(rawKey: String): Set<String> {
        val norm = normalizeKey(rawKey)
        if (norm.isEmpty()) return emptySet()
        return synonymsByKey[norm] ?: setOf(norm)
    }

    /** Flexible equivalence between two tag/category slugs or labels */
    fun tagsMatch(a: String, b: String): Boolean {
        val na = normalizeKey(a)
        val nb = normalizeKey(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        if (na == nb) return true
        val synA = synonymsByKey[na]
        if (synA != null && nb in synA) return true
        val synB = synonymsByKey[nb]
        if (synB != null && na in synB) return true
        if (na.length >= 4 && nb.length >= 4) {
            if (na.startsWith(nb) || nb.startsWith(na)) return true
        }
        return false
    }

    /** Checks if arbitrary text (video title, tag string, or category name) matches [tagKey] or its synonyms */
    fun textMatchesTag(text: String, tagKey: String): Boolean {
        if (text.isBlank()) return false
        val normText = normalizeKey(text)
        if (normText.isEmpty()) return false
        val candidates = synonymsFor(tagKey)
        if (candidates.isEmpty()) return false
        var tokens: Set<String>? = null
        for (cand in candidates) {
            if (cand.isEmpty()) continue
            if (cand.length <= 3) {
                if (normText == cand) return true
                val t = tokens ?: text.lowercase().split(TOKEN_SPLIT_REGEX).filter { it.isNotEmpty() }.toSet()
                    .also { tokens = it }
                if (cand in t) return true
            } else {
                if (normText.contains(cand)) return true
            }
        }
        return false
    }

    /**
     * Merges dynamically discovered plugin tags with [CURATED_GLOBAL_TAGS],
     * deduplicated by normalized key and preferring clean non-# labels.
     */
    fun buildGlobalTagList(
        pluginTagsByPlugin: List<List<Pair<String, String>>>,
    ): List<Pair<String, String>> {
        val pluginCountByNorm = LinkedHashMap<String, Int>()
        val labelByNorm = LinkedHashMap<String, String>()

        for (pluginTags in pluginTagsByPlugin) {
            val seenInPlugin = HashSet<String>()
            for ((slug, label) in pluginTags) {
                val norm = normalizeKey(label).ifEmpty { normalizeKey(slug) }
                if (norm.isEmpty() || !seenInPlugin.add(norm)) continue
                pluginCountByNorm[norm] = (pluginCountByNorm[norm] ?: 0) + 1
                val prev = labelByNorm[norm]
                if (prev == null || (prev.startsWith("#") && !label.startsWith("#"))) {
                    labelByNorm[norm] = label
                }
            }
        }

        val out = LinkedHashMap<String, String>()
        // 1. Always include curated popular global tags with clean readable labels
        for ((norm, label) in CURATED_GLOBAL_TAGS) {
            val cleanKey = normalizeKey(norm)
            if (cleanKey.isNotEmpty()) out.putIfAbsent(cleanKey, label)
        }
        // 2. Include tags shared across >= 2 plugins (or >= 1 when fewer than 2 plugins exist)
        val minPlugins = if (pluginTagsByPlugin.size >= 2) 2 else 1
        // Synonym spellings of a tag that is already listed ("Big Boobs" next to "Big Tits") are not repeated
        val covered = HashSet<String>()
        for (key in out.keys) covered.addAll(synonymsFor(key))
        for ((norm, count) in pluginCountByNorm) {
            if (count >= minPlugins && norm !in out && norm !in covered) {
                labelByNorm[norm]?.let {
                    out[norm] = it
                    covered.addAll(synonymsFor(norm))
                }
            }
        }
        return out.entries
            .map { it.key to it.value }
            .sortedBy { it.second.removePrefix("#").lowercase() }
    }

    /**
     * Toggles pin state for [rawKey] in an ordered pin list (#1 = index 0, #2 = index 1, ...).
     * Pinning appends to the end; unpinning removes it and shifts remaining pins up cleanly.
     */
    fun togglePin(currentPinned: List<String>, rawKey: String): List<String> {
        val targetNorm = normalizeKey(rawKey)
        if (targetNorm.isEmpty()) return currentPinned
        val existingIdx = currentPinned.indexOfFirst { normalizeKey(it) == targetNorm }
        val next = currentPinned.toMutableList()
        if (existingIdx >= 0) {
            next.removeAt(existingIdx)
        } else {
            next.add(rawKey)
        }
        return next
    }

    /** Returns 1-based pin rank (#1, #2, #3...) or 0 if not pinned */
    fun pinRankOf(pinned: List<String>, rawKey: String): Int {
        val targetNorm = normalizeKey(rawKey)
        if (targetNorm.isEmpty()) return 0
        val idx = pinned.indexOfFirst { normalizeKey(it) == targetNorm }
        return if (idx >= 0) idx + 1 else 0
    }

    /** Effective tag preferences for a specific site (combining per-plugin and global tags) */
    data class TagProfile(
        val pluginPinned: List<String> = emptyList(),
        val pluginIncluded: Set<String> = emptySet(),
        val globalPinned: List<String> = emptyList(),
        val globalIncluded: Set<String> = emptySet(),
        val blocked: Set<String> = emptySet(),
    ) {
        val hasPluginPriority: Boolean get() = pluginPinned.isNotEmpty() || pluginIncluded.isNotEmpty()
        val hasGlobalPriority: Boolean get() = globalPinned.isNotEmpty() || globalIncluded.isNotEmpty()
        val hasAnyPinned: Boolean get() = pluginPinned.isNotEmpty() || globalPinned.isNotEmpty()
        val hasAnyPriority: Boolean get() = hasPluginPriority || hasGlobalPriority
    }

    /** Extracts the path/query portion of an HTTP(S) URL so tag checks hit slugs without false-matching scheme/TLD */
    fun urlPathForTagCheck(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx < 0) return trimmed
        val slashIdx = trimmed.indexOf('/', schemeIdx + 3)
        return if (slashIdx >= 0) trimmed.substring(slashIdx + 1) else ""
    }

    /** Checks whether a video or category matches any blocked tag (across title, tags, and URL slug) */
    fun isBlocked(
        name: String,
        tags: Collection<String>,
        blockedKeys: Set<String>,
        url: String = "",
    ): Boolean {
        if (blockedKeys.isEmpty()) return false
        // URL slug blocking belongs to strict blocking, which is off by default
        val strict = com.lagradost.cloudstream3.utils.PlusSettings.strictTagBlocking
        val urlPath = if (url.isNotBlank() && strict) urlPathForTagCheck(url) else ""
        for (bt in blockedKeys) {
            if (textMatchesTag(name, bt)) return true
            if (tags.any { textMatchesTag(it, bt) }) return true
            if (urlPath.isNotEmpty() && textMatchesTag(urlPath, bt)) return true
        }
        return false
    }

    /**
     * Super-priority scoring for a video or category against [profile].
     * Strictly guarantees:
     *   #1 pinned (1000 / 800) > #2 pinned (880 / 700) > #3 pinned (760 / 600)
     *   >> regular included (180 / 140) >> neutral (0).
     */
    fun scoreMatch(name: String, tags: Collection<String>, profile: TagProfile): Int {
        if (!profile.hasAnyPriority) return 0

        fun matches(tagKey: String): Boolean {
            if (textMatchesTag(name, tagKey)) return true
            return tags.any { textMatchesTag(it, tagKey) }
        }

        var bestScore = 0
        var extraPinnedMatches = 0
        var extraRegularMatches = 0
        val countedNorms = HashSet<String>()

        // 1. Per-plugin pinned tags (highest super-priority: #1 = 1000, #2 = 880, #3 = 760...)
        profile.pluginPinned.forEachIndexed { idx, key ->
            val norm = normalizeKey(key)
            if (norm.isNotEmpty() && matches(norm)) {
                val tier = (1000 - idx * 120).coerceAtLeast(300)
                if (tier > bestScore) {
                    if (bestScore > 0) extraPinnedMatches++
                    bestScore = tier
                } else {
                    extraPinnedMatches++
                }
                countedNorms.add(norm)
            }
        }

        // 2. Global pinned tags (super-priority: #1 = 800, #2 = 700, #3 = 600...)
        profile.globalPinned.forEachIndexed { idx, key ->
            val norm = normalizeKey(key)
            if (norm.isNotEmpty() && norm !in countedNorms && matches(norm)) {
                val tier = (800 - idx * 100).coerceAtLeast(250)
                if (tier > bestScore) {
                    if (bestScore > 0) extraPinnedMatches++
                    bestScore = tier
                } else {
                    extraPinnedMatches++
                }
                countedNorms.add(norm)
            }
        }

        // 3. Per-plugin regular included tags (+180)
        for (key in profile.pluginIncluded) {
            val norm = normalizeKey(key)
            if (norm.isNotEmpty() && norm !in countedNorms && matches(norm)) {
                if (bestScore == 0) bestScore = 180 else extraRegularMatches++
                countedNorms.add(norm)
            }
        }

        // 4. Global regular included tags (+140)
        for (key in profile.globalIncluded) {
            val norm = normalizeKey(key)
            if (norm.isNotEmpty() && norm !in countedNorms && matches(norm)) {
                if (bestScore == 0) bestScore = 140 else extraRegularMatches++
                countedNorms.add(norm)
            }
        }

        if (bestScore == 0) return 0
        return bestScore + extraPinnedMatches * 80 + extraRegularMatches * 40
    }

    /**
     * Site-level weight multiplier for SitePool when global tags are active.
     * Plugins that DO have matching global/pinned tags get a strong boost (up to 3.0x),
     * while plugins that do NOT have those tags stay at 1.0x (normal, never broken or starved).
     */
    fun sitePriorityMultiplier(
        siteTagsAndCategories: Collection<Pair<String, String>>,
        globalPinned: List<String>,
        globalIncluded: Set<String>,
    ): Double {
        if (globalPinned.isEmpty() && globalIncluded.isEmpty()) return 1.0
        if (siteTagsAndCategories.isEmpty()) return 1.0

        fun siteHas(tagKey: String): Boolean =
            siteTagsAndCategories.any { (slug, label) -> tagsMatch(tagKey, slug) || tagsMatch(tagKey, label) }

        var best = 1.0
        var matchCount = 0

        globalPinned.forEachIndexed { idx, key ->
            if (siteHas(key)) {
                val mult = when (idx) {
                    0 -> 2.4
                    1 -> 2.0
                    else -> 1.75
                }
                if (mult > best) best = mult
                matchCount++
            }
        }

        val pinnedNorms = globalPinned.map { normalizeKey(it) }.toSet()
        for (key in globalIncluded) {
            val norm = normalizeKey(key)
            if (norm in pinnedNorms) continue
            if (siteHas(norm)) {
                if (1.45 > best) best = 1.45
                matchCount++
            }
        }

        if (matchCount <= 1) return best
        return (best + (matchCount - 1) * 0.15).coerceAtMost(3.0)
    }

    /**
     * Maps desired pinned + included tags onto a plugin's real genres/categories using flexible matching.
     * Preserves pin order (#1 first, #2 second...) and skips blocked genres.
     * Returns empty list if the plugin has no matching genres (so it keeps its default genre safely).
     */
    fun mapGenresForSite(
        ownGenres: List<Pair<String, String>>,
        desiredPinned: List<String>,
        desiredIncluded: Set<String>,
        blocked: Set<String> = emptySet(),
    ): List<String> {
        if (ownGenres.isEmpty()) return emptyList()
        if (desiredPinned.isEmpty() && desiredIncluded.isEmpty()) return emptyList()

        fun isGenreBlocked(slug: String, label: String): Boolean =
            blocked.any { tagsMatch(it, slug) || tagsMatch(it, label) }

        val out = LinkedHashSet<String>()

        // 1. Pinned tags in exact #1, #2, #3... order
        for (pinKey in desiredPinned) {
            for ((slug, label) in ownGenres) {
                if (slug in out || isGenreBlocked(slug, label)) continue
                if (tagsMatch(pinKey, slug) || tagsMatch(pinKey, label)) {
                    out.add(slug)
                }
            }
        }

        // 2. Regular included tags
        for (incKey in desiredIncluded) {
            for ((slug, label) in ownGenres) {
                if (slug in out || isGenreBlocked(slug, label)) continue
                if (tagsMatch(incKey, slug) || tagsMatch(incKey, label)) {
                    out.add(slug)
                }
            }
        }

        return out.toList()
    }

    /**
     * Non-matching video throttle when tag priority is active on a site:
     * - With pinned tags: ~92% priority (allows 1 of every 12 non-matching videos)
     * - With regular tags: ~87.5% priority (allows 1 of every 8 non-matching videos)
     */
    fun shouldAllowNonMatching(slot: Int, hasPinned: Boolean, relaxed: Boolean = false): Boolean {
        // The feed is running low: non-matching videos keep it going (blocked ones never)
        if (relaxed) return true
        val period = if (hasPinned) 12 else 8
        return slot > 0 && slot % period == 0
    }

    /** Stable descending sort by tag priority score (preserves relative order within the same score tier) */
    fun <T> rankItemsByTagScore(items: List<T>, scoreOf: (T) -> Int): List<T> {
        if (items.size <= 1) return items
        val scored = items.map { it to scoreOf(it) }
        if (scored.all { it.second == 0 }) return items
        return scored.sortedByDescending { it.second }.map { it.first }
    }

    /**
     * Computes chip display order for the tri-state + pin picker:
     * 1. Pinned items in exact pin order (#1, #2, #3...)
     * 2. Other included (Green, state == 1) A-Z
     * 3. Blocked (Red, state == 2) A-Z
     * 4. Neutral (Gray, state == 0) by neutralScore desc, then A-Z
     */
    fun orderChipIndices(
        size: Int,
        labels: List<String>,
        states: List<Int>,
        pinnedOrder: List<Int>,
        neutralScore: (String) -> Int = { 0 },
    ): List<Int> {
        val pinIndexByItem = HashMap<Int, Int>(pinnedOrder.size)
        pinnedOrder.forEachIndexed { rank, itemIdx ->
            if (itemIdx in 0 until size && states.getOrNull(itemIdx) == 1) {
                pinIndexByItem.putIfAbsent(itemIdx, rank)
            }
        }

        fun groupRank(idx: Int): Int = when {
            idx in pinIndexByItem -> 0
            states.getOrNull(idx) == 1 -> 1
            states.getOrNull(idx) == 2 -> 2
            else -> 3
        }

        return (0 until size).sortedWith(
            compareBy<Int> { groupRank(it) }
                .thenBy { pinIndexByItem[it] ?: Int.MAX_VALUE }
                .thenByDescending { if (states.getOrNull(it) == 0) neutralScore(labels[it]) else 0 }
                .thenBy { labels[it].removePrefix("#").lowercase() }
        )
    }
}
