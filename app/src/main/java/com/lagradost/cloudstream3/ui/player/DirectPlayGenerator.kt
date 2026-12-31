package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl
import com.lagradost.cloudstream3.ui.search.LengthStore
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType

/**
 * Direct Play-on-Tap generator: opens GeneratorPlayer in 1 frame directly from a tapped card
 * without ever navigating to or inflating ResultFragmentPhone.
 * Exposes card title, posterUrl, and known duration immediately on frame 0 while resolving
 * stream links in the background (or serving them instantly from PreExtractedLinkCache).
 */
class DirectPlayGenerator(
    val card: SearchResponse,
) : VideoGenerator<DirectPlayGenerator.DirectMeta>(listOf(DirectMeta(card))) {

    data class DirectMeta(
        val card: SearchResponse,
        @Volatile var resolvedEpisode: ResultEpisode? = null,
    ) {
        val knownDurationMs: Long
            get() {
                val sec = SearchMetaStore[card]?.durationSeconds ?: LengthStore[card.url]?.seconds
                return if (sec != null && sec > 0) sec.toLong() * 1000L else 0L
            }
    }

    override val hasCache: Boolean = true
    override val canSkipLoading: Boolean = true

    override fun getId(index: Int): Int? =
        videos.getOrNull(index)?.resolvedEpisode?.id
            ?: getLoadResponseIdFromUrl(card.url, card.apiName)

    fun resolvedEpisode(index: Int = 0): ResultEpisode? =
        videos.getOrNull(index)?.resolvedEpisode

    override suspend fun generateLinks(
        clearCache: Boolean,
        sourceTypes: Set<ExtractorLinkType>,
        callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
        subtitleCallback: (SubtitleData) -> Unit,
        offset: Int,
        isCasting: Boolean
    ): Boolean {
        val meta = videos.firstOrNull() ?: return false

        // 1. Instant path: PreExtractedLinkCache (e.g. warmed when added via Library '+' Add-by-URL)
        if (!clearCache) {
            val cached = PreExtractedLinkCache.get(card.url)
            if (cached != null && cached.links.isNotEmpty()) {
                cached.subtitles.forEach { subtitleCallback(it) }
                var emitted = false
                for (link in cached.links) {
                    if (sourceTypes.contains(link.type)) {
                        callback(Pair(link, null))
                        emitted = true
                    }
                }
                if (emitted) return true
            }
        }

        // 2. Direct API load + link extraction in background inside the player
        val api = getApiFromNameNull(card.apiName) ?: return false
        val repo = APIRepository(api)
        val loadedRes = repo.load(card.url)
        val loaded: LoadResponse = (loadedRes as? Resource.Success)?.value ?: return false

        val dataUrl: String?
        val epName: String?
        val epNum: Int
        val seasonNum: Int?
        val epPoster: String?
        val runTime: Int?
        when (loaded) {
            is MovieLoadResponse -> {
                dataUrl = loaded.dataUrl
                epName = null
                epNum = 1
                seasonNum = null
                epPoster = loaded.posterUrl
                runTime = loaded.duration
            }
            is LiveStreamLoadResponse -> {
                dataUrl = loaded.dataUrl
                epName = null
                epNum = 1
                seasonNum = null
                epPoster = loaded.posterUrl
                runTime = loaded.duration
            }
            is TvSeriesLoadResponse -> {
                val ep = loaded.episodes.firstOrNull()
                dataUrl = ep?.data
                epName = ep?.name
                epNum = ep?.episode ?: 1
                seasonNum = ep?.season
                epPoster = ep?.posterUrl ?: loaded.posterUrl
                runTime = ep?.runTime ?: loaded.duration
            }
            is AnimeLoadResponse -> {
                val ep = loaded.episodes.values.firstOrNull()?.firstOrNull()
                dataUrl = ep?.data
                epName = ep?.name
                epNum = ep?.episode ?: 1
                seasonNum = ep?.season
                epPoster = ep?.posterUrl ?: loaded.posterUrl
                runTime = ep?.runTime ?: loaded.duration
            }
            else -> {
                dataUrl = null
                epName = null
                epNum = 1
                seasonNum = null
                epPoster = loaded.posterUrl
                runTime = loaded.duration
            }
        }

        if (dataUrl.isNullOrBlank()) return false

        if (runTime != null && runTime > 0 && LengthStore[card.url] == null) {
            LengthStore.put(card.url, runTime * 60, exact = false)
        }

        val id = getLoadResponseIdFromUrl(card.url, card.apiName)
        meta.resolvedEpisode = ResultEpisode(
            headerName = loaded.name.takeIf { it.isNotBlank() } ?: card.name,
            name = epName,
            poster = epPoster ?: card.posterUrl,
            episode = epNum,
            seasonIndex = seasonNum,
            season = seasonNum,
            data = dataUrl,
            apiName = card.apiName,
            id = id,
            index = 0,
            position = 0L,
            duration = (runTime?.takeIf { it > 0 }?.toLong()?.times(60_000L)) ?: 0L,
            score = null,
            description = loaded.plot,
            isFiller = null,
            tvType = loaded.type,
            parentId = id,
            totalEpisodeIndex = null,
            airDate = null,
            runTime = runTime,
            seasonData = null,
            videoWatchState = com.lagradost.cloudstream3.ui.result.VideoWatchState.None
        )

        val seenLinks = HashSet<String>()
        val collectedLinks = ArrayList<ExtractorLink>()
        val collectedSubs = ArrayList<SubtitleData>()

        val ok = repo.loadLinks(
            data = dataUrl,
            isCasting = isCasting,
            subtitleCallback = { file ->
                val sub = PlayerSubtitleHelper.getSubtitleData(file)
                if (sub.url.isNotBlank()) {
                    collectedSubs.add(sub)
                    subtitleCallback(sub)
                }
            },
            callback = { link ->
                if (link.url.isNotBlank() && seenLinks.add(link.url)) {
                    collectedLinks.add(link)
                    if (sourceTypes.contains(link.type)) {
                        callback(Pair(link, null))
                    }
                }
            }
        )

        if (collectedLinks.isNotEmpty()) {
            PreExtractedLinkCache.put(card.url, collectedLinks, collectedSubs)
        }
        return ok || collectedLinks.isNotEmpty()
    }
}
