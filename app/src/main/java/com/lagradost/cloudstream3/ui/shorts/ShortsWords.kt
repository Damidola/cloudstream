package com.lagradost.cloudstream3.ui.shorts

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import org.json.JSONArray
import org.json.JSONObject

/** What to ask the sites for to get vertical videos. Remembers what has worked for every one of
 * them, so the next time the feed starts with that. */
object ShortsWords {
    private const val KEY = "plus_shorts_words"

    /** Almost every site has something for one of these words, the best ones are first */
    private val ENGLISH = listOf(
        "vertical", "tiktok", "shorts", "reels", "snapchat", "selfie", "phone", "pov",
        "webcam", "periscope", "tik tok", "iphone", "insta", "stories"
    )
    private val RUSSIAN = listOf(
        "вертикальное", "тикток", "на телефон", "селфи", "телефон", "тик ток", "сторис", "снапчат"
    )

    /** Home videos are more often vertical than those of a studio */
    private val homemade = Regex(
        "(?iu)домаш|частн|любит|телефон|вебк|скрыт|amateur|home ?made|selfie|phone|webcam|vertical|short"
    )

    fun of(language: String) = if (language == "ru") RUSSIAN + ENGLISH else ENGLISH

    /** A few that are enough to find out how many vertical videos there are */
    fun toCount(language: String): List<String> =
        if (language == "ru") RUSSIAN.take(2) + RUSSIAN[4] + ENGLISH.take(2)
        else ENGLISH.take(2) + listOf("phone", "selfie")

    /** The places of the categories that are worth a look, the first one always is */
    fun sections(names: List<String>, limit: Int = 4): List<Int> =
        names.indices.filter { it == 0 || homemade.containsMatchIn(names[it]) }.take(limit)

    /** What many people watched or liked, which is more often interesting than the newest */
    private val popular = Regex(
        "(?iu)популяр|тренд|лучш|popular|trend|most[ -]?viewed|top[ -]?rated|top[ -]?favou?r|being watched|\\bbest\\b"
    )

    fun isPopular(name: String) = popular.containsMatchIn(name)

    /** The same as [sections], and after them the popular ones, so that they are asked too */
    fun feedSections(names: List<String>, limit: Int = 6): List<Int> {
        val first = sections(names)
        return (first + names.indices.filter { it !in first && isPopular(names[it]) }).take(limit)
    }

    /** @param found So many of the [checked] videos were good */
    data class Count(val found: Int, val checked: Int)

    /** The best ones are asked first. Unknown ones are tried before those that had nothing.
     * @param expected What to believe until something is known */
    fun score(count: Count?, expected: Double): Double =
        ((count?.found ?: 0) + 2 * expected) / ((count?.checked ?: 0) + 2)

    /** Old numbers count less, as the sites change */
    fun add(old: Count?, isFound: Boolean, checked: Int = 1): Count {
        val new = Count((old?.found ?: 0) + if (isFound) 1 else 0, (old?.checked ?: 0) + checked)
        return if (new.checked <= 100) new else Count(new.found / 2, new.checked / 2)
    }

    private var sites: HashMap<String, HashMap<String, Count>>? = null
    private var isChanged = false

    fun decode(text: String): HashMap<String, HashMap<String, Count>> {
        val out = HashMap<String, HashMap<String, Count>>()
        val json = JSONObject(text)
        for (site in json.keys()) {
            val words = json.getJSONObject(site)
            out[site] = HashMap<String, Count>().apply {
                for (word in words.keys()) {
                    val count = words.getJSONArray(word)
                    put(word, Count(count.getInt(0), count.getInt(1)))
                }
            }
        }
        return out
    }

    fun encode(sites: Map<String, Map<String, Count>>): String = JSONObject().apply {
        for ((site, words) in sites) put(site, JSONObject().apply {
            for ((word, count) in words) put(word, JSONArray().put(count.found).put(count.checked))
        })
    }.toString()

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    private fun read() = sites ?: (safe {
        preferences?.getString(KEY, null)?.let { decode(it) }
    } ?: HashMap()).also { sites = it }

    @Synchronized
    fun of(site: String, word: String): Count? = read()[site]?.get(word)

    @Synchronized
    fun add(site: String, word: String, isFound: Boolean, checked: Int = 1) {
        val words = read().getOrPut(site) { HashMap() }
        words[word] = add(words[word], isFound, checked)
        isChanged = true
    }

    /** Some pages have the size of the player instead of that of the video. So a site is only
     * believed that a video is wide after it was right about a vertical one, and never wrong. */
    fun isTrusted(right: Count?, wrong: Count?) =
        (right?.found ?: 0) > 0 && (wrong?.found ?: 0) == 0

    fun isTrusted(site: String) = isTrusted(of(site, "=right"), of(site, "=wrong"))

    /** @param said What the page of the video told, [real] is from the video itself */
    fun learnSize(site: String, said: Boolean?, real: Boolean?) {
        if (said == null || real == null) return
        if (said != real) add(site, "=wrong", true) else if (real) add(site, "=right", true)
    }

    @Synchronized
    fun save() {
        if (!isChanged) return
        isChanged = false
        val text = encode(read())
        preferences?.edit { putString(KEY, text) }
    }
}
