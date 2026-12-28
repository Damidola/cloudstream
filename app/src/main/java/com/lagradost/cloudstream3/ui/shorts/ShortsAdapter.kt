package com.lagradost.cloudstream3.ui.shorts

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.ItemShortBinding
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.search.SearchFilterEngine
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import kotlin.math.abs

/** So many videos after the one on screen are already loading */
private const val PREPARED = 5

/** How far a swipe over the whole screen goes, so that long videos do not jump too much */
private const val MAX_SWIPE_MS = 300_000L

/** Every page has its own player, so the next video is already there when it is swiped to */
@OptIn(UnstableApi::class)
class ShortsAdapter(
    private val onOpen: (ShortVideo) -> Unit,
    private val onSave: (ShortVideo) -> Unit,
    /** The video at this position does not play */
    private val onError: (Int) -> Unit,
) : RecyclerView.Adapter<ShortsAdapter.Holder>() {
    private var items: List<ShortVideo> = emptyList()

    /** Those on screen and next to it */
    private val active = HashSet<Holder>()

    var current = 0
        set(value) {
            field = value
            isStopped = false
            update()
        }

    /** The page is visible */
    var isResumed = false
        set(value) {
            field = value
            if (!value) releaseReady()
            update()
        }

    private var isStopped = false
    private var isMuted = false

    private fun audioOf(context: Context) = context.getSystemService(AudioManager::class.java)

    private fun isSilent(context: Context) =
        isMuted || audioOf(context)?.getStreamVolume(AudioManager.STREAM_MUSIC) == 0

    private fun toggleSound(context: Context) {
        isMuted = !isSilent(context)
        val audio = audioOf(context) ?: return
        if (isMuted || audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0) return
        // The phone itself is silent, so only turning on the video would do nothing
        safe {
            audio.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                (audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 3).coerceAtLeast(1),
                AudioManager.FLAG_SHOW_UI
            )
        }
    }

    /** Keeps where the current video is */
    fun remember(): ShortVideo? = active.firstOrNull { it.isCurrent }?.remember()

    private fun update() = active.toList().forEach { it.update() }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(new: List<ShortVideo>) {
        val old = items
        items = new
        val isLonger = new.size >= old.size && old.indices.all { old[it] === new[it] }
        // What is playing must not be touched when more was found
        if (isLonger) notifyItemRangeInserted(old.size, new.size - old.size)
        else notifyDataSetChanged()
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemShortBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    override fun onViewAttachedToWindow(holder: Holder) {
        active += holder
        holder.start()
    }

    override fun onViewDetachedFromWindow(holder: Holder) {
        active -= holder
        holder.release()
    }

    override fun onViewRecycled(holder: Holder) = holder.release()

    fun release() {
        releaseReady()
        active.forEach { it.release() }
        active.clear()
    }

    /** Called a few times each second */
    fun updateProgress() {
        active.forEach { it.updateProgress() }
        prepareNext()
    }

    /** Players of the next videos that are not on a page yet, they are already loading.
     * Without a page they do not need a decoder. */
    private val ready = LinkedHashMap<ShortVideo, ExoPlayer>()

    private fun createPlayer(context: Context, video: ShortVideo): ExoPlayer {
        // There are many at the same time, so none of them may use much memory
        val buffer = DefaultLoadControl.Builder()
            .setBufferDurationsMs(5_000, 15_000, 500, 1_000)
            .setTargetBufferBytes(8 * 1024 * 1024).build()
        return ExoPlayer.Builder(context.applicationContext).setLoadControl(buffer).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true
            )
            setMediaSource(
                ShortsViewModel.sourceOf(video.api, video.link)
                    .createMediaSource(ShortsViewModel.mediaOf(video.link)),
                video.positionMs
            )
            prepare()
        }
    }

    /** One after the other, and only when the video on screen has enough */
    private fun prepareNext() {
        val holder = active.firstOrNull { it.isCurrent } ?: return
        val wanted = (current + 1..current + PREPARED).mapNotNull { items.getOrNull(it) }
        for (video in ready.keys.toList()) if (video !in wanted) ready.remove(video)?.release()
        if (!isResumed || !holder.isLoaded) return
        if (ready.values.any { it.playbackState == Player.STATE_BUFFERING }) return
        val next = wanted.firstOrNull { video ->
            video !in ready && active.none { it.shows(video) }
        } ?: return
        ready[next] = createPlayer(holder.itemView.context, next)
    }

    private fun releaseReady() {
        ready.values.forEach { it.release() }
        ready.clear()
    }

    inner class Holder(private val binding: ItemShortBinding) :
        RecyclerView.ViewHolder(binding.root) {
        private var video: ShortVideo? = null
        private var player: ExoPlayer? = null
        val isCurrent get() = bindingAdapterPosition == current

        /** Enough to load something else at the same time */
        val isLoaded: Boolean
            get() = player?.let { !it.isLoading || it.totalBufferedDuration > 4_000 } ?: false

        fun shows(other: ShortVideo) = video === other

        fun remember(): ShortVideo? {
            player?.let { video?.positionMs = it.currentPosition }
            return video
        }


        fun bind(video: ShortVideo) {
            if (this.video !== video) release()
            this.video = video
            binding.apply {
                shortTitle.text = video.card.name
                shortSite.text = siteTitle(video.card.apiName)
                shortPoster.isVisible = true
                shortPoster.loadImage(video.card.posterUrl, video.card.posterHeaders)
                shortProgress.progress = 0
                shortOpen.setOnClickListener { onOpen(video) }
                shortSave.setOnClickListener { onSave(video) }
                shortSound.setOnClickListener {
                    toggleSound(it.context)
                    this@ShortsAdapter.update()
                }
                // Everything that is not a button
                shortVideo.setOnClickListener {
                    isStopped = !isStopped
                    update()
                }
                shortVideo.setOnTouchListener(SeekListener(isBar = false))
                shortSeek.setOnTouchListener(SeekListener(isBar = true))
            }
            if (this in active) start()
        }

        fun start() {
            val video = video ?: return
            if (player != null) return
            val new = ready.remove(video) ?: createPlayer(binding.root.context, video)
            player = new
            new.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    binding.shortPoster.isVisible = false
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (isCurrent) remember()
                    onError(bindingAdapterPosition)
                }
            })
            binding.shortVideo.resizeMode =
                if (video.isVertical) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else AspectRatioFrameLayout.RESIZE_MODE_FIT
            binding.shortVideo.player = new
            update()
        }

        fun update() {
            val player = player ?: return
            val isPlaying = isCurrent && isResumed && !isStopped
            if (!isCurrent && bindingAdapterPosition != RecyclerView.NO_POSITION) {
                video?.positionMs = 0
                if (player.currentPosition > 0) player.seekTo(0)
            }
            player.volume = if (isMuted) 0f else 1f
            player.playWhenReady = isPlaying && !isSeeking
            binding.shortPaused.isVisible = isCurrent && isStopped
            binding.shortVideo.keepScreenOn = isPlaying
            binding.shortSound.setImageResource(
                if (isSilent(binding.root.context)) R.drawable.ic_baseline_volume_off_24
                else R.drawable.ic_baseline_volume_up_24
            )
            if (isCurrent && player.playerError != null) binding.root.post { onError(bindingAdapterPosition) }
        }

        /** A swipe to the side goes through the video, a touch stops it
         * @param isBar The video follows the finger exactly */
        private inner class SeekListener(private val isBar: Boolean) : View.OnTouchListener {
            private val slop = ViewConfiguration.get(binding.root.context).scaledTouchSlop
            private var downX = 0f
            private var downY = 0f
            private var from = 0L
            private var target = 0L
            private var lastSeek = 0L

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouch(view: View, event: MotionEvent): Boolean {
                val player = player
                val duration = player?.duration?.takeIf { it > 0 } ?: 0
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        from = player?.currentPosition ?: 0
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (player == null || duration == 0L || view.width == 0) return true
                        val moved = event.x - downX
                        if (!isSeeking) {
                            if (abs(moved) < slop || abs(moved) < abs(event.y - downY)) return true
                            begin(player)
                            view.parent.requestDisallowInterceptTouchEvent(true)
                        }
                        target = if (isBar) (event.x / view.width * duration).toLong()
                        else from + (moved / view.width * minOf(duration, MAX_SWIPE_MS)).toLong()
                        target = target.coerceIn(0, duration)
                        show(target, duration)
                        val now = SystemClock.uptimeMillis()
                        if (now - lastSeek > 200) {
                            lastSeek = now
                            player.seekTo(target)
                        }
                    }

                    MotionEvent.ACTION_UP -> when {
                        isSeeking -> end(target)
                        abs(event.x - downX) < slop && abs(event.y - downY) < slop ->
                            binding.shortVideo.performClick()
                    }

                    MotionEvent.ACTION_CANCEL -> if (isSeeking) end(target)
                }
                return true
            }
        }

        private var isSeeking = false

        private fun begin(player: ExoPlayer) {
            isSeeking = true
            player.playWhenReady = false
            // Fast while the finger moves
            player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            binding.shortTime.isVisible = true
            binding.shortInfo.alpha = 0.3f
            binding.shortProgress.trackThickness = (6 * binding.root.resources.displayMetrics.density).toInt()
        }

        private fun show(position: Long, duration: Long) {
            fun clock(ms: Long) = SearchFilterEngine.formatClock((ms / 1000).toInt())
            binding.shortTime.text = "${clock(position)} / ${clock(duration)}"
            binding.shortProgress.progress =
                (position * binding.shortProgress.max / duration).toInt()
        }

        private fun hideSeeking() {
            isSeeking = false
            binding.shortTime.isVisible = false
            binding.shortInfo.alpha = 1f
            binding.shortProgress.trackThickness = (2 * binding.root.resources.displayMetrics.density).toInt()
        }

        private fun end(position: Long) {
            hideSeeking()
            player?.setSeekParameters(SeekParameters.EXACT)
            player?.seekTo(position)
            update()
        }

        fun updateProgress() {
            val player = player ?: return
            if (isSeeking) return
            val duration = player.duration
            if (duration > 0) binding.shortProgress.progress =
                (player.currentPosition * binding.shortProgress.max / duration).toInt()
        }

        fun release() {
            if (isSeeking) hideSeeking()
            binding.shortVideo.player = null
            binding.shortVideo.keepScreenOn = false
            binding.shortPoster.isVisible = true
            player?.release()
            player = null
        }
    }
}
