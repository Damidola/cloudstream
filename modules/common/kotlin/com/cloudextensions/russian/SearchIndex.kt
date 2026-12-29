package com.cloudextensions.russian

import com.lagradost.cloudstream3.ErrorLoadingException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** Keeps a script index in memory for ten minutes, separately for each site address. */
class SearchIndexCache<T : Any> {
    private class Saved<T>(val time: Long, val key: String, val value: T)

    private val lock = Mutex()
    private var saved: Saved<T>? = null

    suspend fun get(key: String, load: suspend () -> T): T =
        lock.withLock {
            val now = System.nanoTime()
            saved
                ?.takeIf {
                    it.key == key && now - it.time < TimeUnit.MINUTES.toNanos(10)
                }
                ?.let {
                    return@withLock it.value
                }
            val value = load()
            saved = Saved(System.nanoTime(), key, value)
            value
        }
}

/** The client-side search index published by BDSM-Porn.cc and SexStudentki. */
object SearchIndex {
    const val MAX_LENGTH = 12_000_000
    const val MODEL_VIDEOS = 5

    data class Entry(
        val title: String,
        val url: String,
        val poster: String?,
        val extra: String = "",
        val id: String = "",
    )

    fun scriptUrl(shell: Document?, root: String, flexible: Boolean = false): String? {
        val base = root.toHttpUrlOrNull() ?: return null
        val fallback = if (flexible) base.resolve("/sitemap/search.js")?.toString() else null
        val source =
            shell?.selectFirst("script#search-index[src]")?.absUrl("src")?.toHttpUrlOrNull()
                ?: return fallback
        if (!flexible)
            return source
                .takeIf {
                    it.isHttps && it.host == base.host && it.encodedPath == "/sitemap/search.js"
                }
                ?.toString()
        if (source.scheme == base.scheme && source.host == base.host && source.port == base.port)
            return source.toString()
        // Keep the address for which CloudStream has the browser session.
        if (
            base.host == "ru.bdsm-porn.cc" &&
                source.host in setOf("bdsm-porn.cc", "www.bdsm-porn.cc", "ru.bdsm-porn.cc") &&
                source.isHttps
        )
            return base
                .newBuilder()
                .encodedPath(source.encodedPath)
                .encodedQuery(source.encodedQuery)
                .build()
                .toString()
        return fallback
    }

    private val assignment =
        Regex(
            """^\s*(?:(?:var|let|const)\s+[\w$]+\s*|(?:window|self)\.[\w$]+\s*|[\w$]+\s*)=\s*"""
        )

    fun parse(text: String, flexible: Boolean = false): JSONArray? {
        if (text.length > MAX_LENGTH) return null
        val standard = text.trimStart().removePrefix("var search=").trimStart()
        var payload = standard
        if (flexible && !payload.startsWith("[") && !payload.startsWith("{")) {
            val match = assignment.find(payload)
            if (match != null) payload = payload.substring(match.range.last + 1)
            else if (payload.startsWith("\uFEFF")) payload = payload.removePrefix("\uFEFF").trimStart()
        }
        val objectRoot = flexible && payload.startsWith("{")
        if (!payload.startsWith("[") && !objectRoot) return null
        return try {
            // The JavaScript index escapes some literal ampersands.
            val value = JSONTokener(payload.replace("\\&", "&")).nextValue()
            val array =
                when (value) {
                    is JSONArray -> value
                    is JSONObject ->
                        listOf("videos", "results", "items", "data")
                            .firstNotNullOfOrNull { value.optJSONArray(it) }
                    else -> null
                } ?: return null
            if (!flexible) {
                array.takeIf {
                    listOf(0, 1, 2, MODEL_VIDEOS).all { slot ->
                        it.optJSONArray(slot) != null
                    }
                }
            } else array
        } catch (_: Exception) {
            null
        }
    }

    private fun string(value: Any?): String =
        when (value) {
            null,
            JSONObject.NULL -> ""
            is String -> value
            is Number -> value.toString()
            else -> ""
        }

    private fun videoUrl(root: String, value: String): String? {
        val v = value.trim()
        if (v.isEmpty() || v == "0" || v == "-1") return null
        val base = root.toHttpUrlOrNull() ?: return null
        val target =
            when {
                v.matches(Regex("[0-9]+")) ->
                    if ((v.toLongOrNull() ?: 0) > 0) base.resolve("/video/$v") else null
                v.startsWith("/video/") -> base.resolve(v)
                v.startsWith("video/") -> base.resolve("/$v")
                v.startsWith("https://") || v.startsWith("http://") || v.startsWith("//") ->
                    base.resolve(v)
                else ->
                    if (v.matches(Regex("""[\p{L}\p{N}_%-]+"""))) base.resolve("/video/$v")
                    else null
            } ?: return null
        val same =
            target.host == base.host && target.scheme == base.scheme && target.port == base.port
        val sibling =
            base.host == "ru.bdsm-porn.cc" &&
                target.host in setOf("bdsm-porn.cc", "www.bdsm-porn.cc")
        if ((!same && !sibling) || !Regex("""/video/[^/]+(?:/.*)?""").matches(target.encodedPath))
            return null
        return base
            .newBuilder()
            .encodedPath(target.encodedPath)
            .encodedQuery(null)
            .fragment(null)
            .build()
            .toString()
    }

