package com.lagradost.cloudstream3.ui.library

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.download.UniversalStreamExtractor
import com.lagradost.cloudstream3.ui.player.BasicLink
import com.lagradost.cloudstream3.ui.player.GeneratorPlayer
import com.lagradost.cloudstream3.ui.player.LinkGenerator
import com.lagradost.cloudstream3.ui.player.PreExtractedLinkCache
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.search.LengthStore
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.LibraryThumbCache
import com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl
import com.lagradost.cloudstream3.ui.shorts.LikedVideos
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.UiText
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup
import java.net.URI
import kotlin.concurrent.withLock

/**
 * Lets the user add any video URL directly into whichever Library folder/tab is currently open
 * (Favorites / Watching, Plan to watch, Completed, On Hold, Dropped, Imported, or Liked Shorts).
 */
object LibraryUrlAdder {
    const val DIRECT_LINK_API = "DirectLink"

    private sealed class Target {
        data object Liked : Target()
        data class Watch(val type: WatchType) : Target()
        data object Favorites : Target()
    }

    private fun resolveTarget(page: SyncAPI.Page?): Target {
        val resId = (page?.title as? UiText.StringResource)?.resId
        if (resId == R.string.type_tiktok) return Target.Liked
        if (resId == R.string.favorites_list_name) return Target.Favorites
        val watch = WatchType.entries.firstOrNull {
            it.stringRes == resId && it != WatchType.NONE && it != WatchType.HIDDEN
        }
        return Target.Watch(watch ?: WatchType.WATCHING)
    }

