package com.lagradost.cloudstream3.ui.shorts

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.app.ActivityManager
import android.os.SystemClock
import android.util.Log
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.ScrubbingModeParameters
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil3.dispose
import coil3.request.crossfade
import coil3.request.placeholder
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.ItemShortBinding
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.search.SearchFilterEngine
import com.lagradost.cloudstream3.ui.search.SearchMetaStore
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.search.setTitle
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.ImageLoader.preloadImage
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlin.math.abs

/** So many videos after the one on screen have a player, the start of the others is in
 * [ShortsCache]. The first of them has its picture, the others only get a decoder when their page
 * is next, so they only need a bit of memory. */
private const val PREPARED = 2

/** So long nothing else is made after a swipe */
private const val START_MS = 40L
private const val SHORTS_PERF_TAG = "ShortsPerf"

/** Without a picture for so long it needs everything the connection has */
private const val STALLED_MS = 600L

/** Those that wait for their turn only load what is needed to begin */
private const val WAITING_US = 5_000_000L

/** With so much of it the video on screen shares the connection */
private const val LOADED_MS = 3_000L

/** How far a swipe over the whole screen goes, so that long videos do not jump too much */
private const val MAX_SWIPE_MS = 300_000L

private const val FIRST_FRAME_MS = 40L

/** Use Android's own double-tap window so a normal second tap is not treated as a pause. */
private val DOUBLE_MS = ViewConfiguration.getDoubleTapTimeout().toLong()

/** The picture follows the finger, more often than this nobody can see */
private const val SEEK_MS = 60L
private const val SCRUB_BUFFERING_MS = 150L

/** A swipe over the picture looks for a place only if it goes this much more to the side than up */
private const val SIDE_RATIO = 3f

/** So far beside the wanted place it does not have to load once more */
private const val CLOSE_MS = 3_000L
private const val LAST_MS = 300L

/** A third of the line that is there while the finger looks for a place */

/** The line moves this long, then the next position is known */
private const val PROGRESS_MS = 250L

/** Microseconds, so far beside the wanted place the video may go on at once */
private const val SEEK_BEFORE = 3_000_000L
private const val SEEK_AFTER = 1_500_000L
private const val LIKE_COLOR = 0xFFFF2D55.toInt()

/** Longer than this nobody comes back to exactly this video */
private const val KEEP_MS = 20_000L

/** Until the other tab is there, then one after the other */
private const val RELEASE_WAIT_MS = 2_000L
private const val RELEASE_STEP_MS = 120L
private const val MAX_LEAVING = 3
private const val MAX_IDLE = 2
private const val MOST_CHANGED = 8
/** Shorter-side cap for captured placeholder frames so TextureView.getBitmap stays fast (<15ms) on tab switches */
private const val FRAME_MAX_PX = 360

/** The videos after the one on screen do not take the connection away from it */
@OptIn(UnstableApi::class)
private class FeedLoadControl : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    MIN_BUFFER_MS, MIN_BUFFER_MS, MAX_BUFFER_MS, MAX_BUFFER_MS,
    // With less than this it begins and stops right again
    BEGIN_MS, BEGIN_MS, GO_ON_MS, GO_ON_MS,
    // There are many at the same time, so none of them may use much memory
    BUFFER_BYTES, false, false, 30_000,
    true
) {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        (parameters.playWhenReady || parameters.bufferedDurationUs < WAITING_US) &&
                super.shouldContinueLoading(parameters)

    private companion object {
        const val MIN_BUFFER_MS = 2_000
        const val MAX_BUFFER_MS = 8_000
        const val BEGIN_MS = com.lagradost.cloudstream3.ui.player.PlaybackLoadControl.BUFFER_FOR_PLAYBACK_MS
        const val GO_ON_MS = com.lagradost.cloudstream3.ui.player.PlaybackLoadControl.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
        const val BUFFER_BYTES = 6 * 1024 * 1024
    }
}

/** Players that are not on a page: of the next videos and of the one that was on screen when the
 * tab was left. Only used on the main thread. */
@OptIn(UnstableApi::class)
class ShortsPlayers {
    val ready = LinkedHashMap<ShortVideo, ExoPlayer>()

    /** Always silent after the start of the app */
    var isMuted = true
    private val handler = Handler(Looper.getMainLooper())
    private val timer = Runnable { release() }
    private val idleReleaseTimer = Runnable { releaseOnBackground() }

    /** Links do not work forever, so it needs a new one before it is on screen */
    var onBroken: (ShortVideo) -> Unit = {}

    /** Making a player and releasing one both stop the screen for a moment. So the same few go from
     * one video to the next for as long as the tab is open. */
    private val idle = ArrayDeque<ExoPlayer>()
    private val errors = HashMap<ExoPlayer, Player.Listener>()
    private var volumeWatcher: com.lagradost.cloudstream3.utils.LowVolumeAttenuator.Watcher? = null

    private fun ensureVolumeWatcher(context: Context) {
        if (volumeWatcher != null) return
        volumeWatcher = com.lagradost.cloudstream3.utils.LowVolumeAttenuator.Watcher(context) { scale ->
            if (!isMuted) {
                ready.values.forEach { it.volume = scale }
            }
        }
    }

