package com.cloudextensions.russian

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Collections
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

private const val LISTING_LIMIT = 4096
private const val MIN_TOKEN_LENGTH = 40
private const val MAX_TOKEN_LENGTH = 4_096
private const val SCAN_LIMIT = 80
private const val TRAILER_BYTES = 7
private const val BYTE_MASK = 0xff
private const val STRING_MARKER = 0xd9
private const val MIN_ADDRESS_LENGTH = 12
private const val MIN_TITLE_WORDS = 3
private const val MIN_MATCH_WORDS = 4
private const val BROKEN_LIMIT = 256
private const val RECORD_LIMIT = 1024
private const val MAX_TAG_LENGTH = 100
private const val MIN_TAG_LENGTH = 3
private const val POSTER_TTL_NS = 180_000_000_000L
private const val MIN_TITLE_SPACES = 4
private const val MIN_MATCH_TAGS = 3
private const val MIN_KEY_WORDS = 3
private const val MIN_WIDTH = 96
private const val MIN_HEIGHT = 54
private const val THUMBNAIL_BONUS = 10
private const val TARGET_HEIGHT = 480
private const val HEX_BASE = 16
private const val MATCH_PREFIX = 5
private const val MAX_JSON_DEPTH = 12
private const val YEAR_DIGITS = 4
private const val MIN_YEAR = 1900
private const val MAX_YEAR = 2100
private const val SECONDS_PER_DAY = 86400
private const val MINUTE_GROUP = 3
private const val SECOND_GROUP = 4
private const val CLOCK_FIELDS = 3
private const val SECONDS_PER_HOUR = 3600
private const val MINUTES_PER_HOUR = 60
private const val SECONDS_PER_MINUTE = 60

/** Parses source fields only. Never derives tags from title words or a description from a URL. */
object Metadata {
    private data class CachedTitle(val text: String, val fromDetail: Boolean)

    private val titles = BoundedMap<String, MutableMap<String, CachedTitle>>(RECORD_LIMIT)
    private val russianTitle = Regex("[А-Яа-яЁё]")
    private val unavailableTitle =
        Regex(
            "(?iu)^(?:video (?:is )?(?:not found|unavailable|deleted)|unavailable video|" +
                "недоступное видео|видео недоступно|видео не найдено)[.!…]*$"
        )
    private val genericDetailTitle =
        Regex(
            "(?iu)^(?:video|watch video|watch online|loading|404|not found|видео|смотреть онлайн)[.!…]*$"
        )

    fun usableDetailTitle(value: String): Boolean =
        sourceValue(value) &&
            !unavailableTitle.matches(clean(value)) &&
            !genericDetailTitle.matches(clean(value))

    private data class CachedPoster(val url: String, val savedAtNanos: Long)

    private val posters =
        Collections.synchronizedMap(BoundedMap<String, CachedPoster>(RECORD_LIMIT))
    private val durations =
        Collections.synchronizedMap(BoundedMap<String, String>(LISTING_LIMIT))

    fun rememberDuration(url: String, clock: String) {
        if (clock.isNotBlank()) durations[videoKey(url)] = clock
    }

    private val cardClock = Regex("""(?:[0-9]{1,2}:)?[0-9]{1,3}:[0-9]{2}""")

    /** Sites write the length on the picture, but every one of them in another element. */
    fun rememberDuration(url: String, card: Element) {
        val clock =
            card.allElements
                .firstOrNull { cardClock.matches(it.ownText().trim()) }
                ?.ownText()
                .orEmpty()
        rememberDuration(url, timing(clock))
    }

    fun listedDuration(url: String): String = durations[videoKey(url)].orEmpty()

