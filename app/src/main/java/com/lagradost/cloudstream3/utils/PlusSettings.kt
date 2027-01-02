package com.lagradost.cloudstream3.utils

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.home.CustomHome
import com.lagradost.cloudstream3.ui.home.CustomHomeRow
import com.lagradost.cloudstream3.ui.shorts.ShortsSourceSelection
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.ui.search.SearchConcurrency

/** Settings that only this fork has, the same keys are used in UIPreferences */
object PlusSettings {
    private const val RANDOM_KEY = "plus_random_on_home"
    private const val PLAN_KEY = "plus_plan_in_menu"
    private const val PLAY_KEY = "plus_play_at_once"
    private const val PLAY_HOME_KEY = "plus_play_at_once_home"
    private const val PLAY_SEARCH_KEY = "plus_play_at_once_search"
    private const val PLAY_PLUGIN_KEY = "plus_play_at_once_plugin"
    private const val PLAY_LIBRARY_KEY = "plus_play_at_once_library"
    private const val PLAY_RECOMMENDATIONS_KEY = "plus_play_at_once_recommendations"
    private const val PLAY_HISTORY_KEY = "plus_play_at_once_history"

    enum class PlayOnTapPlace {
        HOME, SEARCH, PLUGIN, LIBRARY, RECOMMENDATIONS, HISTORY
    }
    private const val ABOVE_1080_KEY = "plus_above_1080"
    private const val SHORTS_MIN_KEY = "plus_shorts_min_quality"
    private const val SHORTS_MAX_KEY = "plus_shorts_max_quality"
    private const val CAST_KEY = "plus_cast_button"
    private const val PARALLEL_KEY = "plus_search_parallel"
    private const val COMPACT_HISTORY_KEY = "plus_compact_history"
    private const val SINGLE_RESULTS_LAST_KEY = "plus_single_results_last"
    /** The plugins read it too */
    private const val DESCRIPTIONS_KEY = "plus_descriptions"
    private const val FIRST_RELATED_KEY = "plus_first_related"
    private const val CLASSIC_RECOMMENDATIONS_KEY = "plus_classic_recommendations"
    private const val DOWNLOADS_COLUMNS_KEY = "plus_downloads_columns"
    private const val DOWNLOADS_SORT_KEY = "plus_downloads_sort"
    private const val SITE_BROWSER_COLUMNS_KEY = "plus_site_browser_columns"
    private const val AUTO_DOWNLOAD_KEY = "plus_auto_download"
    private const val AUTO_SIZE_KEY = "plus_auto_download_size"
    private const val TESTS_KEY = "plus_tests_at_once"
    private const val TITLE_LINES_KEY = "plus_title_lines"
    private const val COLUMNS_KEY = "plus_home_columns2"

    private const val HOME_ORDER_KEY = "plus_home_order"
    private const val NAV_TABS_KEY = "plus_nav_tabs"
    private const val PAGE_CLIPS_KEY = "plus_page_clips"
    private const val CLIP_STOPPED_KEY = "plus_clip_stopped"
    private const val CLIP_POSITIONS_KEY = "plus_clip_positions"
    private const val MAX_CLIPS = 200
    private const val CLIPS_KEY = "plus_card_clips"
    private const val SHORTS_MINUTES_KEY = "plus_shorts_minutes"
    private const val SHORTS_SECONDS_KEY = "plus_shorts_seconds"
    private const val SHORTS_MIXED_KEY = "plus_shorts_mixed"
    private const val SHORTS_VERTICAL_KEY = "plus_shorts_vertical"
    private const val STRICT_TAG_BLOCKING_KEY = "plus_strict_tag_blocking"
    private const val SHORTS_TIME_KEY = "plus_shorts_time"
    private const val SHORTS_WATCHED_KEY = "plus_shorts_watched"
    private const val SHORTS_SITES_KEY = "plus_shorts_sites"
    private const val SHORTS_FILTERS_KEY = "plus_shorts_filters"
    private const val SHORTS_FILTER_SITES_KEY = "plus_shorts_filter_sites"
    private const val SHORTS_GENRES_KEY = "plus_shorts_genres_"
    private const val SHORTS_ADS_KEY = "plus_shorts_ads"
    private const val SHORTS_LAST_KEY = "plus_shorts_last"
    private const val WATCH_TYPES_KEY = "plus_watch_types"
    private const val PROFILED_KEY = "plus_profiled"
    private const val LAST_TAB_KEY = "plus_last_tab"
    private const val SHORTS_CATEGORIES_KEY = "plus_shorts_categories"

    private val preferences
        get() = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    /** True while navigating from Shorts/TikTok to a video card (consumed by ResultFragmentPhone) */
    @Volatile
    var openedFromShorts: Boolean = false

    /** Shorts double-tap seek step in seconds (left = -N, right = +N, default 5) */
    var shortsDoubleTapSeekSeconds: Int
        get() = (preferences?.getInt("plus_shorts_double_tap_seek", 5) ?: 5).coerceIn(1, 30)
        set(value) {
            preferences?.edit { putInt("plus_shorts_double_tap_seek", value.coerceIn(1, 30)) }
        }

