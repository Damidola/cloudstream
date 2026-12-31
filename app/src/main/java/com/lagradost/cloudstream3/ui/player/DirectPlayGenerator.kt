package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.getLoadResponseIdFromUrl
import com.lagradost.cloudstream3.ui.search.LengthStore
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct Play-on-Tap generator: opens GeneratorPlayer in 1 frame directly from a tapped card
 * without ever navigating to or inflating ResultFragmentPhone.
 * Calling [preStart] right on tap starts network extraction in parallel with ExoPlayer
 * pre-warming, streaming the very first playable link immediately.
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

    private class PreExtractSession {
        val links = CopyOnWriteArrayList<ExtractorLink>()
        val subtitles = CopyOnWriteArrayList<SubtitleData>()
        private val lock = Any()
        private var linkListener: ((ExtractorLink) -> Unit)? = null
        private var subListener: ((SubtitleData) -> Unit)? = null

        fun emitLink(link: ExtractorLink) {
            val listener = synchronized(lock) {
                links.add(link)
                linkListener
            }
            listener?.invoke(link)
        }

        fun emitSub(sub: SubtitleData) {
            val listener = synchronized(lock) {
                subtitles.add(sub)
                subListener
            }
            listener?.invoke(sub)
        }

        /** Replays already-found items and attaches live listeners atomically without missing or duplicating any item. */
        fun attach(
            onLink: (ExtractorLink) -> Unit,
            onSub: (SubtitleData) -> Unit
        ) {
            val existingLinks: List<ExtractorLink>
            val existingSubs: List<SubtitleData>
            synchronized(lock) {
                existingLinks = links.toList()
                existingSubs = subtitles.toList()
                linkListener = onLink
                subListener = onSub
            }
            existingSubs.forEach(onSub)
            existingLinks.forEach(onLink)
        }

        fun detach() {
            synchronized(lock) {
                linkListener = null
                subListener = null
            }
        }
    }

    companion object {
        private val preExtractScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * Learned per-plugin hint keyed by apiName:
         * - true: plugin requires repo.load(card.url) -> repo.loadLinks(dataUrl)
         * - false: plugin extracts directly via repo.loadLinks(card.url)
         * - absent: first try runs both in parallel and cancels the slower path on first link
         */
        internal val needsLoadFirst = ConcurrentHashMap<String, Boolean>()

        internal fun isDirectWarmableLink(link: ExtractorLink): Boolean =
            link.url.isNotBlank() && (
                link.type == ExtractorLinkType.VIDEO ||
                    link.type == ExtractorLinkType.M3U8 ||
                    link.type == ExtractorLinkType.DASH
                )
    }

    @Volatile
    private var preSession: PreExtractSession? = null

    @Volatile
    private var preJob: Deferred<Boolean>? = null

    private val firstPlayableLink = CompletableDeferred<ExtractorLink?>()

    override val hasCache: Boolean = true
    override val canSkipLoading: Boolean = true

    override fun getId(index: Int): Int? =
        videos.getOrNull(index)?.resolvedEpisode?.id
            ?: getLoadResponseIdFromUrl(card.url, card.apiName)

    fun resolvedEpisode(index: Int = 0): ResultEpisode? =
        videos.getOrNull(index)?.resolvedEpisode

    /**
     * Awaits the very first warmable online [ExtractorLink] produced by [preStart]
     * (or returns immediately if already in [PreExtractedLinkCache]).
     */
    suspend fun awaitFirstPlayableLink(timeoutMs: Long): ExtractorLink? {
        if (timeoutMs <= 0L) return if (firstPlayableLink.isCompleted) firstPlayableLink.getCompleted() else null
        return withTimeoutOrNull(timeoutMs) { firstPlayableLink.await() }
    }

    /**
     * Starts link extraction immediately at tap time (t = 0ms), in parallel with ExoPlayer
     * pre-warming. Safe to call multiple times; subsequent calls are no-ops.
     */
    @Synchronized
    fun preStart(isCasting: Boolean = false): DirectPlayGenerator {
        if (preJob != null) return this
        val meta = videos.firstOrNull() ?: run {
            firstPlayableLink.complete(null)
            return this
        }
        val cached = PreExtractedLinkCache.get(card.url)
        if (cached != null && cached.links.isNotEmpty()) {
            firstPlayableLink.complete(cached.links.firstOrNull { isDirectWarmableLink(it) })
            // Already cached in RAM — generateLinks() will serve it synchronously in 0ms
            return this
        }
        val session = PreExtractSession()
        preSession = session
        preJob = preExtractScope.async {
            try {
                runExtraction(
                    meta = meta,
                    isCasting = isCasting,
                    onLink = { link ->
                        if (isDirectWarmableLink(link)) {
                            firstPlayableLink.complete(link)
                        }
                        session.emitLink(link)
                    },
                    onSub = { session.emitSub(it) }
                )
            } finally {
                firstPlayableLink.complete(null)
            }
        }
        return this
    }

    override suspend fun generateLinks(
        clearCache: Boolean,
        sourceTypes: Set<ExtractorLinkType>,
        callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
        subtitleCallback: (SubtitleData) -> Unit,
        offset: Int,
        isCasting: Boolean
    ): Boolean {
        val meta = videos.firstOrNull() ?: return false

        // 1. Instant path: PreExtractedLinkCache (e.g. warmed when added via Library '+' Add-by-URL or previous play)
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

            // 2. Parallel pre-extraction already running since tap time (t = 0ms)
            val job = preJob
            val session = preSession
            if (job != null && session != null && !job.isCancelled) {
                var emitted = false
                try {
                    session.attach(
                        onLink = { link ->
                            if (sourceTypes.contains(link.type)) {
                                callback(Pair(link, null))
                                emitted = true
                            }
                        },
                        onSub = { sub -> subtitleCallback(sub) }
                    )
                    val ok = job.await()
                    return ok || emitted
                } finally {
                    session.detach()
                }
            }
        } else {
            preJob?.cancel()
            preJob = null
            preSession = null
        }

        // 3. Fallback: direct API load + link extraction
        return runExtraction(
            meta = meta,
            isCasting = isCasting,
            onLink = { link ->
                if (sourceTypes.contains(link.type)) {
                    callback(Pair(link, null))
                }
            },
            onSub = subtitleCallback
        )
    }

    private suspend fun runExtraction(
        meta: DirectMeta,
        isCasting: Boolean,
        onLink: (ExtractorLink) -> Unit,
        onSub: (SubtitleData) -> Unit,
    ): Boolean {
        val api = getApiFromNameNull(card.apiName)
        if (api == null) {
            // Non-plugin / Add-by-URL card: silently resolve via UniversalStreamExtractor without ever failing into "This provider does not exist"
            val resolved = withTimeoutOrNull(18_000L) {
                runCatching {
                    com.lagradost.cloudstream3.ui.download.UniversalStreamExtractor.resolve(card.url, card.url, false)
                }.getOrNull()
            }
            if (resolved != null && resolved.links.isNotEmpty()) {
                val valid = resolved.links.filter { it.url.isNotBlank() }
                if (valid.isNotEmpty()) {
                    PreExtractedLinkCache.put(card.url, valid, persist = true)
                    valid.forEach(onLink)
                    return true
                }
            }
            return false
        }
        val repo = APIRepository(api)

        val seenUrls = ConcurrentHashMap.newKeySet<String>()
        val collectedLinks = CopyOnWriteArrayList<ExtractorLink>()
        val collectedSubs = CopyOnWriteArrayList<SubtitleData>()

        val emitLink: (ExtractorLink) -> Unit = { link ->
            if (link.url.isNotBlank() && seenUrls.add(link.url)) {
                collectedLinks.add(link)
                onLink(link)
            }
        }
        val emitSub: (SubtitleData) -> Unit = { sub ->
            if (sub.url.isNotBlank()) {
                collectedSubs.add(sub)
                onSub(sub)
            }
        }

        when (needsLoadFirst[card.apiName]) {
            true -> {
                // Known load()-first plugin: skip loadLinks(card.url) completely (0 wasted round-trips)
                val ok = extractViaLoad(repo, meta, isCasting, emitLink, emitSub)
                if (collectedLinks.isNotEmpty()) {
                    PreExtractedLinkCache.put(card.url, collectedLinks.toList(), collectedSubs.toList())
                    return true
                }
                return ok
            }

            false -> {
                // Known direct plugin: 1 HTTP round-trip straight to loadLinks(card.url)
                extractDirect(repo, isCasting, emitLink, emitSub)
                if (collectedLinks.isNotEmpty()) {
                    PreExtractedLinkCache.put(card.url, collectedLinks.toList(), collectedSubs.toList())
                    return true
                }
                // Rare URL pattern on this plugin that needed load() after all
                val ok = extractViaLoad(repo, meta, isCasting, emitLink, emitSub)
                if (collectedLinks.isNotEmpty()) {
                    needsLoadFirst[card.apiName] = true
                    PreExtractedLinkCache.put(card.url, collectedLinks.toList(), collectedSubs.toList())
                    return true
                }
                return ok
            }

            null -> {
                // Unknown plugin: race direct loadLinks(card.url) AND load(card.url) -> loadLinks(dataUrl)
                // in parallel, canceling the slower branch as soon as the first link arrives!
                coroutineScope {
                    val directWon = AtomicBoolean(false)
                    val loadWon = AtomicBoolean(false)
                    lateinit var directJob: Deferred<Boolean>
                    lateinit var loadJob: Deferred<Boolean>

                    directJob = async {
                        extractDirect(
                            repo = repo,
                            isCasting = isCasting,
                            onLink = { link ->
                                if (directWon.compareAndSet(false, true) && !loadWon.get()) {
                                    needsLoadFirst[card.apiName] = false
                                    loadJob.cancel()
                                }
                                emitLink(link)
                            },
                            onSub = emitSub
                        )
                    }
                    loadJob = async {
                        extractViaLoad(
                            repo = repo,
                            meta = meta,
                            isCasting = isCasting,
                            onLink = { link ->
                                if (loadWon.compareAndSet(false, true) && !directWon.get()) {
                                    needsLoadFirst[card.apiName] = true
                                    directJob.cancel()
                                }
                                emitLink(link)
                            },
                            onSub = emitSub
                        )
                    }

                    runCatching { directJob.await() }
                    runCatching { loadJob.await() }
                }

                if (collectedLinks.isNotEmpty()) {
                    PreExtractedLinkCache.put(card.url, collectedLinks.toList(), collectedSubs.toList())
                    return true
                }
                return false
            }
        }
    }

    private suspend fun extractDirect(
        repo: APIRepository,
        isCasting: Boolean,
        onLink: (ExtractorLink) -> Unit,
        onSub: (SubtitleData) -> Unit,
    ): Boolean {
        val found = AtomicBoolean(false)
        repo.loadLinks(
            data = card.url,
            isCasting = isCasting,
            subtitleCallback = { file ->
                val sub = PlayerSubtitleHelper.getSubtitleData(file)
                if (sub.url.isNotBlank()) onSub(sub)
            },
            callback = { link ->
                if (link.url.isNotBlank()) {
                    found.set(true)
                    onLink(link)
                }
            }
        )
        return found.get()
    }

    private suspend fun extractViaLoad(
        repo: APIRepository,
        meta: DirectMeta,
        isCasting: Boolean,
        onLink: (ExtractorLink) -> Unit,
        onSub: (SubtitleData) -> Unit,
    ): Boolean {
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

        val found = AtomicBoolean(false)
        repo.loadLinks(
            data = dataUrl,
            isCasting = isCasting,
            subtitleCallback = { file ->
                val sub = PlayerSubtitleHelper.getSubtitleData(file)
                if (sub.url.isNotBlank()) onSub(sub)
            },
            callback = { link ->
                if (link.url.isNotBlank()) {
                    found.set(true)
                    onLink(link)
                }
            }
        )
        return found.get()
    }
}