    private val streakListingKeys =
        Collections.synchronizedMap(BoundedMap<String, String>(RECORD_LIMIT))
    private val tubeListingKeys =
        Collections.synchronizedMap(BoundedMap<String, String>(LISTING_LIMIT))
    private val tubeClipKeys =
        Collections.synchronizedMap(BoundedMap<String, String>(LISTING_LIMIT))
    private val hcListingKeys =
        Collections.synchronizedMap(BoundedMap<String, String>(LISTING_LIMIT))
    private val listingReuploads =
        Collections.synchronizedMap(BoundedMap<String, String>(LISTING_LIMIT))
    private val tubeErrorPrefix =
        Regex("""(?iu)^(?:видео недоступно|video (?:is )?unavailable)(?:[\s:!.–—-]+|$)""")
    private val hcPosterKeys = Collections.synchronizedMap(BoundedMap<String, String>(RECORD_LIMIT))
    private val hcLocalPoster = Regex("""^/vthumbs/(\d+)/[^/]+$""")
    private const val HC_PHRASE_WORDS = 4
    private val hcSourcePoster = Regex("""^/media/videos/tmb/(\d+)/[^/]+$""")
    private val hcClock = Regex("""(?:[0-9]+:)?[0-9]{1,2}:[0-9]{2}""")
    private val tubeClock = Regex("""(?:[0-9]+:)?[0-9]{1,2}:[0-9]{2}""")
    private val tubePublicId = Regex("[A-Za-z0-9]{6,32}")

    fun catalogueKey(source: String?, url: String): String =
        when (source) {
            "TubeBDSM" -> tubeListingKeys[url] ?: tubeDestinationKey(url)
            "HcBDSMX" -> hcListingKeys[videoKey(url)]
            else -> null
        } ?: videoKey(url)

    internal fun catalogueKeys(source: String?, url: String): Set<String> {
        val key = catalogueKey(source, url)
        val reupload = listingReuploadKey(source, url)
        return when (source) {
            "TubeBDSM" -> setOfNotNull(key, videoKey(url), reupload, tubeClipKeys[url])
            "HcBDSMX" -> {
                val keys = setOfNotNull(key, videoKey(url), reupload, hcPosterKeys[videoKey(url)])
                if (!key.startsWith("hcbdsm:clip:")) return keys
                val words = key.substringAfter("hcbdsm:clip:").substringAfterLast(':').split(' ')
                val prefix = key.substringBeforeLast(':')
                // Retitled copies sometimes insert one adjective inside the same phrase.
                val phrases =
                    words.windowed(HC_PHRASE_WORDS) +
                        words.windowed(HC_PHRASE_WORDS + 1).flatMap { window ->
                            (1 until window.lastIndex).map { skip ->
                                window.filterIndexed { index, _ -> index != skip }
                            }
                        }
                keys +
                    phrases
                        .filter { phrase ->
                            phrase.count { it.length > 2 } >= 2 &&
                                phrase.none { it.all(Char::isDigit) }
                        }
                        .map { "$prefix:phrase:${it.joinToString(" ")}" }
            }
            else -> setOfNotNull(key, reupload)
        }
    }

    private val tubeVideoPath = Regex("""^/videos?/(\d+)(?:/|$)""")

    fun tubeOutboundDestination(url: String): okhttp3.HttpUrl? {
        val buffer =
            url.toHttpUrlOrNull()
                ?.takeIf {
                    it.host.removePrefix("www.") == "tubebdsm.com" && it.encodedPath == "/out/"
                }
                ?.queryParameter("l")
                ?.takeIf { it.length in MIN_TOKEN_LENGTH..MAX_TOKEN_LENGTH }
                ?.decodeBase64() ?: return null
        // The redirect record includes a length-prefixed destination followed by feed-specific
        // fields.
        val scanEnd = minOf(SCAN_LIMIT, buffer.size - TRAILER_BYTES)
        return (1 until scanEnd).firstNotNullOfOrNull { index ->
            val size = buffer[index].toInt() and BYTE_MASK
            if (
                (buffer[index - 1].toInt() and BYTE_MASK) != STRING_MARKER ||
                    size !in MIN_ADDRESS_LENGTH..(buffer.size - index - 1)
            )
                return@firstNotNullOfOrNull null
            val value = buffer.substring(index + 1, index + 1 + size).utf8()
            if (value.any { it.isWhitespace() || it.isISOControl() })
                return@firstNotNullOfOrNull null
            value.toHttpUrlOrNull()
        }
    }