    /** Global minimum Shorts video length in seconds (0 = any) */
    var shortsMinSeconds: Int
        get() = preferences?.getInt("plus_shorts_min_seconds", 0) ?: 0
        set(value) {
            preferences?.edit { putInt("plus_shorts_min_seconds", value.coerceAtLeast(0)) }
        }

    fun shortsOverrideMinSeconds(plugin: String): Int? =
        if (preferences?.contains("plus_shorts_min_seconds_$plugin") == true)
            preferences?.getInt("plus_shorts_min_seconds_$plugin", 0)
        else null

    fun setShortsOverrideMinSeconds(plugin: String, value: Int?) {
        preferences?.edit {
            if (value == null) remove("plus_shorts_min_seconds_$plugin")
            else putInt("plus_shorts_min_seconds_$plugin", value.coerceAtLeast(0))
        }
    }

    /** Per-plugin manually added custom Shorts tags */
    fun shortsCustomTags(plugin: String): Set<String> =
        preferences?.getStringSet("plus_shorts_custom_tags_$plugin", emptySet())?.toSet().orEmpty()

    fun addShortsCustomTag(plugin: String, tag: String) {
        val clean = tag.trim().removePrefix("#").trim()
        if (clean.isEmpty()) return
        val next = shortsCustomTags(plugin).toMutableSet()
        next.add(clean)
        preferences?.edit { putStringSet("plus_shorts_custom_tags_$plugin", next) }
        com.lagradost.cloudstream3.ui.shorts.ShortsShared.invalidateGlobalTags()
    }

    fun setShortsCustomTags(plugin: String, tags: Collection<String>) {
        val clean = tags.map { it.trim().removePrefix("#").trim() }.filter { it.isNotEmpty() }.toSet()
        preferences?.edit {
            if (clean.isEmpty()) remove("plus_shorts_custom_tags_$plugin")
            else putStringSet("plus_shorts_custom_tags_$plugin", clean)
        }
        com.lagradost.cloudstream3.ui.shorts.ShortsShared.invalidateGlobalTags()
    }

    /** Global manually added custom priority ("good") tags shared across all plugins */
    var sharedShortsCustomTags: List<String>
        get() = getList("plus_shared_shorts_custom_tags").orEmpty()
        set(value) {
            val clean = value.map { it.trim().removePrefix("#").trim() }.filter { it.isNotEmpty() }.distinct()
            if (clean.isEmpty()) preferences?.edit { remove("plus_shared_shorts_custom_tags") }
            else setList("plus_shared_shorts_custom_tags", clean)
            com.lagradost.cloudstream3.ui.shorts.ShortsShared.invalidateGlobalTags()
        }

    /** Ordered list of pinned global tags (#1 = index 0, #2 = index 1, ...) */
    var sharedShortsPinnedTags: List<String>
        get() = getList("plus_shared_shorts_pinned_tags").orEmpty()
        set(value) {
            val clean = value.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (clean.isEmpty()) preferences?.edit { remove("plus_shared_shorts_pinned_tags") }
            else setList("plus_shared_shorts_pinned_tags", clean)
        }

    /** Ordered list of pinned per-plugin tags (#1 = index 0, #2 = index 1, ...) */
    fun shortsPinnedTags(plugin: String): List<String> =
        getList("plus_shorts_pinned_tags_$plugin").orEmpty()