    private fun build(context: Context): ExoPlayer {
        ensureVolumeWatcher(context)
        return ExoPlayer.Builder(context.applicationContext)
            .setLoadControl(FeedLoadControl())
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            // Turning the sound off and on again would load everything once more
            setScrubbingModeParameters(
                ScrubbingModeParameters.Builder().setDisabledTrackTypes(emptySet()).build()
            )
        }
    }

    fun create(context: Context, video: ShortVideo): ExoPlayer {
        val t0 = SystemClock.elapsedRealtime()
        ShortsAhead.leave(video)
        val reused = idle.removeFirstOrNull()
        return (reused ?: build(context)).apply {
            val max = ShortsShared.maxQuality(video.api.name).coerceAtMost(1080) * 16 / 9
            val min = ShortsShared.minQuality(video.api.name)
            // Let ABR adapt down on weak networks while respecting the user's quality bounds
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setMaxVideoSize(max, max).setMinVideoSize(min, min)
                .setMaxVideoBitrate(Int.MAX_VALUE).setMinVideoBitrate(0)
                .build()
            val startPosition = ShortsPositions.restore(video)
            setScrubbingModeEnabled(false)
            // Recreated players start at the exact place where this video was left
            setSeekParameters(
                if (ShortsPositions.saved(video) != null) SeekParameters.EXACT
                else SeekParameters.CLOSEST_SYNC
            )
            setMuted(this, isMuted)
            setMediaSource(
                ShortsViewModel.sourceOf(video.api, video.link)
                    .createMediaSource(ShortsViewModel.mediaOf(video.link, video.introMs)),
                startPosition
            )
            val listener = object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = onBroken(video)
            }
            owners[this] = video
            if (ShortsPositions.saved(video) != null) played += this
            errors[this] = listener
            addListener(listener)
            prepare()
            Log.d(
                SHORTS_PERF_TAG,
                "prepare site=${video.api.name} reused=${reused != null} cached=${ShortsAhead.isReady(video)} ms=${SystemClock.elapsedRealtime() - t0}"
            )
        }
    }

    /** Without sound it neither stops the music of another app nor is it stopped by one */
    fun setMuted(player: ExoPlayer, isMuted: Boolean) {
        player.volume = if (isMuted) 0f else com.lagradost.cloudstream3.utils.LowVolumeAttenuator.scaleFor(
            com.lagradost.cloudstream3.CloudStreamApp.context
        )
        player.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), !isMuted
        )
    }

    /** Loads it before the tab is open */
    fun prepare(context: Context, video: ShortVideo) {
        if (video !in ready) ready[video] = create(context, video)
        releaseLater()
    }

    fun keep() {
        handler.removeCallbacks(timer)
        handler.removeCallbacks(idleReleaseTimer)
    }

    /** Releases remaining Shorts ExoPlayer decoders shortly after leaving the Shorts tab */
    fun scheduleIdleRelease() {
        handler.removeCallbacks(idleReleaseTimer)
        handler.postDelayed(idleReleaseTimer, 15_000L)
    }

    /** The video on screen waits for the internet */
    @Volatile
    var isStalled = false

    /** Pages move right now */
    @Volatile
    var isBusy = false
    /** Players detached during a swipe; stop() runs right after the swipe settles */
    private val stopping = ArrayDeque<ExoPlayer>()
    private val leaving = ArrayDeque<ExoPlayer>()
    private val nextRelease = object : Runnable {
        override fun run() {
            if (isBusy) {
                handler.postDelayed(this, RELEASE_WAIT_MS)
                return
            }
            leaving.removeFirstOrNull()?.release()
            if (leaving.isNotEmpty()) handler.postDelayed(this, RELEASE_STEP_MS)
        }
    }

    /** It is silent, gives its decoder back and waits for another video */
    private val owners = HashMap<ExoPlayer, ShortVideo>()

    private fun saveOwner(player: ExoPlayer) {
        owners.remove(player)?.let { video ->
            if (played.remove(player)) ShortsPositions.save(video, player)
        }
        played.remove(player)
    }

    private val played = HashSet<ExoPlayer>()

    fun markPlayed(player: ExoPlayer) {
        if (player in owners) played += player
    }

    fun saveIdlePositions() {
        for ((video, player) in ready) {
            if (player in played) ShortsPositions.save(video, player)
        }
    }

    fun retire(player: ExoPlayer, deferStop: Boolean = false) {
        saveOwner(player)
        errors.remove(player)?.let { player.removeListener(it) }
        player.playWhenReady = false
        player.setScrubbingModeEnabled(false)
        if (deferStop && isBusy) {
            stopping += player
            return
        }
        player.stop()
        player.clearMediaItems()
        if (idle.size < MAX_IDLE) idle += player else letGo(player)
    }

    /** Completes retirements deferred while a vertical swipe was in progress */
    fun flushRetire() {
        while (stopping.isNotEmpty()) {
            val player = stopping.removeFirst()
            player.stop()
            player.clearMediaItems()
            if (idle.size < MAX_IDLE) idle += player else letGo(player)
        }
    }

    /** Everything has to wait for a player that is released, so this is done one by one and not
     * while a page is swiped or another tab opens. */
    private fun letGo(player: ExoPlayer) {
        leaving += player
        if (leaving.size == 1) handler.postDelayed(nextRelease, RELEASE_WAIT_MS)
        while (leaving.size > MAX_LEAVING) leaving.removeFirst().release()
    }

    fun releaseLater() {
        keep()
        handler.postDelayed(timer, KEEP_MS)
    }

    /** Only [video] stays, others tabs need the memory more than the next videos do */
    fun trim(video: ShortVideo? = null) {
        for (other in ready.keys.toList()) if (other !== video) ready.remove(other)?.let { retire(it) }
    }

    fun release() {
        volumeWatcher?.stop()
        volumeWatcher = null
        keep()
        ready.values.forEach { retire(it) }
        ready.clear()
        flushRetire()
        idle.forEach { letGo(it) }
        idle.clear()
    }

    /** Releases only idle/leaving players while keeping the current video's player ready (zero black flash on tab return) */
    fun releaseIdleOnly() {
        flushRetire()
        idle.forEach { it.release() }
        idle.clear()
        leaving.forEach { it.release() }
        leaving.clear()
        handler.removeCallbacks(nextRelease)
    }

    /** Immediately releases ExoPlayer decoders & video buffers when backgrounded to save RAM and battery */
    fun releaseOnBackground() {
        volumeWatcher?.stop()
        volumeWatcher = null
        keep()
        flushRetire()
        ready.values.forEach { player ->
            saveOwner(player)
            errors.remove(player)?.let { player.removeListener(it) }
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
            player.release()
        }
        ready.clear()
        idle.forEach { it.release() }
        idle.clear()
        leaving.forEach { it.release() }
        leaving.clear()
        handler.removeCallbacks(nextRelease)
    }
}

/** The name, the picture and everything else that is known before the video plays
 * @param hasPicture False if nobody can see it, as reading it would only make the swipe lag */
fun ItemShortBinding.showCard(
    card: SearchResponse,
    isVertical: Boolean,
    frame: Bitmap?,
    hasPicture: Boolean = true,
    applyInfo: Boolean = true,
) {
    val cleaner = com.lagradost.cloudstream3.utils.HtmlTextCleaner
    val resolvedTitle = if (cleaner.isMissingTitle(card.name))
        com.lagradost.cloudstream3.ui.history.HistoryTitles.of(card)
    else card.name
    if (shortTitle.text?.toString() != resolvedTitle) {
        shortTitle.setTitle(resolvedTitle)
    }
    if (applyInfo) showInfo(card, PluginExtras.ShortsInfo())
    shortPoster.scaleType = if (isVertical) ImageView.ScaleType.CENTER_CROP
    else ImageView.ScaleType.FIT_CENTER
    val captured = frame?.takeIf { hasPicture && !it.isRecycled }
    if (captured != null) {
        shortPoster.dispose()
        shortPoster.tag = null
        shortPoster.setImageBitmap(captured)
        shortPoster.alpha = 1f
        shortPoster.isVisible = true
    } else {
        val posterUrl = card.posterUrl?.takeIf { it.isNotBlank() }
        if (posterUrl != null) {
            if (shortPoster.tag != posterUrl) {
                shortPoster.tag = posterUrl
                shortPoster.loadImage(posterUrl, card.posterHeaders)
            }
            shortPoster.alpha = 1f
            shortPoster.isVisible = true
        } else {
            shortPoster.dispose()
            shortPoster.tag = null
            shortPoster.setImageDrawable(null)
            shortPoster.isVisible = false
        }
    }
}

fun ItemShortBinding.showInfo(
    card: SearchResponse, info: PluginExtras.ShortsInfo, same: Boolean = false
) {
    val all = if (PluginExtras.isShortsSource(card.apiName))
        info.merge(PluginExtras.shortsInfo(card.apiName, card.url)) else info
    val site = siteTitle(card.apiName)
    val siteText = all.author?.let { site + " · " + it } ?: site
    if (shortSite.text?.toString() != siteText) shortSite.text = siteText
    // Descriptions are still kept for filtering, but the feed does not show them
    if (shortDescription.isVisible) shortDescription.isVisible = false
    val knownTags = com.lagradost.cloudstream3.plugins.ShortsTags.clean(all.tags)
    val display = ShortsTitleTags.display(shortTitle.text?.toString().orEmpty(), knownTags)
    val originalTags = display.originalTags
    val tags = display.tags
    val titleVisibility = if (display.hideTitle) View.GONE else View.VISIBLE
    if (shortTitle.visibility != titleVisibility) shortTitle.visibility = titleVisibility
    val joinedTags = tags.joinToString(" ")
    val tagsVisible = tags.isNotEmpty()
    if (shortTags.isVisible != tagsVisible) shortTags.isVisible = tagsVisible
    if (shortTags.text?.toString() != joinedTags) {
        shortTags.text = joinedTags
        bindTagStopWords(shortTags, card.apiName, card.url, originalTags, tags)
    }
    if (same) return
    fun expand(expanded: Boolean) {
        shortTags.maxLines = if (expanded) 12 else 2
    }
    expand(false)
    var expanded = false
    shortTags.setOnClickListener {
        expanded = !expanded
        expand(expanded)
    }
}

fun ItemShortBinding.drawLiked(isLiked: Boolean) {
    shortLike.setImageResource(
        if (isLiked) R.drawable.ic_baseline_favorite_24
        else R.drawable.ic_baseline_favorite_border_24
    )
    shortLike.imageTintList = ColorStateList.valueOf(if (isLiked) LIKE_COLOR else Color.WHITE)
}

fun ItemShortBinding.showSound(isMuted: Boolean) = shortSound.setImageResource(
    if (isMuted) R.drawable.ic_baseline_volume_off_24 else R.drawable.ic_baseline_volume_up_24
)

/** What is over on the left and the length on the right */
fun ItemShortBinding.showTimes(position: Long, duration: Long, isShown: Boolean) {
    shortPassed.isVisible = isShown
    shortLength.isVisible = isShown
    if (!isShown) return
    shortPassed.text = SearchFilterEngine.formatClock((position / 1000).toInt())
    shortLength.text = SearchFilterEngine.formatClock((duration / 1000).toInt())
}