    private fun tubeDestinationKey(url: String): String? {
        val address = url.toHttpUrlOrNull() ?: return null
        val destination =
            if (address.host.removePrefix("www.") == "tubebdsm.com") {
                tubeOutboundDestination(url) ?: return null
            } else address
        val host = destination.host.removePrefix("www.")
        if (host == "tubebdsm.com") return null
        val video = tubeVideoPath.find(destination.encodedPath)?.groupValues?.get(1)
        return "tubebdsm:original:" +
            (video?.let { "$host/video/$it" } ?: videoKey(destination.toString()))
    }

    private fun tubeDuration(card: Element): String =
        card
            .selectFirst(".item-meta-container .badge:not(.rating-badge)")
            ?.text()
            ?.substringAfterLast('/')
            ?.let { tubeClock.find(it)?.value }
            ?.let(::timing)
            .orEmpty()

    private fun rememberTubeKey(card: Element, url: String, title: String, duration: String) {
        val partner = card.selectFirst("a.item-source")?.text()?.lowercase(Locale.ROOT).orEmpty()
        val label = title.lowercase(Locale.ROOT)
        val key =
            tubeDestinationKey(url)
                ?: when {
                    duration.isNotBlank() &&
                        !isTruncatedTitle(title) &&
                        titleWord.findAll(label).take(MIN_TITLE_WORDS).count() == MIN_TITLE_WORDS ->
                        "tubebdsm:clip:$duration:$label"
                    duration.isNotBlank() && partner.isNotBlank() && !isTruncatedTitle(title) ->
                        "tubebdsm:partner:$partner:$duration:$label"
                    else ->
                        card.attr("data-public-id").takeIf(tubePublicId::matches)?.let {
                            "tubebdsm:id:$it"
                        }
                }
        if (key != null) tubeListingKeys[url] = key
        val originalTitle = localizedTitle(card, "en").orEmpty().ifBlank { title }
        val words =
            titleWord.findAll(originalTitle.lowercase(Locale.ROOT)).map { it.value }.toList()
        if (
            duration.isNotBlank() &&
                words.size >= MIN_MATCH_WORDS &&
                !isTruncatedTitle(originalTitle)
        ) {
            tubeClipKeys[url] = "tubebdsm:mirror:$duration:${words.joinToString(" ")}"
        }
    }

    private val streakStudioPrefix = Regex("""(?i)^sex\s+and\s+submission\s*[-–—:]\s*""")
    private val titleWord = Regex("""[\p{L}\p{N}]+""")
    private val listedTags =
        Collections.synchronizedMap(BoundedMap<String, List<String>>(RECORD_LIMIT))
    private val stopTag =
        Regex(
            "(?iu)^(?:ра|для|и|а|но|на|по|из|от|до|за|со|во|ко|об|не|ни|же|бы|ли|то|мы|вы|он|" +
                "что|это|как|при|the|and|for|with|from|of|to|in|on|an?|home|" +
                "главная|tags|теги|categories|категории|all videos|все видео|(?:free |hd )?porn(?: " +
                "videos?)?|порно(?: видео)?|xxx|hd|sd|[48]k|[0-9]{3,4}p)$"
        )
    private val shortTag = Regex("[A-Za-z0-9А-Яа-яЁёІіЇїЄєҐґ\\u3040-\\u30ff\\u3400-\\u9fff]{2}")
    private val promo =
        Regex(
            "(?iu)(?:смотрите (?:у нас|онлайн|бесплатно)|смотреть (?:онлайн|бесплатно)|бесплатные " +
                "порно видео|watch (?:online|for free)|free porn videos|best porn site)"
        )
    private val whitespace = Regex("\\s+")
    private val minuteSecondClock = Regex("""(?i)([0-9]+)\s*m\s*:?\s*([0-5]?[0-9])\s*s""")
    private val truncated = Regex("(?:…|\\.\\.\\.)$")
    private val placeholderPath =
        Regex(
            "(?i)/(?:flags?|logos?|avatars?|icons?)/|/(?:logo|favicon|spacer|blank|transparent|" +
                "placeholder|loading)(?:[_.][^/]*)?$"
        )
    private val badgeClass = Regex("(?i)(?:flag|logo|avatar|icon|badge)")
    private val thumbnailClass = Regex("(?i)(thumb|poster|video-img|card__image|widescreen)")
    private val emptyMessage =
        Regex(
            "(?iu)(?:ничего не найдено|ничего не нашлось|нет результатов|no (?:results|videos|" +
                "matches|posts)(?: found)?|nothing found|0 результатов)"
        )
    private const val tagSelector =
        ".tags .tags-list a, .tags-list.single-vide a, .video-info #tab1 .tags-outer a, " +
            "#video-info-tags li.vit-tag a, #video-info-tags li.vit-category a, .tag-list li a, " +
            ".video-tags-list a.is-keyword, .video-taxonomy .tax-tags a, .video-taxonomy " +
            ".tax-feature-tags a, .video-tags a, .video_tags a, #video-tags a, #tags a, .tagsbox a," +
            " #tab_video_info .item a[href*=/tag], #tab_video_info .item a[href*=/categor], " +
            ".item_info a[href*=/tag/], .item_info a[href*=/category/], .video-info a[rel=tag], " +
            ".video-info .tags a, .video-info .categories a, .video-details .tags a, " +
            ".video-details .categories a, .video-links a[rel=tag], .video-taxonomy " +
            ".tax-categories a, [itemprop=genre]"