    fun setShortsPinnedTags(plugin: String, tags: List<String>) {
        val clean = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) preferences?.edit { remove("plus_shorts_pinned_tags_$plugin") }
        else setList("plus_shorts_pinned_tags_$plugin", clean)
    }

    /** Shared blocked common Shorts tags (normalized keys) across all Shorts plugins */
    var sharedShortsBlockedTags: Set<String>
        get() = preferences?.getStringSet("plus_shared_shorts_blocked_tags", emptySet())?.toSet().orEmpty()
        set(value) {
            preferences?.edit {
                if (value.isEmpty()) remove("plus_shared_shorts_blocked_tags")
                else putStringSet("plus_shared_shorts_blocked_tags", value.toSet())
            }
        }

    /** Per-plugin blocked Shorts tags/categories (red 2nd-tap state in chip picker) */
    fun shortsBlockedTags(plugin: String): Set<String> =
        preferences?.getStringSet("plus_shorts_blocked_tags_$plugin", emptySet())?.toSet().orEmpty()

    fun setShortsBlockedTags(plugin: String, tags: Set<String>) {
        preferences?.edit {
            if (tags.isEmpty()) remove("plus_shorts_blocked_tags_$plugin")
            else putStringSet("plus_shorts_blocked_tags_$plugin", tags.toSet())
        }
    }

    /** Per-plugin Search engagement: number of video cards opened from this plugin */
    fun pluginOpenCount(plugin: String): Int =
        preferences?.getInt("plus_plugin_opens_$plugin", 0) ?: 0

    fun recordPluginOpen(plugin: String) {
        if (plugin.isBlank()) return
        val next = (pluginOpenCount(plugin) + 1).coerceAtMost(100_000)
        preferences?.edit { putInt("plus_plugin_opens_$plugin", next) }
    }

    /** Per-plugin exponential moving average search latency in ms (0 = unknown) */
    fun pluginAvgLatencyMs(plugin: String): Int =
        preferences?.getInt("plus_plugin_latency_$plugin", 0) ?: 0

    fun recordPluginLatency(plugin: String, elapsedMs: Long) {
        if (plugin.isBlank() || elapsedMs <= 0L) return
        val clamped = elapsedMs.coerceIn(50L, 30_000L).toInt()
        val prev = pluginAvgLatencyMs(plugin)
        val ema = if (prev <= 0) clamped else ((prev * 7 + clamped * 3) / 10)
        preferences?.edit { putInt("plus_plugin_latency_$plugin", ema) }
    }

    /** Composite smart Search ranking score favoring frequently opened + faster plugins */
    fun pluginSmartScore(plugin: String): Double {
        val opens = pluginOpenCount(plugin).coerceAtMost(500)
        val lat = pluginAvgLatencyMs(plugin)
        val speedBonus = if (lat <= 0) 0.0 else (20_000 - lat.coerceIn(200, 20_000)) / 2_000.0
        return opens * 4.0 + speedBonus
    }

    /** Default TikTok/Shorts source frequency priority. Existing saved preferences remain unchanged. */
    const val DEFAULT_FEED_WEIGHT = 3

    /** Global default TikTok/Shorts feed frequency priority (1..10), inherited by plugins without an override. */
    var sharedFeedWeight: Int
        get() = (preferences?.getInt("plus_shared_feed_weight", DEFAULT_FEED_WEIGHT)
            ?: DEFAULT_FEED_WEIGHT).coerceIn(1, 10)
        set(value) {
            preferences?.edit { putInt("plus_shared_feed_weight", value.coerceIn(1, 10)) }
        }

    /** Per-plugin TikTok/Shorts feed frequency priority (1..10, inherits sharedFeedWeight if not overridden) */
    fun feedWeight(plugin: String): Int {
        val prefs = preferences ?: return sharedFeedWeight
        val key = "plus_feed_weight_$plugin"
        return if (prefs.contains(key)) prefs.getInt(key, sharedFeedWeight).coerceIn(1, 10)
        else sharedFeedWeight
    }

    fun setFeedWeight(plugin: String, value: Int) {
        preferences?.edit { putInt("plus_feed_weight_$plugin", value.coerceIn(1, 10)) }
    }

    fun setFeedWeightOverride(plugin: String, value: Int?) {
        preferences?.edit {
            if (value == null) remove("plus_feed_weight_$plugin")
            else putInt("plus_feed_weight_$plugin", value.coerceIn(1, 10))
        }
    }

    /** IDs downloaded automatically (capped at 100 active downloads) */
    var autoDownloadedIds: Set<Int>
        get() = getList("plus_auto_downloaded_ids")?.mapNotNull { it.toIntOrNull() }?.toSet().orEmpty()
        set(value) = setList("plus_auto_downloaded_ids", value.map { it.toString() })

    /** Timestamped log of auto-downloaded IDs (id -> epochMs) for FIFO rotation; never includes manual downloads */
    var autoDownloadedLog: LinkedHashMap<Int, Long>
        get() {
            val map = LinkedHashMap<Int, Long>()
            val raw = getList("plus_auto_downloaded_log").orEmpty()
            for (entry in raw) {
                val parts = entry.split(":")
                val id = parts.getOrNull(0)?.toIntOrNull() ?: continue
                val ts = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                map[id] = ts
            }
            val now = System.currentTimeMillis()
            for (legacyId in autoDownloadedIds) {
                if (legacyId !in map) map[legacyId] = now
            }
            return map
        }
        set(value) {
            val sorted = value.entries.sortedBy { it.value }
            setList("plus_auto_downloaded_log", sorted.map { "${it.key}:${it.value}" })
            autoDownloadedIds = value.keys
        }

    fun recordAutoDownload(id: Int) {
        val log = autoDownloadedLog
        log[id] = System.currentTimeMillis()
        autoDownloadedLog = log
    }

    fun removeAutoDownloadIds(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        val log = autoDownloadedLog
        ids.forEach { log.remove(it) }
        autoDownloadedLog = log
    }

    /** Random videos at the top of the homepage */
    var randomOnHome: Boolean
        get() = preferences?.getBoolean(RANDOM_KEY, false) ?: false
        set(value) {
            preferences?.edit { putBoolean(RANDOM_KEY, value) }
        }

    /** The small menu of a card also has the list of what to watch later */
    val planInMenu: Boolean
        get() = preferences?.getBoolean(PLAN_KEY, true) ?: true

    /** Touching a card starts the video without showing its page */
    val playAtOnce: Boolean
        get() = preferences?.getBoolean(PLAY_KEY, false) ?: false

    fun shouldPlayAtOnce(place: PlayOnTapPlace): Boolean {
        val prefs = preferences ?: return false
        return resolvePlayAtOnce(place) { key, default -> prefs.getBoolean(key, default) }
    }

    internal fun resolvePlayAtOnce(
        place: PlayOnTapPlace, get: (String, Boolean) -> Boolean
    ): Boolean {
        if (!get(PLAY_KEY, false)) return false
        return when (place) {
            PlayOnTapPlace.HOME -> get(PLAY_HOME_KEY, true)
            PlayOnTapPlace.SEARCH -> get(PLAY_SEARCH_KEY, true)
            PlayOnTapPlace.PLUGIN -> get(PLAY_PLUGIN_KEY, true)
            PlayOnTapPlace.LIBRARY -> get(PLAY_LIBRARY_KEY, false)
            PlayOnTapPlace.RECOMMENDATIONS -> get(PLAY_RECOMMENDATIONS_KEY, true)
            PlayOnTapPlace.HISTORY -> get(PLAY_HISTORY_KEY, false)
        }
    }

    internal fun playActionFor(
        place: PlayOnTapPlace, isPhone: Boolean, get: (String, Boolean) -> Boolean
    ): Int = if (isPhone && resolvePlayAtOnce(place, get))
        com.lagradost.cloudstream3.ui.result.START_ACTION_PLAY else 0

    fun playActionFor(place: PlayOnTapPlace, isPhone: Boolean): Int =
        if (isPhone && shouldPlayAtOnce(place))
            com.lagradost.cloudstream3.ui.result.START_ACTION_PLAY else 0

    /** Videos may have more than 1080p */
    val above1080: Boolean
        get() = preferences?.getBoolean(ABOVE_1080_KEY, false) ?: false

    /** Lowest quality in the feed, 0 for any */
    var shortsMinQuality: Int
        get() = preferences?.getInt(SHORTS_MIN_KEY, 0) ?: 0
        set(value) {
            preferences?.edit { putInt(SHORTS_MIN_KEY, value) }
        }

    /** Highest quality in the feed, more than this starts slower and is hardly visible */
    var shortsMaxQuality: Int
        get() = (preferences?.getInt(SHORTS_MAX_KEY, 720) ?: 720)
            .coerceAtMost(if (above1080) Int.MAX_VALUE else QualityLimit.LIMIT)
        set(value) {
            preferences?.edit { putInt(SHORTS_MAX_KEY, value) }
        }

    /** Buttons to play on a TV */
    val castEnabled: Boolean
        get() = preferences?.getBoolean(CAST_KEY, false) ?: false

    /** Raw stored value: 0 means Auto, >= 1 is a manual override */
    val searchParallelRaw: Int
        get() = (preferences?.getInt(PARALLEL_KEY, SearchConcurrency.AUTO) ?: SearchConcurrency.AUTO).coerceAtLeast(0)

    /** How many sites are searched at the same time */
    val searchParallel: Int
        get() = SearchConcurrency.effective(searchParallelRaw)

    /** Plugins that found only one video are at the end of the search results */
    val singleResultsLast: Boolean
        get() = preferences?.getBoolean(SINGLE_RESULTS_LAST_KEY, true) ?: true

    /** The words of old searches next to each other and not one in every line */
    val compactHistory: Boolean
        get() = preferences?.getBoolean(COMPACT_HISTORY_KEY, false) ?: false

    const val FIRST_RELATED_AUTO = -2

    val firstRelatedAuto: Boolean
        get() = (preferences?.getInt(FIRST_RELATED_KEY, 0) ?: 0) == FIRST_RELATED_AUTO

    /** So many related videos are there when a page opens, all others only come while scrolling */
    val firstRelated: Int
        get() {
            val saved = preferences?.getInt(FIRST_RELATED_KEY, 0) ?: 0
            if (saved == FIRST_RELATED_AUTO) {
                val ctx = context ?: return 4
                if (com.lagradost.cloudstream3.ui.settings.Globals.isLayout(
                        com.lagradost.cloudstream3.ui.settings.Globals.TV)) return 4
                return com.lagradost.cloudstream3.ui.result.AutoRecommendations.count(ctx)
            }
            return saved.coerceIn(0, 50)
        }

    /** Plugins also read how many to prepare before a video is opened */
    fun publishRelatedCount(): Int {
        val count = firstRelated
        if (firstRelatedAuto && count > 0) {
            val prefs = preferences
            if (prefs != null && prefs.getInt("plus_first_related_auto", 0) != count)
                prefs.edit { putInt("plus_first_related_auto", count) }
        }
        return count
    }

    /** Columns of the recommendations on the video page, from its first frame */
    val relatedColumns: Int
        get() = (preferences?.getInt("plus_related_columns", 2) ?: 2).takeIf { it in 1..3 } ?: 2

    /** Small videos that are put in a list are downloaded */
    val autoDownload: Boolean
        get() = preferences?.getBoolean(AUTO_DOWNLOAD_KEY, true) ?: true

    /** The steps of the slider in megabytes, 10 at the beginning */
    val AUTO_SIZES = listOf(1, 2, 5, 10, 20, 50, 100, 200, 500)

    val autoDownloadMb: Int
        get() = AUTO_SIZES[(preferences?.getInt(AUTO_SIZE_KEY, 3) ?: 3).coerceIn(AUTO_SIZES.indices)]

    /** Nothing that is watched or searched is remembered */
    var incognito: Boolean
        get() = preferences?.getBoolean("plus_incognito_mode", false) ?: false
        set(value) {
            preferences?.edit { putBoolean("plus_incognito_mode", value) }
        }

    /** Links that are only known until the app is closed. Main thread. */
    private val secret = HashSet<String>()

    private fun keepSecret(url: String) {
        if (incognito) secret += url else secret -= url
    }

    /** The list of the recent apps does not show what is on screen */
    val hideInRecents: Boolean
        get() = preferences?.getBoolean("plus_hide_recents", true) ?: true

    /** Older phones can only do that together with forbidding screenshots */
    fun applyHideInRecents(activity: android.app.Activity) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            activity.setRecentsScreenshotEnabled(!hideInRecents)
        } else if (hideInRecents) {
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** Rows of tags on the page of a video, 0 for all of them */
    val tagRows: Int
        get() = preferences?.getInt("plus_tag_rows", 5) ?: 5

    /** The text below a video. Without it the plugins have less to load. */
    val descriptions: Boolean
        get() = preferences?.getBoolean(DESCRIPTIONS_KEY, false) ?: false

    /** How many plugins are tested at the same time */
    var testsAtOnce: Int
        get() = (preferences?.getInt(TESTS_KEY, 7) ?: 7).coerceAtLeast(1)
        set(value) {
            preferences?.edit { putInt(TESTS_KEY, value) }
        }

    /** Lines below the cards, 0 for no title */
    val titleLines: Int
        get() = (preferences?.getInt(TITLE_LINES_KEY, 3) ?: 3).coerceIn(0, 3)

    /** 0 until the user chooses how many columns the library has */
    var libraryColumns: Int
        get() = preferences?.getInt("plus_library_columns", 0) ?: 0
        set(value) {
            preferences?.edit { putInt("plus_library_columns", value) }
        }

    /** Columns when choosing a site for the homepage */
    var homeColumns: Int
        get() = (preferences?.getInt(COLUMNS_KEY, 3) ?: 3).coerceIn(1, 4)
        set(value) {
            preferences?.edit { putInt(COLUMNS_KEY, value) }
        }

    /** Sites when choosing the homepage, null until something was moved */
    var homeOrder: List<String>?
        get() = getList(HOME_ORDER_KEY)
        set(value) = setList(HOME_ORDER_KEY, value.orEmpty())

    /** Play the short clips of the sites on the cards */
    val cardClips: Boolean
        get() = preferences?.getBoolean(CLIPS_KEY, true) ?: true

    /** Play a part of the video without sound at the top of its page */
    /** Video page previews are always muted */
    val pageClips: Boolean
        get() = true

    /** Experimental: keep horizontal videos in portrait unless the user rotates manually */
    var openHorizontalVertically: Boolean
        get() = preferences?.getBoolean("plus_open_horizontal_vertically", false) ?: false
        set(value) {
            preferences?.edit { putBoolean("plus_open_horizontal_vertically", value) }
        }

    /** Classic CloudStream swipe-left right pane for recommendations (default on) */
    var classicRecommendations: Boolean
        get() = preferences?.getBoolean(CLASSIC_RECOMMENDATIONS_KEY, true) ?: true
        set(value) {
            preferences?.edit { putBoolean(CLASSIC_RECOMMENDATIONS_KEY, value) }
        }

    var downloadsColumns: Int
        get() = (preferences?.getInt(DOWNLOADS_COLUMNS_KEY, 1) ?: 1).coerceIn(1, 4)
        set(value) {
            preferences?.edit { putInt(DOWNLOADS_COLUMNS_KEY, value.coerceIn(1, 4)) }
        }

    var downloadsSort: Int
        get() = preferences?.getInt(DOWNLOADS_SORT_KEY, 0) ?: 0
        set(value) {
            preferences?.edit { putInt(DOWNLOADS_SORT_KEY, value) }
        }

    var siteBrowserColumns: Int
        get() = (preferences?.getInt(SITE_BROWSER_COLUMNS_KEY, 3) ?: 3).coerceIn(1, 6)
        set(value) {
            preferences?.edit { putInt(SITE_BROWSER_COLUMNS_KEY, value.coerceIn(1, 6)) }
        }

    /** Newline-separated plugin names in the order of the tiles on the empty Search screen. */
    var searchIdleSiteOrder: String
        get() = preferences?.getString("plus_search_idle_site_order", "") ?: ""
        set(value) {
            preferences?.edit { putString("plus_search_idle_site_order", value) }
        }

    var searchIdleColumns: Int
        get() = (preferences?.getInt("plus_search_idle_columns", 4) ?: 4).coerceIn(2, 6)
        set(value) {
            preferences?.edit { putInt("plus_search_idle_columns", value.coerceIn(2, 6)) }
        }

    /** Disk cache auto-limit in MB (0 = Unlimited, default 500 MB) */
    var diskCacheLimitMb: Int
        get() = preferences?.getInt("plus_disk_cache_limit_mb", 500) ?: 500
        set(value) {
            preferences?.edit { putInt("plus_disk_cache_limit_mb", value.coerceAtLeast(0)) }
        }

    /** It was stopped by a touch, so it does not begin on the next page either */
    var isClipStopped: Boolean
        get() = preferences?.getBoolean(CLIP_STOPPED_KEY, false) ?: false
        set(value) {
            preferences?.edit { putBoolean(CLIP_STOPPED_KEY, value) }
        }

    /** Where the clips on the pages were left, by the link of the page, the last one at the end.
     * Only used on the main thread. */
    val clipPositions: LinkedHashMap<String, Long> by lazy {
        val saved = LinkedHashMap<String, Long>()
        for (line in preferences?.getString(CLIP_POSITIONS_KEY, null).orEmpty().lines()) {
            val position = line.substringBefore(' ').toLongOrNull() ?: continue
            saved[line.substringAfter(' ')] = position
        }
        saved
    }

    fun rememberClip(url: String, positionMs: Long) {
        val all = clipPositions
        keepSecret(url)
        all.remove(url)
        all[url] = positionMs
        while (all.size > MAX_CLIPS) all.remove(all.keys.first())
        preferences?.edit {
            putString(CLIP_POSITIONS_KEY, all.entries.filter { it.key !in secret }
                .joinToString("\n") { "${it.value} ${it.key}" })
        }
    }

    private const val SHAPES_KEY = "plus_video_shapes"
    private const val MAX_SHAPES = 500

    /** If the video of a page is vertical, by its link, the last one at the end. Main thread. */
    private val shapes: LinkedHashMap<String, Boolean> by lazy {
        val saved = LinkedHashMap<String, Boolean>()
        for (line in preferences?.getString(SHAPES_KEY, null).orEmpty().lines()) {
            if (line.length > 2) saved[line.substring(2)] = line.startsWith("1")
        }
        saved
    }

    /** Of the video that the player is going to open, so it is turned the right way at once */
    var nextShape: Boolean? = null

    fun shapeOf(url: String): Boolean? = shapes[url]

    fun rememberShape(url: String, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val isVertical = height > width
        if (shapes[url] == isVertical) return
        keepSecret(url)
        shapes.remove(url)
        shapes[url] = isVertical
        while (shapes.size > MAX_SHAPES) shapes.remove(shapes.keys.first())
        preferences?.edit {
            putString(SHAPES_KEY, shapes.entries.filter { it.key !in secret }.joinToString("\n") {
                (if (it.value) "1 " else "0 ") + it.key
            })
        }
    }

    /** Also show the categories of videos that are completed, on hold and dropped */
    var allWatchTypes: Boolean
        get() = preferences?.getBoolean(WATCH_TYPES_KEY, false) ?: false
        set(value) {
            preferences?.edit { putBoolean(WATCH_TYPES_KEY, value) }
        }

    /** Videos that did not play, with the time, see ShortsBadItems */
    var shortsBadItems: String?
        get() = preferences?.getString("plus_shorts_bad_items", null)
        set(value) {
            preferences?.edit { putString("plus_shorts_bad_items", value) }
        }

    /** Once per install of this version: forget the saved Shorts feed and its reserve, so a video
     * that kept coming back from them is gone. Likes, history and settings stay. */
    fun clearSavedShortsFeedOnce(context: android.content.Context) {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        if (prefs.getBoolean("plus_shorts_feed_cleared_v66", false)) return
        prefs.edit { putBoolean("plus_shorts_feed_cleared_v66", true).remove(SHORTS_LAST_KEY) }
        java.io.File(context.cacheDir, "feed_frame.jpg").delete()
        java.io.File(context.filesDir, "plus_shorts_reserve.json").delete()
    }

    /** The video that was on screen and where it was */
    var shortsLast: String?
        get() = preferences?.getString(SHORTS_LAST_KEY, null)
        set(value) {
            preferences?.edit { putString(SHORTS_LAST_KEY, value) }
        }

    /** The phone was told once which parts of the app it has to compile */
    var isProfiled: Boolean
        get() = preferences?.getBoolean(PROFILED_KEY, false) ?: false
        set(value) {
            preferences?.edit(commit = true) { putBoolean(PROFILED_KEY, value) }
        }

    /** The tab that was open last */
    var lastTab: String?
        get() = preferences?.getString(LAST_TAB_KEY, null)
        set(value) {
            preferences?.edit { putString(LAST_TAB_KEY, value) }
        }

    /** Tabs at the bottom, null until something was changed */
    var navTabs: List<String>?
        get() = getList(NAV_TABS_KEY)
        set(value) = setList(NAV_TABS_KEY, value.orEmpty())

    /** Videos that are ads and not to be shown in the feed */
    var shortsAds: List<String>
        get() = getList(SHORTS_ADS_KEY).orEmpty()
        set(value) = setList(SHORTS_ADS_KEY, value)

    /** Longest video in the feed in seconds, 0 for any */
    var shortsSeconds: Int
        get() = preferences?.run {
            // Was in minutes before
            getInt(SHORTS_SECONDS_KEY, getInt(SHORTS_MINUTES_KEY, 5) * 60)
        } ?: 300
        set(value) {
            preferences?.edit { putInt(SHORTS_SECONDS_KEY, value) }
        }

    /** Show others for as long as there are not enough vertical videos */
    var shortsMixed: Boolean
        get() = preferences?.getBoolean(SHORTS_MIXED_KEY, false) ?: false
        set(value) {
            preferences?.edit { putBoolean(SHORTS_MIXED_KEY, value) }
        }

    /** How far the video is and how long */
    var shortsTime: Boolean
        get() = preferences?.getBoolean(SHORTS_TIME_KEY, true) ?: true
        set(value) {
            preferences?.edit { putBoolean(SHORTS_TIME_KEY, value) }
        }

    var shortsVertical: Boolean
        get() = preferences?.getBoolean(SHORTS_VERTICAL_KEY, true) ?: true
        set(value) {
            preferences?.edit { putBoolean(SHORTS_VERTICAL_KEY, value) }
        }

    /** v49 strict blocking: global red tags on every site, URL slugs, and list checks on former regular sites. Off by default. */
    /** Test override for [strictTagBlocking] when preferences are unavailable */
    @Volatile
    internal var strictTagBlockingForTest: Boolean? = null

    var strictTagBlocking: Boolean
        get() = strictTagBlockingForTest ?: preferences?.getBoolean(STRICT_TAG_BLOCKING_KEY, false) ?: false
        set(value) {
            preferences?.edit { putBoolean(STRICT_TAG_BLOCKING_KEY, value) }
        }

    /** Links of the videos that were watched in the feed, the last one is the newest */
    var shortsWatched: List<String>
        get() = getList(SHORTS_WATCHED_KEY).orEmpty()
        set(value) = setList(SHORTS_WATCHED_KEY, value)

    /** If the stop words and the category filters also apply to the plugins of the shorts group */
    var shortsFilters: Boolean
        get() = preferences?.getBoolean(SHORTS_FILTERS_KEY, false) ?: false
        set(value) {
            preferences?.edit { putBoolean(SHORTS_FILTERS_KEY, value) }
        }

    /** Shorts sources whose stop words count although the filters for all shorts are off */
    fun shortsFilterFor(site: String): Boolean =
        preferences?.getStringSet(SHORTS_FILTER_SITES_KEY, emptySet())?.contains(site) == true

    fun setShortsFilterFor(site: String, on: Boolean) {
        val now = preferences?.getStringSet(SHORTS_FILTER_SITES_KEY, emptySet())?.toMutableSet()
            ?: mutableSetOf()
        val changed = if (on) now.add(site) else now.remove(site)
        if (changed) preferences?.edit { putStringSet(SHORTS_FILTER_SITES_KEY, now) }
    }

    fun clearShortsFilterSites() {
        preferences?.edit { remove(SHORTS_FILTER_SITES_KEY) }
    }

    var sharedShortsGenres: List<String>
        get() = preferences?.getString("plus_shorts_shared_genres", null)?.split(",")
            ?.filter { it.isNotBlank() }.orEmpty()
        set(value) {
            preferences?.edit { putString("plus_shorts_shared_genres", value.joinToString(",")) }
        }

    /** Null if the genres of this shorts plugin were never set apart from the shared ones */
    fun shortsGenreOverride(site: String): Boolean? =
        preferences?.takeIf { it.contains("plus_shorts_genres_own_" + site) }
            ?.getBoolean("plus_shorts_genres_own_" + site, false)

    fun setShortsGenreOverride(site: String, own: Boolean) {
        preferences?.edit { putBoolean("plus_shorts_genres_own_" + site, own) }
    }

    /** The stop words of this shorts plugin replace the shared ones instead of adding to them */
    fun shortsStopOverride(site: String): Boolean =
        preferences?.getBoolean("plus_shorts_stop_own_" + site, false) ?: false

    fun setShortsStopOverride(site: String, own: Boolean) {
        preferences?.edit { putBoolean("plus_shorts_stop_own_" + site, own) }
    }

    private fun overrideInt(key: String): Int? =
        preferences?.takeIf { it.contains(key) }?.getInt(key, 0)

    private fun setOverrideInt(key: String, value: Int?) {
        preferences?.edit { if (value == null) remove(key) else putInt(key, value) }
    }

    fun shortsOverrideSeconds(site: String) = overrideInt("plus_shorts_seconds_" + site)
    fun setShortsOverrideSeconds(site: String, value: Int?) = setOverrideInt("plus_shorts_seconds_" + site, value)
    fun shortsOverrideMinQuality(site: String) = overrideInt("plus_shorts_min_quality_" + site)
    fun setShortsOverrideMinQuality(site: String, value: Int?) = setOverrideInt("plus_shorts_min_quality_" + site, value)
    fun shortsOverrideMaxQuality(site: String) = overrideInt("plus_shorts_max_quality_" + site)
    fun setShortsOverrideMaxQuality(site: String, value: Int?) = setOverrideInt("plus_shorts_max_quality_" + site, value)
    fun shortsOverrideVertical(site: String): Boolean? =
        preferences?.takeIf { it.contains("plus_shorts_vertical_" + site) }
            ?.getBoolean("plus_shorts_vertical_" + site, false)
    fun setShortsOverrideVertical(site: String, value: Boolean?) {
        preferences?.edit {
            if (value == null) remove("plus_shorts_vertical_" + site)
            else putBoolean("plus_shorts_vertical_" + site, value)
        }
    }

    /** The genres picked for a shorts plugin, empty for its default genre */
    /** Per-plugin max quality in p (144..1080, default 1080) */
    fun pluginMaxQuality(site: String): Int =
        (preferences?.getInt("plus_plugin_max_quality_" + site, 1080) ?: 1080).coerceIn(144, 1080)

    fun setPluginMaxQuality(site: String, value: Int) {
        preferences?.edit { putInt("plus_plugin_max_quality_" + site, value.coerceIn(144, 1080)) }
    }

    /** Per-plugin min quality in p (144..1080, default 144) */
    fun pluginMinQuality(site: String): Int =
        (preferences?.getInt("plus_plugin_min_quality_" + site, 144) ?: 144).coerceIn(144, 1080)

    fun setPluginMinQuality(site: String, value: Int) {
        preferences?.edit { putInt("plus_plugin_min_quality_" + site, value.coerceIn(144, 1080)) }
    }

    fun shortsGenres(site: String): List<String> =
        preferences?.getString(SHORTS_GENRES_KEY + site, null)?.split(",")
            ?.filter { it.isNotBlank() }.orEmpty()

    fun setShortsGenres(site: String, genres: List<String>) {
        preferences?.edit { putString(SHORTS_GENRES_KEY + site, genres.joinToString(",")) }
    }

    /** Sites hidden from the feed sources menu and not used by the feed */
    var archivedFeedSites: Set<String>
        get() = getList("plus_feed_archived_sites")?.toSet().orEmpty()
        set(value) = setList("plus_feed_archived_sites", value.toList())

    /** Selected feed sites that are not archived. An empty selection means all installed sources. */
    fun activeShortsSites(): List<String> {
        val available = context?.filterProviderByPreferredMedia(
            hasHomePageIsRequired = false, includeShorts = true
        ).orEmpty().map { it.name }
        return ShortsSourceSelection.resolve(available, shortsSites, archivedFeedSites)
    }

    /** Empty for all sites */
    var shortsSites: List<String>
        get() = getList(SHORTS_SITES_KEY).orEmpty()
        set(value) = setList(SHORTS_SITES_KEY, value)

    /** If not empty the feed only takes the videos from these */
    var shortsCategories: List<CustomHomeRow>
        get() = safe {
            preferences?.getString(SHORTS_CATEGORIES_KEY, null)?.let { CustomHome.fromJson(it) }
        }.orEmpty()
        set(value) {
            preferences?.edit { putString(SHORTS_CATEGORIES_KEY, CustomHome.toJson(value)) }
        }

    private const val WATCHED_PROGRESS_KEY = "plus_watched_progress"
    private const val AUTO_DOWNLOAD_WIFI_ONLY_KEY = "plus_auto_download_wifi_only"
    private const val MAX_CONCURRENT_DOWNLOADS_KEY = "plus_max_concurrent_downloads"
    private const val HAPTICS_KEY = "plus_haptics"
    private const val PINNED_SEARCH_HISTORY_KEY = "plus_pinned_search_history"

    val watchedProgressCards: Boolean
        get() = preferences?.getBoolean(WATCHED_PROGRESS_KEY, true) ?: true

    val autoDownloadWifiOnly: Boolean
        get() = preferences?.getBoolean(AUTO_DOWNLOAD_WIFI_ONLY_KEY, false) ?: false

    var maxConcurrentDownloads: Int
        get() = (preferences?.getInt(MAX_CONCURRENT_DOWNLOADS_KEY, 2) ?: 2).coerceIn(1, 3)
        set(value) {
            preferences?.edit { putInt(MAX_CONCURRENT_DOWNLOADS_KEY, value.coerceIn(1, 3)) }
        }

    val hapticsEnabled: Boolean
        get() = preferences?.getBoolean(HAPTICS_KEY, true) ?: true

    var pinnedSearchHistory: Set<String>
        get() = getList(PINNED_SEARCH_HISTORY_KEY)?.toSet().orEmpty()
        set(value) = setList(PINNED_SEARCH_HISTORY_KEY, value.toList())

    fun togglePinnedSearch(query: String): Boolean {
        val current = pinnedSearchHistory.toMutableSet()
        val nowPinned = if (current.contains(query)) {
            current.remove(query)
            false
        } else {
            current.add(query)
            true
        }
        pinnedSearchHistory = current
        return nowPinned
    }

    private fun getList(key: String): List<String>? =
        preferences?.getString(key, null)?.split("\n")?.filter { it.isNotBlank() }

    private fun setList(key: String, value: List<String>) {
        preferences?.edit { putString(key, value.joinToString("\n")) }
    }
}