    fun showDialog(activity: Activity, page: SyncAPI.Page?, onAdded: () -> Unit) {
        val target = resolveTarget(page)
        val folderName = page?.title?.asStringNull(activity)?.takeIf { it.isNotBlank() }
            ?: activity.getString(WatchType.WATCHING.stringRes)

        val container = FrameLayout(activity).apply {
            setPadding(20.toPx, 12.toPx, 20.toPx, 4.toPx)
        }
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.library_add_link_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val clip = (activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        if (!clip.isNullOrBlank() && (clip.startsWith("http://", true) || clip.startsWith("https://", true))) {
            input.setText(clip)
            input.setSelection(clip.length)
        }
        container.addView(
            input,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        AlertDialog.Builder(activity, R.style.AlertDialogCustom)
            .setTitle(activity.getString(R.string.library_add_link_to, folderName))
            .setView(container)
            .setPositiveButton(R.string.library_add_link_action) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isBlank()) {
                    showToast(R.string.error_invalid_url, Toast.LENGTH_SHORT)
                    return@setPositiveButton
                }
                val normalized = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
                    raw
                } else {
                    "https://$raw"
                }
                val validUrl = runCatching {
                    val uri = URI(normalized)
                    !uri.host.isNullOrBlank()
                }.getOrDefault(false)
                if (!validUrl) {
                    showToast(R.string.error_invalid_url, Toast.LENGTH_SHORT)
                    return@setPositiveButton
                }
                showToast(R.string.library_add_link_adding, Toast.LENGTH_SHORT)
                addUrlToFolder(normalized, target, folderName, onAdded)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun normalizeHost(url: String): String? {
        val raw = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return null
        val parts = raw.split('.').toMutableList()
        while (parts.size > 2 && (parts[0] == "www" || parts[0] == "m" || parts[0] == "mobile" || parts[0].length == 2)) {
            parts.removeAt(0)
        }
        return parts.joinToString(".")
    }

    private fun findMatchingApi(url: String): MainAPI? {
        APIHolder.getApiFromUrlNull(url)?.let { return it }
        val targetHost = normalizeHost(url) ?: return null
        return apis.withLock { apis.toList() }.firstOrNull { api ->
            val apiHost = normalizeHost(api.mainUrl)
            apiHost != null && (apiHost == targetHost || targetHost.endsWith(".$apiHost"))
        }
    }

    private fun fallbackTitleFromUrl(url: String): String {
        return runCatching {
            val uri = URI(url)
            val seg = uri.path?.trimEnd('/')?.substringAfterLast('/')
                ?.replace('-', ' ')?.replace('_', ' ')?.trim()
            when {
                !seg.isNullOrBlank() && seg.length > 2 -> seg.take(80)
                !uri.host.isNullOrBlank() -> uri.host.removePrefix("www.")
                else -> url.take(80)
            }
        }.getOrElse { url.take(80) }
    }

    private fun addUrlToFolder(
        url: String,
        target: Target,
        folderName: String,
        onAdded: () -> Unit
    ) {
        ioSafe {
            try {
                val matchedApi = findMatchingApi(url)
                val apiName = matchedApi?.name ?: DIRECT_LINK_API

                var title: String? = null
                var posterUrl: String? = null
                var posterHeaders: Map<String, String>? = null
                var type: TvType = TvType.NSFW
                var year: Int? = null
                var plot: String? = null
                var tags: List<String>? = null
                var durationSeconds: Int? = null
                var durationExact = false
                var loadedResponse: com.lagradost.cloudstream3.LoadResponse? = null

                if (matchedApi != null) {
                    val loaded = withTimeoutOrNull(12_000L) {
                        runCatching { matchedApi.load(url) }.getOrNull()
                    }
                    if (loaded != null) {
                        loadedResponse = loaded
                        title = loaded.name.takeIf { it.isNotBlank() }
                        posterUrl = loaded.posterUrl ?: loaded.backgroundPosterUrl
                        posterHeaders = loaded.posterHeaders
                        type = loaded.type
                        year = loaded.year
                        plot = loaded.plot
                        tags = loaded.tags
                        loaded.duration?.takeIf { it > 0 }?.let { mins ->
                            durationSeconds = mins * 60
                            durationExact = false
                        }
                    }
                }

                if (title.isNullOrBlank() || posterUrl.isNullOrBlank() || durationSeconds == null) {
                    val html = withTimeoutOrNull(10_000L) {
                        runCatching { app.get(url, timeout = 10).text }.getOrNull()
                    }
                    if (!html.isNullOrBlank()) {
                        val doc = runCatching { Jsoup.parse(html, url) }.getOrNull()
                        if (doc != null) {
                            if (title.isNullOrBlank()) {
                                title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                                    ?.takeIf { it.isNotBlank() }
                                    ?: doc.selectFirst("meta[name=twitter:title]")?.attr("content")?.trim()
                                        ?.takeIf { it.isNotBlank() }
                                    ?: doc.title().trim().takeIf { it.isNotBlank() }
                            }
                            if (posterUrl.isNullOrBlank()) {
                                posterUrl = doc.selectFirst("meta[property=og:image]")?.absUrl("content")
                                    ?.takeIf { it.isNotBlank() }
                                    ?: doc.selectFirst("meta[name=twitter:image]")?.absUrl("content")
                                        ?.takeIf { it.isNotBlank() }
                                    ?: doc.selectFirst("video[poster]")?.absUrl("poster")
                                        ?.takeIf { it.isNotBlank() }
                            }
                            if (durationSeconds == null) {
                                parseDurationSecondsFromDoc(doc, html)?.let { sec ->
                                    durationSeconds = sec
                                    durationExact = true
                                }
                            }
                        }
                    }
                }

                durationSeconds?.takeIf { it > 0 }?.let { sec ->
                    LengthStore.put(url, sec, exact = durationExact)
                    SearchMetaStore.refresh()
                }
                com.lagradost.cloudstream3.CloudStreamApp.context?.let { appCtx ->
                    LibraryThumbCache.warmSingle(appCtx, posterUrl, posterHeaders)
                }
                preExtractLinksAsync(url, matchedApi, loadedResponse)

                val finalTitle = title?.takeIf { it.isNotBlank() } ?: fallbackTitleFromUrl(url)
                val now = unixTimeMS
                val id = getLoadResponseIdFromUrl(url, apiName)

                when (target) {
                    Target.Liked -> {
                        val card = DataStoreHelper.BookmarkedData(
                            bookmarkedTime = now,
                            id = id,
                            latestUpdatedTime = now,
                            name = finalTitle,
                            url = url,
                            apiName = apiName,
                            type = type,
                            posterUrl = posterUrl,
                            year = year,
                            posterHeaders = posterHeaders,
                            plot = plot,
                            tags = tags
                        )
                        LikedVideos.set(card, true)
                    }

                    Target.Favorites -> {
                        DataStoreHelper.setFavoritesData(
                            id,
                            DataStoreHelper.FavoritesData(
                                favoritesTime = now,
                                id = id,
                                latestUpdatedTime = now,
                                name = finalTitle,
                                url = url,
                                apiName = apiName,
                                type = type,
                                posterUrl = posterUrl,
                                year = year,
                                posterHeaders = posterHeaders,
                                plot = plot,
                                tags = tags
                            )
                        )
                        AccountManager.localListApi.requireLibraryRefresh = true
                        MainActivity.reloadLibraryEvent(true)
                    }

                    is Target.Watch -> {
                        LikedVideos.remove(setOf(id))
                        DataStoreHelper.setBookmarkedData(
                            id,
                            DataStoreHelper.BookmarkedData(
                                bookmarkedTime = now,
                                id = id,
                                latestUpdatedTime = now,
                                name = finalTitle,
                                url = url,
                                apiName = apiName,
                                type = type,
                                posterUrl = posterUrl,
                                year = year,
                                posterHeaders = posterHeaders,
                                plot = plot,
                                tags = tags
                            )
                        )
                        DataStoreHelper.setResultWatchState(id, target.type.internalId)
                        AccountManager.localListApi.requireLibraryRefresh = true
                        MainActivity.bookmarksUpdatedEvent(true)
                        MainActivity.reloadLibraryEvent(true)
                    }
                }

                main {
                    onAdded()
                    showToast(
                        com.lagradost.cloudstream3.CloudStreamApp.context
                            ?.getString(R.string.library_add_link_added, folderName)
                            ?: folderName,
                        Toast.LENGTH_SHORT
                    )
                }
            } catch (t: Throwable) {
                logError(t)
                main {
                    showToast(R.string.error_invalid_url, Toast.LENGTH_SHORT)
                }
            }
        }
    }

    internal fun parseIso8601DurationSeconds(raw: String): Int? {
        val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""", RegexOption.IGNORE_CASE)
            .find(raw.trim()) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val s = m.groupValues[3].toIntOrNull() ?: 0
        val total = h * 3600 + min * 60 + s
        return total.takeIf { it > 0 }
    }

    internal fun parseClockDurationSeconds(raw: String): Int? {
        val parts = raw.trim().split(":").mapNotNull { it.trim().toIntOrNull() }
        val total = when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> return null
        }
        return total.takeIf { it > 0 }
    }

    private fun parseDurationSecondsFromDoc(doc: org.jsoup.nodes.Document, html: String): Int? {
        doc.selectFirst("meta[property=video:duration], meta[property=og:video:duration], meta[name=duration]")
            ?.attr("content")?.trim()?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        doc.selectFirst("meta[itemprop=duration]")?.attr("content")?.let { raw ->
            parseIso8601DurationSeconds(raw)?.let { return it }
            raw.trim().toIntOrNull()?.takeIf { it > 0 }?.let { return it }
            parseClockDurationSeconds(raw)?.let { return it }
        }
        Regex(""""duration"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.getOrNull(1)?.let { raw ->
            parseIso8601DurationSeconds(raw)?.let { return it }
            parseClockDurationSeconds(raw)?.let { return it }
        }
        Regex(""""duration"\s*:\s*(\d{2,6})""").find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it > 0 }?.let { return it }
        doc.selectFirst(".duration, .video-duration, [class*=duration]")?.text()?.let { text ->
            Regex("""\b(\d{1,2}:\d{2}(?::\d{2})?)\b""").find(text)?.groupValues?.getOrNull(1)
                ?.let { parseClockDurationSeconds(it) }?.let { return it }
        }
        return null
    }