    fun sourceValue(raw: String?): Boolean =
        !raw.isNullOrBlank() && raw.trim().lowercase(Locale.ROOT) !in setOf("null", "undefined")

    fun description(raw: String?, title: String): String {
        val value = clean(raw)
        if (
            !sourceValue(value) ||
                value.trimEnd('.', '!', '?').equals(title.trimEnd('.', '!', '?'), true)
        )
            return ""
        val boilerplate =
            Regex(
                "(?iu)(?:watch .+ on [\\p{L}\\d.-]+|смотр(?:и|еть|ите) .+ (?:на|в) .+|free porn video|" +
                    "бесплатн[а-яё]* порно|subscribe|sign up|register (?:now|for)|download (?:now|for " +
                    "free)|visit (?:our|the) site|лучший порно|подписывай|зарегистрируй)"
            )
        if (boilerplate.containsMatchIn(value) || value.equals("Video $title HQ Mp4", true))
            return ""
        if (!promo.containsMatchIn(value)) return value
        return value
            .split(Regex("(?<=[.!?])\\s+|[\\r\\n]+"))
            .filter {
                it.isNotBlank() &&
                    !promo.containsMatchIn(it) &&
                    !it.trimEnd('.', '!', '?').equals(title.trimEnd('.', '!', '?'), true)
            }
            .joinToString(" ")
    }

    fun tag(raw: String): String? =
        clean(raw).takeIf {
            sourceValue(it) &&
                it.length <= MAX_TAG_LENGTH &&
                (it.length >= MIN_TAG_LENGTH || shortTag.matches(it)) &&
                !stopTag.matches(it)
        }

    fun alias(from: String, to: String) {
        val a = videoKey(from)
        val b = videoKey(to)
        if (a != b)
            synchronized(titles) {
                titles[a]?.let { aliases ->
                    val target = titles.getOrPut(b) { mutableMapOf() }
                    for ((language, title) in aliases) target.putIfAbsent(language, title)
                }
            }
        synchronized(posters) { posters[a]?.let { posters[b] = it } }
        durations[a]?.let { durations[b] = it }
    }

    fun imageUrl(base: String, raw: String?): String? =
        raw?.trim()
            ?.takeUnless {
                it.isBlank() || it.lowercase(Locale.ROOT) in setOf("null", "undefined", "false")
            }
            ?.let { absolute(base, it.replace("\\/", "/").replace("&amp;", "&")) }
            ?.takeUnless {
                val path = java.net.URI(it).path.orEmpty().lowercase(Locale.ROOT)
                path.endsWith(".svg") ||
                    path.endsWith("/null") ||
                    path.endsWith("/undefined") ||
                    placeholderPath.containsMatchIn(path)
            }

    /** An address may have commas itself, like "/s(w:526,h:298)/1.jpg 1x" */
    private val pictureSeparator = Regex("""(?<=\s[0-9.]{1,7}[wx]),|,\s+""")

    private val brokenPosters =
        Collections.synchronizedMap(BoundedMap<String, Boolean>(BROKEN_LIMIT))