    // BDSM-Porn.cc covers have independent addresses under /i/; do not invent one from an id.
    private fun poster(root: String, raw: String?, @Suppress("UNUSED_PARAMETER") id: String): String? =
        raw?.takeIf(String::isNotBlank)?.let { Metadata.imageUrl("$root/", it) }

    private fun numericId(value: String, url: String): String {
        if (value.matches(Regex("[0-9]+"))) return value
        val slug = url.toHttpUrlOrNull()?.pathSegments?.getOrNull(1).orEmpty()
        return Regex("""^([0-9]+)(?:-|$)""").find(slug)?.groupValues?.get(1)
            ?: Regex("""-([0-9]+)$""").find(slug)?.groupValues?.get(1)
            ?: ""
    }

    /** Reads the parallel arrays of the sister site and lists of individual video records. */
    fun entries(index: JSONArray, root: String): List<Entry>? {
        val base = root.trimEnd('/')
        if (index.length() == 0) return emptyList()
        val result = mutableListOf<Entry>()

        fun add(titleValue: Any?, idValue: Any?, image: String? = null, extra: String = "") {
            val title = Metadata.clean(org.jsoup.parser.Parser.unescapeEntities(string(titleValue), false))
            val idValueString = string(idValue)
            val url = videoUrl(base, idValueString) ?: return
            if (title.isBlank()) return
            val id = numericId(idValueString, url)
            result += Entry(title, url, poster(base, image, id), extra, id)
        }

        val first = index.opt(0)
        if (first is JSONObject) {
            for (i in 0 until index.length()) {
                val item = index.optJSONObject(i) ?: continue
                val title =
                    listOf("title", "name", "t", "n")
                        .map { string(item.opt(it)) }
                        .firstOrNull(String::isNotBlank)
                val address =
                    listOf("url", "path", "link", "href", "id", "slug", "u")
                        .map { string(item.opt(it)) }
                        .firstOrNull { videoUrl(base, it) != null }
                val image =
                    listOf("poster", "thumbnail", "thumb", "image", "img", "cover", "preview")
                        .map { string(item.opt(it)) }
                        .firstOrNull(String::isNotBlank)
                val tags = item.opt("tags")
                val extra =
                    when (tags) {
                        is JSONArray ->
                            (0 until tags.length()).joinToString(" ") { string(tags.opt(it)) }
                        is String -> tags
                        else -> ""
                    }
                add(title, address, image, extra)
            }
            return result.takeIf { it.isNotEmpty() }
        }

        val titles = index.optJSONArray(0)
        val ids = index.optJSONArray(1)
        if (titles == null || ids == null) return null

        // Each record may also be a small array: [title, id] or [id, title].
        val rows =
            titles.opt(0) is JSONArray &&
                ids.opt(0) !is JSONArray &&
                (titles.optJSONArray(0)?.let { row ->
                    (0 until row.length()).all { row.opt(it) !is JSONArray }
                } == true)
        val rowList =
            rows ||
                (titles.length() in 2..4 &&
                    titles.opt(0) is String &&
                    titles.opt(1) is Number &&
                    ids.opt(0) is String &&
                    ids.opt(1) is Number &&
                    (0 until index.length()).all {
                        val row = index.optJSONArray(it)
                        row != null &&
                            row.length() in 2..4 &&
                            row.opt(0) is String &&
                            row.opt(1) is Number
                    } &&
                    index.length() != 6)

        if (rowList) {
            for (i in 0 until index.length()) {
                val row = index.optJSONArray(i) ?: continue
                val a = row.opt(0)
                val b = row.opt(1)
                if (a is Number || string(a).startsWith("/video/")) add(b, a, string(row.opt(2)))
                else add(a, b, string(row.opt(2)))
            }
            return result.takeIf { it.isNotEmpty() }
        }

        // The published format starts with titles, followed by the corresponding identifiers.
        val reversed =
            titles.opt(0) is Number && ids.opt(0) is String
        val actualTitles = if (reversed) ids else titles
        val actualIds = if (reversed) titles else ids
        if (actualTitles.length() > 0 && actualTitles.opt(0) !is String) return null

        val modelNames = mutableMapOf<Int, StringBuilder>()
        val models = index.optJSONArray(2)
        val modelVideos = index.optJSONArray(MODEL_VIDEOS)
        if (models != null && modelVideos != null) {
            for (i in 0 until models.length()) {
                val name = string(models.opt(i))
                if (name.isBlank()) continue
                val videos = modelVideos.optJSONArray(i) ?: continue
                for (j in 0 until videos.length()) {
                    val position = videos.optInt(j, -1)
                    if (position in 0 until actualTitles.length())
                        modelNames.getOrPut(position) { StringBuilder() }.append(' ').append(name)
                }
            }
        }

        // Some versions publish additional parallel columns with canonical links or covers.
        fun column(predicate: (String) -> Boolean): JSONArray? {
            for (slot in 2 until index.length()) {
                if (slot == MODEL_VIDEOS && modelNames.isNotEmpty()) continue
                if (slot == 2 && modelNames.isNotEmpty()) continue
                val values = index.optJSONArray(slot) ?: continue
                if (values.length() != actualTitles.length() || values.length() == 0) continue
                val sample = (0 until minOf(values.length(), 20)).map { string(values.opt(it)) }
                if (sample.count(predicate) > sample.size / 2) return values
            }
            return null
        }
        val links = column { it.startsWith("/video/") || it.contains("/video/") && it.startsWith("http") }
        val images =
            column {
                Regex("""(?i)\.(?:webp|jpe?g|png)(?:\?.*)?$""").containsMatchIn(it)
            }

        for (i in 0 until actualTitles.length()) {
            val original = string(actualIds.opt(i))
            val link = links?.let { string(it.opt(i)) }.orEmpty()
            val address = if (videoUrl(base, link) != null) link else original
            add(
                actualTitles.opt(i),
                address,
                images?.let { string(it.opt(i)) },
                modelNames[i]?.toString().orEmpty(),
            )
        }
        return result.takeIf { it.isNotEmpty() || actualTitles.length() == 0 }
    }