    private fun preExtractLinksAsync(
        url: String,
        matchedApi: MainAPI?,
        loaded: com.lagradost.cloudstream3.LoadResponse?
    ) {
        ioSafe {
            runCatching {
                val links = java.util.Collections.synchronizedList(ArrayList<ExtractorLink>())
                val subs = java.util.Collections.synchronizedList(ArrayList<SubtitleData>())
                if (matchedApi != null && loaded != null) {
                    val dataUrl = when (loaded) {
                        is com.lagradost.cloudstream3.MovieLoadResponse -> loaded.dataUrl
                        is com.lagradost.cloudstream3.LiveStreamLoadResponse -> loaded.dataUrl
                        is com.lagradost.cloudstream3.TvSeriesLoadResponse -> loaded.episodes.firstOrNull()?.data
                        is com.lagradost.cloudstream3.AnimeLoadResponse -> loaded.episodes.values.firstOrNull()?.firstOrNull()?.data
                        else -> null
                    }
                    if (!dataUrl.isNullOrBlank()) {
                        withTimeoutOrNull(20_000L) {
                            matchedApi.loadLinks(
                                data = dataUrl,
                                isCasting = false,
                                subtitleCallback = { sf ->
                                    val sub = com.lagradost.cloudstream3.ui.player.PlayerSubtitleHelper.getSubtitleData(sf)
                                    if (sub.url.isNotBlank()) subs.add(sub)
                                },
                                callback = { link ->
                                    if (link.url.isNotBlank()) links.add(link)
                                }
                            )
                        }
                    }
                } else if (matchedApi == null) {
                    val resolved = withTimeoutOrNull(20_000L) {
                        UniversalStreamExtractor.resolve(url, url, false)
                    }
                    if (resolved != null && resolved.links.isNotEmpty()) {
                        links.addAll(resolved.links)
                    }
                }
                if (links.isNotEmpty()) {
                    PreExtractedLinkCache.put(url, links, subs)
                }
            }
        }
    }