    /** The picture of a list does not open, the one on the page of the video may */
    fun rejectPoster(url: String, poster: String) {
        brokenPosters[poster] = true
        val key = videoKey(url)
        synchronized(posters) { if (posters[key]?.url == poster) posters.remove(key) }
    }

    fun rememberPoster(url: String, raw: String?): String? {
        val key = videoKey(url)
        val valid =
            imageUrl(url, raw)?.takeIf { it !in brokenPosters } ?: return posters[key]?.url
        posters[key] = CachedPoster(valid, System.nanoTime())
        return valid
    }

    fun savedPoster(url: String): String? =
        posters[videoKey(url)]?.takeIf { System.nanoTime() - it.savedAtNanos < POSTER_TTL_NS }?.url

    fun choosePoster(url: String, vararg candidates: String?): String? =
        savedPoster(url)
            ?: candidates
                .firstNotNullOfOrNull { raw ->
                    imageUrl(url, raw)?.takeIf { it !in brokenPosters }
                }
                ?.also { rememberPoster(url, it) }
            ?: posters[videoKey(url)]?.url

    fun clean(value: String?): String {
        var text = value.orEmpty()
        if ('&' in text) {
            repeat(2) {
                val decoded = Parser.unescapeEntities(text, false)
                if (decoded == text) return@repeat
                text = decoded
                if ('&' !in text) return@repeat
            }
        }
        return text.replace('\u00a0', ' ').replace(whitespace, " ").trim()
    }

    private fun value(e: Element?): String =
        e?.let {
                listOf(it.attr("content"), it.attr("datetime"), it.text())
                    .firstOrNull(String::isNotBlank)
            }
            .orEmpty()

    internal fun isTruncatedTitle(title: String): Boolean = truncated.containsMatchIn(title.trim())

    internal fun cardTags(url: String): List<String> = listedTags[videoKey(url)].orEmpty()

    internal fun streakReuploadKey(url: String): String? = streakListingKeys[videoKey(url)]

    private fun listingVideoKey(source: String?, url: String): String =
        "$source:" +
            if (source == "NoodleMagazine") NoodleCatalogue.identity(url) else videoKey(url)

    internal fun listingReuploadKey(source: String?, url: String): String? =
        listingReuploads[listingVideoKey(source, url)]

    private fun rememberListingReupload(
        source: String,
        url: String,
        title: String,
        duration: String,
        tags: Collection<String>,
    ) {
        if (duration.isBlank()) return
        val titleKey = titleIdentity(title) ?: return
        val fingerprint =
            if (titleKey.count { it == ' ' } >= MIN_TITLE_SPACES) titleKey
            else {
                val tagKeys =
                    tags.mapNotNull(::tag).map { it.lowercase(Locale.ROOT) }.distinct().sorted()
                if (tagKeys.size < MIN_MATCH_TAGS) return
                "$titleKey:${tagKeys.joinToString("|")}"
            }
        listingReuploads.putIfAbsent(
            listingVideoKey(source, url),
            "$source:reupload:$duration:$fingerprint",
        )
    }

    internal fun hcHasDuration(url: String): Boolean =
        durations[videoKey(url)]?.isNotBlank() == true

    internal fun titleIdentity(title: String): String? {
        if (isTruncatedTitle(title)) return null
        val words = titleWord.findAll(title.lowercase(Locale.ROOT)).map { it.value }.toList()
        return words.joinToString(" ").takeIf { words.size >= MIN_KEY_WORDS }
    }

    fun title(
        url: String,
        candidates: List<String>,
        language: String = "",
        fromDetail: Boolean = false,
    ): String {
        val values =
            candidates.map(::clean).filter {
                sourceValue(it) &&
                    !unavailableTitle.matches(it) &&
                    (!fromDetail || !genericDetailTitle.matches(it))
            }
        val preferred =
            if (language == "ru") values.filter(russianTitle::containsMatchIn).ifEmpty { values }
            else values
        fun isExtension(full: String, prefix: String) =
            full.length > prefix.length &&
                full.startsWith(prefix.replace(truncated, "").trim(), ignoreCase = true)
        var candidate =
            preferred.firstOrNull { !isTruncatedTitle(it) } ?: preferred.firstOrNull().orEmpty()
        for (value in preferred) if (isExtension(value, candidate)) candidate = value