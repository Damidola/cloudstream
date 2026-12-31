package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.plugins.ShortsTags

/** Keeps the feed title and its tags from showing the same hashtag twice. */
internal object ShortsTitleTags {
    data class Entry(val original: String, val displayed: String)

    data class Display(val hideTitle: Boolean, val entries: List<Entry>) {
        val originalTags: List<String> get() = entries.map { it.original }
        val tags: List<String> get() = entries.map { it.displayed }
    }

    private val whitespace = Regex("""[\s\u00A0]+""")
    private val hashtag = Regex("""#([^\s#,;]+)""")

    fun key(tag: String): String = ShortsTags.key(tag.trim().trimStart('#', ' ').trim())

    fun deduplicate(tags: List<String>): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (raw in tags) {
            val clean = raw.trim().trimStart('#', ' ').trim()
            if (clean.isEmpty()) continue
            val k = key(clean)
            if (k.isNotEmpty() && seen.add(k)) out += clean
        }
        return out
    }

    fun extractHashtags(title: String?): List<String> {
        if (title.isNullOrBlank() || '#' !in title) return emptyList()
        val found = hashtag.findAll(title).map { match ->
            match.groupValues[1].trimEnd('.', ',', '!', '?', ':', ';', ')', ']', '}', '"', '\'', '…')
        }.filter { tag -> tag.any { it.isLetterOrDigit() } }.toList()
        return deduplicate(found)
    }

    fun seedTags(tags: List<String>, vararg titles: String?): List<String> =
        deduplicate(tags + titles.flatMap { extractHashtags(it) })

    fun display(title: String, tags: List<String>): Display {
        val unique = deduplicate(tags)
        val titleTags = extractHashtags(title)
        val tokens = title.trim().split(whitespace).filter { it.isNotEmpty() }
            .flatMap { it.split(Regex("(?=#)")).filter { part -> part.isNotBlank() } }
        val onlyHashtags = titleTags.isNotEmpty() && tokens.all { it.startsWith("#") }

        val titleKeys = titleTags.map { key(it) }.toSet()
        // Some plugins put the same list of tags into the title without the # sign.
        val plainParts = deduplicate(
            title.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        )
        val tagKeys = unique.map { key(it) }.toSet()
        val plainDuplicate = titleTags.isEmpty() && plainParts.isNotEmpty() &&
            tagKeys.isNotEmpty() && plainParts.all { key(it) in tagKeys }

        if (onlyHashtags || plainDuplicate) {
            val merged = deduplicate((if (onlyHashtags) titleTags else plainParts) + unique)
            return Display(true, merged.map { entry(it) })
        }

        return Display(
            hideTitle = false,
            entries = unique.filter { key(it) !in titleKeys }.map { entry(it) }
        )
    }

    private fun entry(tag: String): Entry =
        Entry(tag, "#" + tag.split(whitespace).filter { it.isNotEmpty() }.joinToString("_"))
}