/** Every page has its own player, so the next video is already there when it is swiped to */
@OptIn(UnstableApi::class)
class ShortsAdapter(
    private val players: ShortsPlayers,
    private val onOpen: (ShortVideo) -> Unit,
    /** Picks the sites, null without a button */
    private val onSites: (() -> Unit)?,
    /** It was touched while [isWaiting] */
    private val onPlay: () -> Unit,
    /** The video at this position does not play */
    private val onError: (Int) -> Unit,
) : RecyclerView.Adapter<ShortsAdapter.Holder>() {
    private var items: List<ShortVideo> = emptyList()

    /** Those on screen and next to it */
    private val active = HashSet<Holder>()

    var onFullscreenToggle: (() -> Unit)? = null
    var onBack: (() -> Unit)? = null

    var overlayBottomInset = 0
        set(value) {
            if (field == value) return
            field = value
            for (holder in active) holder.applyFullscreen(isFullscreen, value)
        }

    var isFullscreen = false
        set(value) {
            if (field == value) return
            field = value
            for (holder in active) holder.applyFullscreen(value, overlayBottomInset)
        }

    private var currentSince = 0L
    var current = 0
        set(value) {
            val changed = field != value
            if (changed) currentSince = SystemClock.uptimeMillis()
            // Whoever stopped a video goes through the others without starting them
            field = value
            update()
            if (changed && !isMoving) prepareNext()
        }

    /** Nothing plays until it is touched, also not the videos that are swiped to */
    fun stop() {
        isStopped = true
        update()
    }

    fun resume() {
        isStopped = false
        update()
    }

    /** The page is visible */
    var isResumed = false
        set(value) {
            field = value
            if (value) players.keep() else players.releaseLater()
            if (!value) savePositions()
            update()
            // It may have been put into another list on its page
            if (value) active.forEach { it.updateLike() }
        }

    /** The next videos load, but nothing plays until the button was touched */
    var isWaiting = false
        set(value) {
            if (field == value) return
            field = value
            update()
        }

    /** The page follows the finger or goes on by itself */
    var isMoving = false
        set(value) {
            val isOver = field && !value
            field = value
            players.isBusy = value
            // What had to wait for the end of the swipe
            if (isOver) {
                players.flushRetire()
                update()
                updateProgress()
            }
        }

    /** Posters are drawn first; players are created after the tab switch has been drawn */
    var deferFirstFrame = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) update()
        }

    private var isStopped = false

    /** Only of the feed, the volume of the phone is never touched */
    private var isMuted
        get() = players.isMuted
        set(value) {
            players.isMuted = value
            update()
        }

    val isPlaying get() = !isStopped && !isWaiting && !pausedForSources

    // Separate from the user's own pause, so closing Sources restores the previous state.
    private var pausedForSources = false

    fun pauseForSources(): Boolean {
        val wasPlaying = isPlaying
        pausedForSources = true
        update()
        return wasPlaying
    }

    fun finishSourcesPause(wasPlaying: Boolean) {
        if (!pausedForSources) return
        pausedForSources = false
        if (!wasPlaying && !isWaiting) isStopped = true
        update()
    }

    fun savePositions() = active.forEach { it.savePosition() }

    /** Keeps where the current video is */
    fun remember(): ShortVideo? =
        active.firstOrNull { it.isCurrent }?.apply { takeFrame() }?.remember()

    fun currentVideo(): ShortVideo? =
        active.firstOrNull { it.isCurrent }?.takeUnless { it.isSeeking }?.remember()
            ?: active.firstOrNull { it.isCurrent }?.videoWithoutPlayer()

    /** Only stops the video, the picture is kept later when the card is already there */
    private var opensCard = false

    /** The picture currently visible to the user, without changing playback. */
    fun cardFrame(target: ShortVideo): Bitmap? {
        val holder = active.firstOrNull { it.shows(target) }
        return holder?.cardFrame()?.takeUnless { it.isRecycled }
            ?: target.frame?.takeUnless { it.isRecycled }
    }

    fun pauseForCard() {
        opensCard = true
        active.forEach { it.pauseForCard() }
    }

    fun endCardPause() {
        opensCard = false
    }

    /** Stops with the picture that is on screen, for when another page opens above it */
    fun freeze() {
        active.firstOrNull { it.isCurrent }?.freeze()
    }

    private fun update() = active.toList().forEach { it.update() }

    fun submit(new: List<ShortVideo>) {
        val old = items
        items = new
        if (old.isEmpty()) return notifyItemRangeInserted(0, new.size)
        val changed = old.indices.filter { old[it] !== new.getOrNull(it) }
        // What is playing must not be touched when more was found or one has got a new link
        if (new.size >= old.size && changed.size <= MOST_CHANGED) {
            changed.forEach { notifyItemChanged(it) }
            return notifyItemRangeInserted(old.size, new.size - old.size)
        }
        // Whatever is still there goes on playing, only what changed is told
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = new.size
            override fun areItemsTheSame(a: Int, b: Int) = old[a] === new[b]
            override fun areContentsTheSame(a: Int, b: Int) = true
        }, false).dispatchUpdatesTo(this)
    }

    override fun getItemCount() = items.size

    fun videoAt(position: Int) = items.getOrNull(position)

    /** The video on screen has drawn a picture */
    fun currentRendered(): Boolean = active.any { it.isCurrent && it.hasRenderedFrame() }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemShortBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    override fun onViewAttachedToWindow(holder: Holder) {
        active += holder
        holder.restoreIfNeeded()
        holder.start()
    }

    override fun onViewDetachedFromWindow(holder: Holder) {
        active -= holder
        holder.savePosition()
        holder.release()
    }

    override fun onViewRecycled(holder: Holder) = holder.release()

    /** The video on screen stays ready with its picture, so that nothing has to load when the tab is
     * opened again. The pages stay too. */
    fun rest() {
        SeekPoints.stop()
        ShortsAhead.stop()
        players.isStalled = false
        val last = active.firstOrNull { it.isCurrent }?.remember()
        active.forEach {
            if (it.isCurrent) {
                it.freeze()
                it.keep()
            } else it.release()
        }
        players.trim(last)
        players.releaseLater()
    }

    /** The pages are not needed any longer */
    fun leave() {
        rest()
        active.clear()
    }

    /** Called a few times each second */
    fun updateProgress() {
        active.forEach { it.updateProgress() }
        active.firstOrNull { it.isCurrent }?.hidePosterIfDrawn()
        // A new player takes a moment, nobody may notice it while something moves
        if (isMoving || active.any { it.isSeeking }) {
            active.firstOrNull { it.isCurrent }?.takeIf { !it.hasPlayer }?.start()
        } else prepareNext()
    }

    /** The next videos the pictures and the beginnings were last loaded for */
    private var aheadShown: List<ShortVideo>? = null
    private var aheadAt = -1
    private var aheadLoaded = false
    private var aheadNextReady = false
    private var aheadStalled = false
    private var aheadResumed = false
    private var aheadJobs = -1

    /** Whether the immediate next video already has enough buffered or cached to start cleanly */
    private fun isNextReady(): Boolean {
        val next = items.getOrNull(current + 1) ?: return true
        val other = active.firstOrNull { it.shows(next) }
        if (other?.isLoaded == true) return true
        ready[next]?.let { if (!it.isLoading || it.totalBufferedDuration > LOADED_MS) return true }
        return ShortsAhead.isReady(next)
    }

    /** Only when something changed since the last time, or one of the loadings ahead ended, so
     * that the same pictures and the same queue are not asked for again every quarter second */
    private fun loadAhead(holder: Holder, isLoaded: Boolean, isNextReady: Boolean, isStalled: Boolean) {
        val ahead = (current + 1..current + ShortsAhead.VIDEOS).mapNotNull { items.getOrNull(it) }
        val jobs = ShortsAhead.loading
        val same = aheadShown?.let { old ->
            old.size == ahead.size && old.indices.all { old[it] === ahead[it] }
        } == true
        if (same && aheadAt == current && aheadLoaded == isLoaded && aheadNextReady == isNextReady &&
            aheadStalled == isStalled && aheadResumed == isResumed && jobs >= aheadJobs
        ) return
        aheadShown = ahead
        aheadAt = current
        aheadLoaded = isLoaded
        aheadNextReady = isNextReady
        aheadStalled = isStalled
        aheadResumed = isResumed

        val isLowRam = (holder.itemView.context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
            ?.isLowRamDevice == true
        val startWindow = ShortsFeedFlow.preloadStartWindow(isLowRam)
        if (!isResumed) ShortsAhead.stop() else {
            val busy = active.mapNotNull { it.loadingVideo } + ready.filterValues { it.isLoading }.keys
            // Keep a continuous prefetch window ahead so rapid swipes always hit warm cache.
            val queue = (if (isLoaded && isNextReady) ahead else ahead.take(startWindow)).filter { it !in busy }
            if (isStalled) ShortsAhead.stop() else ShortsAhead.load(
                holder.itemView.context, queue, isLoaded && isNextReady
            )
        }
        aheadJobs = ShortsAhead.loading
    }

    /** The other places of the video on screen, then some of the next one */
    private fun loadPlaces(holder: Holder) {
        if (holder.loadPlaces(isNext = false)) return
        val next = items.getOrNull(current + 1) ?: return
        val other = active.firstOrNull { it.shows(next) }
        if (other?.hasPlayer == true) other.loadPlaces(isNext = true)
        else ready[next]?.let { SeekPoints.load(next, it, isNext = true) }
    }

    private val ready get() = players.ready

    private var emptySince = 0L
    private var stallRecoveryVideo: ShortVideo? = null

    /** The video on screen should play but has nothing to show. A long stall is renewed once. */
    private fun isStalled(holder: Holder): Boolean {
        val now = SystemClock.uptimeMillis()
        val hasPlayer = holder.hasPlayer
        val buffering = hasPlayer && holder.isEmpty
        if (!isPlaying || !isResumed || !buffering) {
            emptySince = 0L
            if (!buffering) stallRecoveryVideo = null
            return false
        }
        if (emptySince == 0L) emptySince = now

        val stalledFor = now - emptySince
        val video = holder.videoWithoutPlayer()
        if (video != null && stallRecoveryVideo !== video &&
            ShortsFeedFlow.shouldRecoverPlayerStall(
                isPlaying = isPlaying,
                isResumed = isResumed,
                hasPlayer = hasPlayer,
                isBuffering = buffering,
                stalledForMs = stalledFor,
            )
        ) {
            // Give the replacement link its own recovery window; never fire every 250 ms.
            stallRecoveryVideo = video
            emptySince = now
            onError(current)
        }
        return stalledFor > STALLED_MS
    }

    /** One after the other. What is on the phone already does not have to wait for the video on
     * screen, so there is a next one no matter how fast somebody swipes. */
    private fun prepareNext() {
        val holder = active.firstOrNull { it.isCurrent } ?: return
        if (!holder.hasPlayer) holder.start()
        val isLowRam = (holder.itemView.context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
            ?.isLowRamDevice == true
        val prepCount = ShortsFeedFlow.preparedPlayersBudget(isLowRam).coerceAtMost(PREPARED)
        val wanted = (current + 1..current + prepCount).mapNotNull { items.getOrNull(it) }
        // Immediately prebuffer the very next short's start into ShortsCache so swiping down starts without a black frame
        wanted.firstOrNull()?.let { immediateNext ->
            if (isResumed && !players.isStalled && immediateNext !in ready && !ShortsAhead.isReady(immediateNext)) {
                ShortsAhead.load(holder.itemView.context, listOf(immediateNext), false)
            }
        }
        for (video in ready.keys.toList()) if (video !in wanted)
            ready.remove(video)?.let { players.retire(it) }
        val isStalled = isStalled(holder)
        players.isStalled = isStalled
        val isLoaded = holder.isLoaded
        val nextReady = isNextReady()
        if (!isResumed || !isLoaded || !nextReady) SeekPoints.stop()
        loadAhead(holder, isLoaded, nextReady, isStalled)
        if (!isResumed) return
        if (ready.values.count { it.playbackState == Player.STATE_BUFFERING } > 1) return
        // A new player takes a moment of the phone, the video on screen begins first
        if (isPlaying && SystemClock.uptimeMillis() - currentSince < START_MS) return
        if (isLoaded && nextReady) loadPlaces(holder)
        fun mayLoad(video: ShortVideo) = isLoaded || ShortsAhead.isReady(video)
        // Those that are already on a page first, then the others, then the one before
        val waiting = active.filter { !it.hasPlayer }.sortedByDescending { it.bindingAdapterPosition }
        waiting.firstOrNull {
            val video = items.getOrNull(it.bindingAdapterPosition)
            it.bindingAdapterPosition > current && video != null && mayLoad(video)
        }
            ?.let { return it.start(isNeeded = true) }
        val next = wanted.firstOrNull { video ->
            video !in ready && active.none { it.shows(video) } && mayLoad(video)
        }
        if (next != null) ready[next] = players.create(holder.itemView.context, next)
        else if (isLoaded) waiting.firstOrNull()?.start(isNeeded = true)
    }

    inner class Holder(private val binding: ItemShortBinding) :
        RecyclerView.ViewHolder(binding.root) {
        private var video: ShortVideo? = null
        private var infoVideo: ShortVideo? = null
        private var player: ExoPlayer? = null
        private var listener: Player.Listener? = null
        val isCurrent get() = bindingAdapterPosition == current
        val hasPlayer get() = player != null

        /** Enough to load something else at the same time */
        val isLoaded: Boolean
            get() = player?.let { !it.isLoading || it.totalBufferedDuration > LOADED_MS } ?: false

        val isEmpty get() = player?.let {
            it.playbackState == Player.STATE_BUFFERING || it.playbackState == Player.STATE_IDLE
        } ?: true

        val loadingVideo get() = video?.takeIf { player?.isLoading == true }

        fun shows(other: ShortVideo) = video === other

        fun loadPlaces(isNext: Boolean): Boolean =
            SeekPoints.load(video ?: return false, player ?: return false, isNext)

        private var wasPlayed = false
        private var leftCurrent = false

        fun videoWithoutPlayer(): ShortVideo? = video

        fun savePosition() {
            val p = player ?: return
            val v = video ?: return
            if (!wasPlayed) return
            if (isSeeking) ShortsPositions.save(v, p, override = visualSeekTarget ?: p.currentPosition)
            else ShortsPositions.save(v, p)
        }

        fun remember(): ShortVideo? {
            val p = player
            val v = video
            if (p != null && v != null) {
                if (isCurrent) {
                    wasPlayed = true
                    players.markPlayed(p)
                }
                if (wasPlayed) savePosition() else v.positionMs = p.currentPosition
            }
            return video
        }

        fun pauseForCard() {
            savePosition()
            player?.let {
                if (!wasPlayed) video?.positionMs = it.currentPosition
                it.playWhenReady = false
            }
            freezeProgress()
        }

        fun freeze() {
            savePosition()
            if (isRendered) {
                takeFrame()
                isRendered = false
            }
            player?.playWhenReady = false
            freezeProgress()
            video?.frame?.takeIf { !it.isRecycled }?.let { frame ->
                binding.shortPoster.dispose()
                binding.shortPoster.tag = null
                binding.shortPoster.setImageBitmap(frame)
            }
            showPoster(useFrame = true)
        }

        fun restoreIfNeeded() {
            if (!canShowVideo()) showPoster(useFrame = isCurrent && video?.frame != null)
            else updatePoster(player?.playWhenReady == true)
        }

        private var isFading = false

        /** The player has something to show */
        private var isRendered = false
        fun hasRenderedFrame() = isRendered
        private var blackIntroNudges = 0
        private var userHasSeeked = false
        private var waitingForNonBlackFrame = false
        private var nonBlackStartMs = 0L
        private var blackCheckToken = 0

        private val surface get() = binding.shortVideo.videoSurfaceView

        private val showVideo = Runnable { surface?.alpha = 1f }

        /** The view only makes its surface when it is drawn, which is when the page is already on
         * screen. With this one the first picture is there before somebody swipes to it. */
        private fun prepareSurface() {
            val view = surface as? TextureView ?: return
            if (view.isAvailable || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            safe { view.setSurfaceTexture(SurfaceTexture(false)) }
        }

        /** It still has the last picture of the video before */
        private fun hideVideo() {
            surface?.removeCallbacks(showVideo)
            surface?.alpha = 0f
        }

        private fun canShowVideo(): Boolean =
            player != null && isRendered && !waitingForNonBlackFrame && isCurrent && this in active &&
                binding.shortVideo.player === player

        /** A paused video keeps the still frame it was left with. The live surface is attached again
         * when the tab comes back, and its picture can differ from that still by a pixel or a frame,
         * which looks like a small movement. Only playing (or looking for a place) shows the video. */
        private fun holdsStillFrame(): Boolean =
            ShortsStillFrame.holds(
                isSeeking = isSeeking,
                isCurrent = isCurrent,
                isResumed = isResumed,
                wantsPlay = isPlaying,
                hasFrame = video?.frame?.let { !it.isRecycled } == true,
                posterVisible = binding.shortPoster.isVisible,
            )

        /** Hides the live picture under the still frame without making the video view untouchable */
        private fun hideLivePictureUnderStill() {
            binding.shortVideo.visibility = ShortsStillFrame.VIDEO_VISIBILITY_WHILE_HELD
            binding.shortVideo.alpha = ShortsStillFrame.HIDDEN_ALPHA
        }

        /** The player only has a picture from about the same place, changing to it would look like a
         * small movement. So nothing changes before the video plays. */
        private fun updatePoster(isPlaying: Boolean) {
            if (canShowVideo() && !isFading && binding.shortPoster.isVisible &&
                (isPlaying || isSeeking)
            ) fadePoster()
        }

        /** A site cover or an old frame must never stay on top of a video that is already drawn */
        fun hidePosterIfDrawn() {
            if (!isCurrent || !canShowVideo() || holdsStillFrame()) return
            val poster = binding.shortPoster
            surface?.removeCallbacks(showVideo)
            binding.shortVideo.visibility = View.VISIBLE
            binding.shortVideo.alpha = 1f
            surface?.alpha = 1f
            isFading = false
            poster.animate().withEndAction(null).cancel()
            poster.isVisible = false
            poster.alpha = 1f
        }

        /** Show only a real captured video frame (no stretched site cover flash before playback). */
        private fun showPoster(useFrame: Boolean = false) {
            val poster = binding.shortPoster
            isFading = false
            poster.animate().withEndAction(null).cancel()
            poster.alpha = 1f

            val currentVideo = video
            val frame = currentVideo?.frame?.takeIf { !it.isRecycled }
            if (frame != null) {
                poster.scaleType = if (currentVideo.isVertical && frame.height >= frame.width) {
                    ImageView.ScaleType.CENTER_CROP
                } else {
                    ImageView.ScaleType.FIT_CENTER
                }
                poster.dispose()
                poster.tag = null
                poster.setImageBitmap(frame)
                poster.isVisible = true
                return
            }

            // Fall back to the video's cached poster/thumbnail full-bleed (VISIBLE, alpha = 1f)
            // so cold TikTok entry and saved TikTok videos NEVER flash a black screen before onRenderedFirstFrame.
            val posterUrl = currentVideo?.card?.posterUrl?.takeIf { it.isNotBlank() }
            if (posterUrl != null) {
                poster.scaleType = if (currentVideo.isVertical) {
                    ImageView.ScaleType.CENTER_CROP
                } else {
                    ImageView.ScaleType.FIT_CENTER
                }
                if (poster.tag != posterUrl) {
                    poster.tag = posterUrl
                    poster.loadImage(posterUrl, currentVideo.card.posterHeaders)
                }
                poster.isVisible = true
                return
            }

            poster.dispose()
            poster.tag = null
            poster.setImageDrawable(null)
            poster.isVisible = false
        }

        fun cardFrame(): Bitmap? {
            val poster = binding.shortPoster
            fun posterBitmap(): Bitmap? = try {
                val drawable = poster.drawable
                when {
                    drawable == null -> null
                    drawable is android.graphics.drawable.BitmapDrawable ->
                        drawable.bitmap.takeUnless { it.isRecycled }
                    drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0 -> {
                        val w = drawable.intrinsicWidth
                        val h = drawable.intrinsicHeight
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        val old = android.graphics.Rect(drawable.bounds)
                        drawable.setBounds(0, 0, w, h)
                        drawable.draw(android.graphics.Canvas(bmp))
                        drawable.bounds = old
                        bmp
                    }
                    else -> null
                }
            } catch (_: Throwable) {
                null
            }

            val saved = video?.frame?.takeUnless { it.isRecycled }
            if (poster.isVisible && poster.alpha >= 1f) {
                posterBitmap()?.let { return it }
                if (saved != null) return saved
            }

            val view = surface as? TextureView
            if (view != null && view.isAvailable && player != null &&
                binding.shortVideo.player === player && view.width > 0 && view.height > 0 &&
                (isRendered || binding.shortVideo.alpha > 0f)
            ) {
                try {
                    val scale = (FRAME_MAX_PX.toFloat() / minOf(view.width, view.height)).coerceAtMost(1f)
                    val w = (view.width * scale).toInt().coerceAtLeast(1)
                    val h = (view.height * scale).toInt().coerceAtLeast(1)
                    val bmp = view.getBitmap(w, h)
                    if (bmp != null) {
                        if (!ShortsFrameCheck.isMostlyBlack(bmp)) return bmp
                        bmp.recycle()
                    }
                } catch (_: Throwable) {
                    // Fall back to the picture already stored for this video.
                }
            }
            if (poster.isVisible) posterBitmap()?.let { return it }
            return saved ?: posterBitmap()
        }

        /** Switch to the rendered video immediately, with no fading overlay. */
        private fun fadePoster() {
            hidePosterIfDrawn()
        }

        /** Keeps what is on screen to show it at once the next time; never stores a mostly-black frame */
        fun takeFrame(allowBehindPoster: Boolean = false) {
            if (isSeeking) return
            val view = surface as? TextureView ?: return
            if (player == null || !isRendered || (!allowBehindPoster && binding.shortPoster.isVisible) || !view.isAvailable) return
            val width = view.width
            val height = view.height
            if (width <= 0 || height <= 0) return
            val scale = (FRAME_MAX_PX.toFloat() / minOf(width, height)).coerceAtMost(1f)
            val targetW = (width * scale).toInt().coerceAtLeast(1)
            val targetH = (height * scale).toInt().coerceAtLeast(1)
            safe {
                val bmp = view.getBitmap(targetW, targetH) ?: return@safe
                if (ShortsFrameCheck.isMostlyBlack(bmp)) {
                    bmp.recycle()
                } else {
                    video?.frame = bmp
                }
            }
        }

        fun bind(video: ShortVideo) {
            if (this.video !== video) {
                cancelSettle()
                binding.root.removeCallbacks(singleTouch)
                blackCheckToken++
                blackIntroNudges = 0
                userHasSeeked = false
                waitingForNonBlackFrame = false
                wasPlayed = false
                leftCurrent = false
                nonBlackStartMs = 0L
                isTouched = false
                isSecond = false
                lastLike = 0L
                binding.shortHeart.animate().cancel()
                binding.shortHeart.isVisible = false
                binding.shortSeekIndicator.animate().cancel()
                binding.shortSeekIndicator.isVisible = false
                release()
            }
            val isShown = player != null
            this.video = video
            if (player == null) ShortsPositions.restore(video)
            binding.apply {
                // What plays goes on, it only has a new link
                if (!isShown) {
                    showCard(video.card, video.isVertical, video.frame, video.frame != null, applyInfo = false)
                    showPoster(useFrame = video.frame != null)
                    val length = SearchMetaStore[video.card]?.takeIf { it.exact }?.durationSeconds
                    if (video.durationMs <= 0 && length != null) video.durationMs = length * 1000L
                    show(video.positionMs, video.durationMs)
                    showSound(isMuted)
                }
                showInfo(
                    video.card, video.info(),
                    same = isShown && infoVideo === video
                )
                infoVideo = video
                shortOpen.setOnClickListener { button ->
                    onOpen(video)
                    button.isPressed = false
                }
                shortSites.isVisible = onSites != null
                shortSites.setOnClickListener { onSites?.invoke() }
                shortLike.setOnClickListener { like(!isLiked) }
                showLiked(LikedVideos.isLiked(video.card))
                shortSound.setOnClickListener { isMuted = !isMuted }
                shortFullscreen.setOnClickListener { onFullscreenToggle?.invoke() }
                val showBack = onBack != null
                shortBackTop.isVisible = showBack
                shortBack.isVisible = showBack
                shortBackTop.setOnClickListener { onBack?.invoke() }
                shortBack.setOnClickListener { onBack?.invoke() }
                applyFullscreen(isFullscreen, overlayBottomInset)
                // Everything that is not a button
                shortVideo.setOnClickListener {
                    if (isWaiting) {
                        onPlay()
                        revealAfterUnpause()
                        return@setOnClickListener
                    }
                    isStopped = !isStopped
                    update()
                    if (!isStopped) revealAfterUnpause()
                }
                shortVideo.setOnTouchListener(videoSeek)
                shortSeek.setOnTouchListener(barSeek)
            }
            if (this in active) start()
        }

        private var isLiked = false

        fun applyFullscreen(fullscreen: Boolean, bottomInset: Int = overlayBottomInset) {
            binding.apply {
                shortFullscreen.setImageResource(
                    if (fullscreen) R.drawable.baseline_fullscreen_exit_24
                    else R.drawable.baseline_fullscreen_24
                )
                shortFullscreen.alpha = 1f
                val padBottom = if (fullscreen) bottomInset else 0
                if (shortButtons.paddingBottom != padBottom) {
                    shortButtons.setPaddingRelative(
                        shortButtons.paddingStart,
                        shortButtons.paddingTop,
                        shortButtons.paddingEnd,
                        padBottom
                    )
                }
            }
        }

        private fun showLiked(isLiked: Boolean) {
            this.isLiked = isLiked
            binding.drawLiked(isLiked)
        }

        fun updateLike() {
            video?.let { showLiked(LikedVideos.isLiked(it.card)) }
        }

        private fun like(isLiked: Boolean) {
            val card = video?.card ?: return
            showLiked(isLiked)
            LikedVideos.setWithVideo(card, isLiked, video)
        }

        /** Double tap on left third seeks -N seconds; right third seeks +N seconds (no text overlay, instant keyframe resume) */
        private fun seekByDoubleTap(isLeft: Boolean) {
            val p = player ?: return
            if (!p.isCurrentMediaItemSeekable) return
            userHasSeeked = true
            waitingForNonBlackFrame = false
            val stepSec = PlusSettings.shortsDoubleTapSeekSeconds
            val deltaMs = if (isLeft) -stepSec * 1000L else stepSec * 1000L
            val dur = p.duration.takeIf { it > 0 && it != C.TIME_UNSET }
                ?: video?.durationMs?.takeIf { it > 0 }
                ?: Long.MAX_VALUE
            val target = (p.currentPosition + deltaMs).coerceIn(0L, dur)
            // Use a nearby keyframe to reduce decoding, without jumping to a distant one.
            val engine = com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine
            val fastSeek = engine.shortsDoubleTapSeekParameters()
            if (p.seekParameters != fastSeek) p.setSeekParameters(fastSeek)
            p.seekTo(target)
            // Playback-thread messages are ordered: this restores exact mode after the seek request.
            p.setSeekParameters(engine.shortsReleaseSeekParameters())
            if (!isStopped && !pausedForSources && !p.playWhenReady) p.playWhenReady = true
            updatePoster(isPlaying = p.playWhenReady)
            video?.positionMs = target
            if (dur > 0 && dur != Long.MAX_VALUE) showProgress(target, dur, false)
            binding.shortSeekIndicator.isVisible = false
        }

        /** Two touches like it, two more take it back */
        private fun likeAt(x: Float, y: Float) {
            like(!isLiked)
            if (PlusSettings.hapticsEnabled) {
                binding.root.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
            }
            if (!isLiked) return
            binding.shortHeart.apply {
                animate().cancel()
                translationX = x - width / 2f
                translationY = y - height / 2f - height / 3f
                rotation = (-15..15).random().toFloat()
                alpha = 1f
                scaleX = 0.4f
                scaleY = 0.4f
                isVisible = true
                animate().scaleX(1.1f).scaleY(1.1f).setDuration(160).withEndAction {
                    animate().scaleX(1.5f).scaleY(1.5f).alpha(0f).setStartDelay(250)
                        .setDuration(250).withEndAction {
                            animate().startDelay = 0
                            isVisible = false
                        }.start()
                }.start()
            }
        }

        /** One touch stops the video or lets it go on, but only when it is clear that no second one
         * comes. The video does not notice two of them. */
        private val singleTouch = Runnable {
            isTouched = false
            binding.shortVideo.performClick()
        }

        /** Waits for a second touch */
        private var isTouched = false
        private var isSecond = false
        private var lastLike = 0L

        private fun onDown() {
            isSecond = isTouched
            isTouched = false
            binding.root.removeCallbacks(singleTouch)
        }

        private fun onTouched(x: Float, y: Float) {
            // Whoever goes on touching after a like wants neither to stop it nor to take it back
            if (SystemClock.uptimeMillis() - lastLike < DOUBLE_MS) return
            // Nothing plays yet
            if (isWaiting) {
                binding.shortVideo.performClick()
                return
            }
            if (isSecond) {
                lastLike = SystemClock.uptimeMillis()
                val width = binding.root.width.coerceAtLeast(1)
                return when {
                    x < width * 0.33f -> seekByDoubleTap(isLeft = true)
                    x > width * 0.67f -> seekByDoubleTap(isLeft = false)
                    else -> likeAt(x, y)
                }
            }
            isTouched = true
            binding.root.postDelayed(singleTouch, DOUBLE_MS)
        }

        /** A tap asked to play: the video view must be touchable and, once drawn, show the picture */
        private fun revealAfterUnpause() {
            binding.shortVideo.visibility = View.VISIBLE
            if (isWaiting || isStopped) return
            if (isRendered && player != null) revealVideoSurface()
            else if (!holdsStillFrame()) binding.shortVideo.alpha = ShortsStillFrame.SHOWN_ALPHA
        }

        /** Creating the players of all pages at once would make it lag, see [prepareNext] */
        private fun revealVideoSurface() {
            waitingForNonBlackFrame = false
            surface?.removeCallbacks(showVideo)
            if (holdsStillFrame()) {
                hideLivePictureUnderStill()
                return
            }
            binding.shortVideo.visibility = View.VISIBLE
            binding.shortVideo.alpha = 1f
            surface?.alpha = 1f
            hidePosterIfDrawn()
        }

        private fun scheduleDelayedFrameCapture(
            expectedPlayer: ExoPlayer,
            token: Int,
            delayMs: Long,
            attemptsLeft: Int,
        ) {
            val host = surface ?: binding.root
            host.postDelayed({
                if (token != blackCheckToken || player !== expectedPlayer || !isRendered) return@postDelayed
                if (video?.frame != null) return@postDelayed
                if (isSeeking) {
                    scheduleDelayedFrameCapture(expectedPlayer, token, 400L, attemptsLeft)
                    return@postDelayed
                }
                takeFrame(allowBehindPoster = true)
                if (video?.frame == null && attemptsLeft > 0) {
                    scheduleDelayedFrameCapture(expectedPlayer, token, 400L, attemptsLeft - 1)
                }
            }, delayMs)
        }

        private fun verifyNudgedFrame(
            expectedPlayer: ExoPlayer,
            token: Int,
            targetMs: Long,
            pollsLeft: Int,
        ) {
            val host = surface ?: binding.root
            host.postDelayed({
                if (token != blackCheckToken || player !== expectedPlayer || binding.shortVideo.player !== expectedPlayer) {
                    return@postDelayed
                }
                val settled = expectedPlayer.playbackState == Player.STATE_READY &&
                    expectedPlayer.currentPosition >= targetMs - 200L
                if (!settled && pollsLeft > 0) {
                    verifyNudgedFrame(expectedPlayer, token, targetMs, pollsLeft - 1)
                    return@postDelayed
                }
                inspectRenderedFrame(expectedPlayer, token)
            }, 80L)
        }

        private fun inspectRenderedFrame(expectedPlayer: ExoPlayer, token: Int) {
            if (token != blackCheckToken || player !== expectedPlayer || binding.shortVideo.player !== expectedPlayer) return
            if (isSeeking) {
                revealVideoSurface()
                updatePoster(isPlaying = true)
                return
            }
            val tex = surface as? TextureView
            val isBlack = tex?.let { ShortsFrameCheck.isTextureMostlyBlack(it) } == true
            if (isBlack) {
                val dur = expectedPlayer.duration.takeIf { it > 0 && it != C.TIME_UNSET }
                    ?: video?.durationMs
                    ?: 0L
                val target = ShortsFrameCheck.nextBlackIntroSeekMs(
                    currentPositionMs = expectedPlayer.currentPosition,
                    durationMs = dur,
                    nudgesUsed = blackIntroNudges,
                    userSeeked = userHasSeeked,
                )
                if (target != null) {
                    blackIntroNudges++
                    nonBlackStartMs = target
                    waitingForNonBlackFrame = true
                    expectedPlayer.setSeekParameters(SeekParameters.EXACT)
                    expectedPlayer.seekTo(target)
                    video?.positionMs = target
                    verifyNudgedFrame(expectedPlayer, token, target, pollsLeft = 6)
                    return
                }
                // Nudges exhausted or short clip: reveal so playback never stalls hidden,
                // and keep retrying frame capture until a non-black frame appears
                expectedPlayer.setSeekParameters(SeekParameters.DEFAULT)
                revealVideoSurface()
                updatePoster(expectedPlayer.playWhenReady)
                if (video?.frame == null) {
                    scheduleDelayedFrameCapture(expectedPlayer, token, delayMs = 350L, attemptsLeft = 4)
                }
                return
            }
            revealVideoSurface()
            if (video?.frame == null) {
                val host = surface ?: binding.root
                host.postDelayed({
                    if (token == blackCheckToken && player === expectedPlayer && isRendered && video?.frame == null) {
                        if (isSeeking) {
                            scheduleDelayedFrameCapture(expectedPlayer, token, delayMs = 350L, attemptsLeft = 2)
                        } else takeFrame(allowBehindPoster = true)
                    }
                }, FIRST_FRAME_MS)
            }
            updatePoster(expectedPlayer.playWhenReady)
        }

        fun start(isNeeded: Boolean = isCurrent) {
            val video = video ?: return
            if (player != null || deferFirstFrame) return
            val old = ready.remove(video)
            if (old == null && !isNeeded) return
            val new = old ?: players.create(binding.root.context, video)
            ShortsPositions.restore(video)
            if (ShortsPositions.saved(video) != null) wasPlayed = true
            val saved = ShortsPositions.saved(video)
            if (saved != null) {
                players.markPlayed(new)
                // A paused video stays exactly where it stopped; seeking it again can land on a
                // neighbouring frame and the picture moves
                if (old != null && isPlaying && abs(old.currentPosition - saved) > 50L) {
                    old.setSeekParameters(SeekParameters.EXACT)
                    old.seekTo(saved)
                }
            }
            leftCurrent = false
            showPoster(useFrame = video.frame != null)
            player = new
            isRendered = false
            waitingForNonBlackFrame = false
            val token = ++blackCheckToken
            hideVideo()
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (token != blackCheckToken || player !== new || binding.shortVideo.player !== new) return
                    isRendered = true
                    if (isCurrent && currentSince > 0L) {
                        Log.d(
                            SHORTS_PERF_TAG,
                            "first-frame site=${video.api.name} pos=$current ms=${SystemClock.uptimeMillis() - currentSince} ahead=${items.size - current - 1}"
                        )
                    }
                    if (isSeeking && scrubIssued) scrubFrameRendered = true
                    inspectRenderedFrame(new, token)
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (isCurrent) remember()
                    onError(bindingAdapterPosition)
                }
            }
            this.listener = listener
            new.addListener(listener)
            binding.shortVideo.resizeMode =
                if (video.isVertical) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else AspectRatioFrameLayout.RESIZE_MODE_FIT
            if (isWaiting || isStopped) new.playWhenReady = false
            prepareSurface()
            binding.shortVideo.player = new
            // Always touchable: a paused or not yet started video is unpaused by a tap on this view
            binding.shortVideo.visibility = View.VISIBLE
            binding.shortVideo.alpha = ShortsStillFrame.videoAlpha(holdsStillFrame())
            // A player that was kept already has its picture. Putting it on the same surface again
            // does not always report a first frame, so the poster would stay on top of the video.
            if (old != null) {
                val host = surface ?: binding.root
                host.postDelayed({
                    if (token != blackCheckToken || player !== new || binding.shortVideo.player !== new) return@postDelayed
                    if (isRendered) return@postDelayed
                    if (new.playbackState == Player.STATE_READY || new.playbackState == Player.STATE_BUFFERING) {
                        isRendered = true
                        inspectRenderedFrame(new, token)
                    }
                }, 120L)
            }
            // It was loaded before, so its length is there before the page is
            if (new.duration > 0) {
                video.durationMs = new.duration
                show(new.currentPosition, new.duration)
            }
            update()
        }

        fun update() {
            if (isCurrent && player != null) {
                wasPlayed = true
                players.markPlayed(player!!)
                if (leftCurrent) {
                    leftCurrent = false
                    val p = player!!
                    val duration = p.duration
                    if (duration > 0) show(p.currentPosition, duration)
                }
            } else if (!isCurrent && player != null && wasPlayed && !leftCurrent) {
                leftCurrent = true
                // Stop here before changing pages; neither the video nor its picture rewinds
                player?.playWhenReady = false
                if (isSeeking) finishInterruptedSeek()
                takeFrame()
                savePosition()
            }
            if (!isCurrent) {
                // Keep poster/frame visible above PlayerView until a real video frame is rendered on the surface.
                val hasCapturedFrame = video?.frame?.let { !it.isRecycled } == true
                if (hasCapturedFrame || !isRendered) {
                    if (!binding.shortPoster.isVisible || binding.shortPoster.alpha != 1f || isFading) {
                        showPoster(useFrame = hasCapturedFrame)
                    }
                }
            }
            if (player == null && isCurrent && this in active) return start()
            val player = player ?: return
            val isPlaying = isCurrent && isResumed && !opensCard && !isStopped && !isWaiting && !pausedForSources
            if ((player.volume == 0f) != isMuted) players.setMuted(player, isMuted)
            val wasPlaying = player.playWhenReady
            player.playWhenReady = isPlaying && !isSeeking
            if (wasPlaying && !player.playWhenReady) freezeProgress()
            else if (!wasPlaying && player.playWhenReady) {
                // Resume by animating from the place where the timeline stopped
                val duration = player.duration
                val position = player.currentPosition
                val line = binding.shortProgress
                if (duration > 0) {
                    val share = (position.toFloat() / duration).coerceIn(0f, 1f)
                    if (share > line.scaleX) {
                        line.animate().cancel()
                        line.animate().scaleX(share).setInterpolator(LinearInterpolator())
                            .setDuration(PROGRESS_MS).start()
                    }
                }
            }
            binding.shortVideo.keepScreenOn = isPlaying
            binding.showSound(isMuted)
            if (isPlaying && isRendered && binding.shortPoster.isVisible) revealVideoSurface()
            // Unpausing always brings the live picture back, even when no poster is on top of it
            if (isPlaying && binding.shortVideo.alpha != ShortsStillFrame.SHOWN_ALPHA &&
                (isRendered || !holdsStillFrame())
            ) {
                binding.shortVideo.visibility = View.VISIBLE
                binding.shortVideo.alpha = ShortsStillFrame.SHOWN_ALPHA
            }
            updatePoster(isPlaying)
            if (isCurrent && player.playerError != null) binding.root.post { onError(bindingAdapterPosition) }
        }

        private val videoSeek = SeekListener(isBar = false)
        private val barSeek = SeekListener(isBar = true)

        /** A swipe to the side goes through the video, a touch stops it
         * @param isBar The video follows the finger exactly */
        private inner class SeekListener(private val isBar: Boolean) : View.OnTouchListener {
            private val slop = ViewConfiguration.get(binding.root.context).scaledTouchSlop
            private var downX = 0f
            private var downY = 0f
            private var from = 0L
            private var target = 0L

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouch(view: View, event: MotionEvent): Boolean {
                val player = player
                val duration = player?.duration?.takeIf { it > 0 } ?: 0
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        onDown()
                        downX = event.x
                        downY = event.y
                        from = player?.currentPosition ?: 0
                        target = from
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (player == null || duration == 0L || view.width == 0) return true
                        val moved = event.x - downX
                        if (!isSeeking) {
                            // Rather the next video if it goes down at the same time
                            // The next video if it goes up or down at the same time, only a swipe
                            // that is clearly to the side looks for a place
                            if (abs(moved) < slop || abs(moved) <
                                (if (isBar) 1.5f else SIDE_RATIO) * abs(event.y - downY)
                            ) return true
                            begin(player)
                            // Starts where it is and does not jump
                            downX = event.x
                            view.parent.requestDisallowInterceptTouchEvent(true)
                        }
                        target = if (isBar) (event.x / view.width * duration).toLong()
                        else from + ((event.x - downX) / view.width *
                                minOf(duration, MAX_SWIPE_MS)).toLong()
                        // The very end would start it again
                        target = target.coerceIn(0, (duration - LAST_MS).coerceAtLeast(0))
                        // The yellow line follows every touch event; only the decoder is throttled
                        visualSeekTarget = target
                        show(target, duration)
                        follow(target)
                    }

                    MotionEvent.ACTION_UP -> when {
                        isSeeking -> end(target)
                        abs(event.x - downX) < slop && abs(event.y - downY) < slop ->
                            if (isBar && duration > 0 && view.width > 0) {
                                val place = (event.x / view.width * duration).toLong()
                                    .coerceIn(0, (duration - LAST_MS).coerceAtLeast(0))
                                end(place)
                            } else onTouched(event.x, event.y)
                    }

                    MotionEvent.ACTION_CANCEL ->
                        if (isSeeking) end(target)
                }
                return true
            }
        }

        var isSeeking = false
            private set
        private var lastSeek = 0L
        private var askedFor = -1L
        private var scrubIssued = false
        private var scrubFrameRendered = false
        private var seekTarget = 0L
        private var visualSeekTarget: Long? = null
        private var scrubPending = false
        private val scrubFlush = Runnable {
            scrubPending = false
            if (isSeeking) follow(seekTarget)
        }

        private fun cancelSettle() {
            binding.root.removeCallbacks(scrubFlush)
            scrubPending = false
        }

        /**
         * Fast keyframe preview: Media3 coalesces keyframe seeks while the finger moves.
         * The throttle never waits for a decoded frame, and always sends the latest position.
         */
        private fun follow(position: Long) {
            val player = player ?: return
            if (!isSeeking) return
            val target = position.coerceAtLeast(0L)
            seekTarget = target
            visualSeekTarget = target
            if (scrubIssued && target == askedFor) {
                cancelSettle()
                return
            }
            if (scrubPending) return
            val now = SystemClock.uptimeMillis()
            val delay = ShortsScrubCoalescer.delayUntilNext(
                scrubIssued, lastSeek, now, player.duration.coerceAtLeast(0L)
            )
            if (delay > 0L) {
                scrubPending = true
                binding.root.postDelayed(scrubFlush, delay)
                return
            }
            if (!player.isCurrentMediaItemSeekable) return
            lastSeek = now
            askedFor = target
            scrubIssued = true
            if (!player.isScrubbingModeEnabled) player.setScrubbingModeEnabled(true)
            val parameters = com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine.dragSeekParameters()
            if (player.seekParameters != parameters) {
                player.setSeekParameters(parameters)
            }
            player.seekTo(target)
        }

        private fun begin(player: ExoPlayer) {
            isSeeking = true
            userHasSeeked = true
            waitingForNonBlackFrame = false
            freezeProgress()
            SeekPoints.stop()
            ShortsAhead.stop()
            aheadShown = null
            cancelSettle()
            askedFor = -1
            scrubIssued = false
            scrubFrameRendered = false
            seekTarget = player.currentPosition
            visualSeekTarget = player.currentPosition
            player.playWhenReady = false
            player.setSeekParameters(com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine.dragSeekParameters())
            player.setScrubbingModeEnabled(true)
            // Looking for a place shows the live picture, also when a still frame hid it
            binding.shortVideo.visibility = View.VISIBLE
            binding.shortVideo.alpha = ShortsStillFrame.SHOWN_ALPHA
            updatePoster(isPlaying = true)
        }

        private var shownTime: Pair<Long, Long>? = null

        /** How much of the video is over on the left and its length on the right, always while the
         * finger looks for a place
         * @param position Negative if there is nothing to show */
        private fun showTime(position: Long, duration: Long) {
            val isShown = position >= 0 && duration > 0
            val time = if (isShown) position / 1000 to duration / 1000 else null
            if (time == shownTime && isShown == binding.shortPassed.isVisible) return
            shownTime = time
            binding.showTimes(position, duration, isShown)
        }

        private fun show(position: Long, duration: Long) {
            showTime(position, duration)
            showProgress(position, duration, false)
        }

        private var progressFrozen = false

        /** Keep exactly the place that is on screen now */
        private fun freezeProgress() {
            val line = binding.shortProgress
            val displayed = line.scaleX
            line.animate().cancel()
            line.scaleX = displayed
            progressFrozen = true
        }

        /** @param isSmooth Moves there without steps, but never backwards */
        private fun showProgress(position: Long, duration: Long, isSmooth: Boolean) {
            val line = binding.shortProgress
            val share = if (duration <= 0) 0f
            else (position.toFloat() / duration).coerceIn(0f, 1f)
            line.animate().cancel()
            if (isSmooth && isSeeking) return
            if (!isSmooth) progressFrozen = false
            if (isSmooth && player?.playWhenReady != true) {
                // Only initialize or reset a paused timeline; never advance it
                if (share < line.scaleX || (line.scaleX == 0f && !progressFrozen)) {
                    line.scaleX = share
                }
                return
            }
            progressFrozen = false
            if (isSmooth && share > line.scaleX && line.scaleX > 0f) {
                line.animate().scaleX(share).setInterpolator(LinearInterpolator())
                    .setDuration(PROGRESS_MS).start()
            } else line.scaleX = share
        }

        private fun hideSeeking(wasDrag: Boolean = isSeeking) {
            isSeeking = false
            cancelSettle()
            player?.let {
                if (it.isScrubbingModeEnabled) it.setScrubbingModeEnabled(false)
                val parameters = com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine.shortsReleaseSeekParameters()
                if (it.seekParameters != parameters) it.setSeekParameters(parameters)
            }
        }

        private fun finishInterruptedSeek() {
            val target = visualSeekTarget ?: seekTarget
            hideSeeking(wasDrag = true)
            player?.let { p ->
                val engine = com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine
                val current = p.currentPosition
                val ready = p.playbackState == Player.STATE_READY
                val preview = scrubIssued && scrubFrameRendered && ready
                val seekAgain = engine.needsShortsReleaseSeek(preview, current, target, ready)
                val pos = engine.resolveShortsReleasePosition(preview, current, target, ready)
                if (p.isCurrentMediaItemSeekable && seekAgain) {
                    p.setSeekParameters(engine.shortsReleaseSeekParameters())
                    p.seekTo(pos)
                }
                video?.let { ShortsPositions.save(it, p, override = pos) }
            }
            scrubIssued = false
            scrubFrameRendered = false
            askedFor = -1L
            visualSeekTarget = null
        }

        private fun end(position: Long) {
            val wasDrag = isSeeking
            userHasSeeked = true
            waitingForNonBlackFrame = false
            hideSeeking(wasDrag)
            player?.let { player ->
                if (player.isCurrentMediaItemSeekable) {
                    val engine = com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine
                    val rendered = player.currentPosition
                    val finger = position.coerceAtLeast(0L)
                    val preview = wasDrag && scrubIssued && scrubFrameRendered &&
                        player.playbackState == Player.STATE_READY
                    val ready = player.playbackState == Player.STATE_READY
                    val exactPos = if (wasDrag) {
                        engine.resolveShortsReleasePosition(preview, rendered, finger, ready)
                    } else finger
                    val seekAgain = if (wasDrag) {
                        engine.needsShortsReleaseSeek(preview, rendered, finger, ready)
                    } else {
                        engine.needsReleaseSeek(
                            afterPreview = false,
                            renderedPositionMs = rendered,
                            fingerPositionMs = finger
                        )
                    }
                    // Drag previews are fast keyframes; on release, correct anything over 350 ms off.
                    if (seekAgain) {
                        player.setSeekParameters(engine.shortsReleaseSeekParameters())
                        player.seekTo(exactPos)
                    }
                    if (isCurrent && isResumed && !opensCard && !pausedForSources && this in active) {
                        isStopped = false
                        if (!isWaiting) player.playWhenReady = true
                    }
                    video?.let { ShortsPositions.save(it, player, override = exactPos) }
                    val duration = player.duration
                    if (duration > 0) show(exactPos, duration)
                }
                updatePoster(isPlaying = true)
            }
            askedFor = -1L
            scrubIssued = false
            scrubFrameRendered = false
            visualSeekTarget = null
            // Whoever looks for a place wants to see it
            isStopped = false
            update()
        }

        fun updateProgress() {
            val player = player ?: return
            if (isSeeking) return
            val duration = player.duration
            if (duration <= 0) return
            showTime(player.currentPosition, duration)
            video?.durationMs = duration
            showProgress(player.currentPosition, duration, true)
        }

        /** Gives the player back, it goes on with the next page that shows this video */
        fun keep() {
            if (isSeeking) finishInterruptedSeek()
            val video = remember() ?: return
            val player = player ?: return
            blackCheckToken++
            waitingForNonBlackFrame = false
            if (isSeeking) hideSeeking()
            listener?.let { player.removeListener(it) }
            player.playWhenReady = false
            freezeProgress()
            showPoster(useFrame = video.frame != null)
            isRendered = false
            binding.shortVideo.player = null
            binding.shortVideo.keepScreenOn = false
            this.player = null
            ready.put(video, player)?.let { players.retire(it) }
        }

        fun release() {
            if (isSeeking) finishInterruptedSeek()
            takeFrame()
            savePosition()
            blackCheckToken++
            waitingForNonBlackFrame = false
            if (isSeeking) hideSeeking()
            isRendered = false
            showPoster(useFrame = true)
            binding.shortVideo.player = null
            binding.shortVideo.keepScreenOn = false
            hideVideo()
            player?.let { old ->
                listener?.let { old.removeListener(it) }
                players.retire(old, deferStop = isMoving)
            }
            player = null
            // Hiding it would let it blink when the page is there again
            video?.let { show(it.positionMs, it.durationMs) }
        }
    }
}