    /** Plays a DirectLink card inside GeneratorPlayer via PreExtractedLinkCache or UniversalStreamExtractor. */
    fun openDirectLink(activity: Activity, url: String, title: String? = null, posterUrl: String? = null) {
        val cached = PreExtractedLinkCache.get(url)
        if (cached != null && cached.links.isNotEmpty()) {
            activity.navigate(
                R.id.global_to_navigation_player,
                GeneratorPlayer.newInstance(
                    com.lagradost.cloudstream3.ui.player.ExtractorLinkGenerator(
                        cached.links,
                        cached.subtitles
                    ), 0
                )
            )
            return
        }
        showToast(R.string.network_stream_resolving, Toast.LENGTH_SHORT)
        ioSafe {
            val resolved = UniversalStreamExtractor.resolve(url, url, false)
            if (resolved != null && resolved.links.isNotEmpty()) {
                PreExtractedLinkCache.put(url, resolved.links)
            }
            main {
                if (resolved != null && resolved.links.isNotEmpty()) {
                    activity.navigate(
                        R.id.global_to_navigation_player,
                        GeneratorPlayer.newInstance(
                            com.lagradost.cloudstream3.ui.player.ExtractorLinkGenerator(
                                resolved.links,
                                emptyList()
                            ), 0
                        )
                    )
                } else {
                    activity.navigate(
                        R.id.global_to_navigation_player,
                        GeneratorPlayer.newInstance(
                            LinkGenerator(
                                listOf(BasicLink(url)),
                                extract = true,
                                refererUrl = url,
                                id = url.hashCode()
                            ), 0
                        )
                    )
                }
            }
        }
    }
}