    fun matcher(query: String): (String) -> Boolean {
        fun normalize(value: String) =
            Metadata.clean(value).lowercase(Locale.ROOT).replace('ё', 'е')
        val term = normalize(query)
        val russian = SearchListingEvidence.bdsmPornTitleMatcher(term)
        val words = Regex("""[\p{L}\p{N}]+""")
        val wanted = words.findAll(term).map { it.value }.toList()
        return { value ->
            val text = normalize(value)
            if (term.isEmpty()) false
            else if (text.contains(term) || russian(text)) true
            else {
                val titleWords = words.findAll(text).map { it.value }.toList()
                wanted.isNotEmpty() &&
                    wanted.all { word ->
                        titleWords.any { title ->
                            title.startsWith(word) && (word.length >= 3 || title == word)
                        }
                    }
            }
        }
    }

    fun checkDocument(document: Document) {
        if (document.attr("data-response-code") == "403")
            throw ErrorLoadingException(ACCESS_MESSAGE)
        val title = document.title().trim().lowercase(Locale.ROOT)
        val challenge =
            document.selectFirst(
                "#challenge-form, #challenge-running, #challenge-stage, #cf-challenge-running, " +
                    "#cf-error-details, .cf-error-details, [id^=cf-chl], [class*=cf-chl]"
            ) != null ||
                title.startsWith("just a moment") ||
                title in
                    setOf(
                        "один момент...",
                        "один момент…",
                        "attention required! | cloudflare",
                    ) ||
                document.select("script").any {
                    val script = it.data() + " " + it.attr("src")
                    script.contains("_cf_chl_opt") ||
                        script.contains("cf_chl_opt") ||
                        script.contains("cf-chl-") ||
                        Regex("""/cdn-cgi/challenge-platform/(?:h/[a-z]/)?orchestrate/""")
                            .containsMatchIn(script)
                }
        if (challenge) throw ErrorLoadingException(ACCESS_MESSAGE)
    }

    fun checkText(text: String) {
        val trimmed = text.trimStart()
        if (
            trimmed.startsWith("<") ||
                trimmed.contains("_cf_chl_opt") ||
                trimmed.contains("cf-chl-")
        )
            checkDocument(Jsoup.parse(text))
    }

    const val ACCESS_MESSAGE =
        "BDSM-Porn.cc: Cloudflare — открой сайт в приложении, чтобы пройти проверку и повторить поиск."

    fun isAccessError(error: Throwable): Boolean {
        var current: Throwable? = error
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        while (current != null && seen.add(current)) {
            if (current.message == ACCESS_MESSAGE) return true
            if (current.message.orEmpty().startsWith("HTTP 403")) return true
            if (current is Exception && Network.accessDenied(current)) return true
            current = current.cause
        }
        return false
    }

    fun accessError(cause: Throwable? = null): ErrorLoadingException =
        ErrorLoadingException(ACCESS_MESSAGE).apply { if (cause != null) initCause(cause) }
}
