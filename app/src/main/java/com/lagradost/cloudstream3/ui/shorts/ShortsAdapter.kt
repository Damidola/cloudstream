package com.lagradost.cloudstream3.ui.shorts

import android.annotation.SuppressLint
import android.view.LayoutInflater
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.ItemShortBinding
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage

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
            update()
        }

    private var isStopped = false
    private var isMuted = false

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
        active.forEach { it.release() }
        active.clear()
    }

    /** Called a few times each second */
    fun updateProgress() = active.forEach { it.updateProgress() }

    inner class Holder(private val binding: ItemShortBinding) :
        RecyclerView.ViewHolder(binding.root) {
        private var video: ShortVideo? = null
        private var player: ExoPlayer? = null
        private val isCurrent get() = bindingAdapterPosition == current

        fun bind(video: ShortVideo) {
            if (this.video !== video) release()
            this.video = video
            binding.apply {
                shortTitle.text = video.card.name
                shortSite.text = video.card.apiName
                shortPoster.isVisible = true
                shortPoster.loadImage(video.card.posterUrl, video.card.posterHeaders)
                shortProgress.progress = 0
                shortOpen.setOnClickListener { onOpen(video) }
                shortInfo.setOnClickListener { onOpen(video) }
                shortSave.setOnClickListener { onSave(video) }
                shortSound.setOnClickListener {
                    isMuted = !isMuted
                    this@ShortsAdapter.update()
                }
                shortVideo.setOnClickListener {
                    isStopped = !isStopped
                    update()
                }
            }
            if (this in active) start()
        }

        fun start() {
            val video = video ?: return
            if (player != null) return
            // The next videos only need enough to start at once
            val buffer = DefaultLoadControl.Builder()
                .setBufferDurationsMs(5_000, 20_000, 500, 1_000).build()
            val new = ExoPlayer.Builder(binding.root.context.applicationContext)
                .setLoadControl(buffer).build()
            player = new
            new.repeatMode = Player.REPEAT_MODE_ONE
            new.setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true
            )
            new.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    binding.shortPoster.isVisible = false
                }

                override fun onPlayerError(error: PlaybackException) {
                    onError(bindingAdapterPosition)
                }
            })
            binding.shortVideo.resizeMode =
                if (video.isVertical) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else AspectRatioFrameLayout.RESIZE_MODE_FIT
            binding.shortVideo.player = new
            new.setMediaSource(
                ShortsViewModel.sourceOf(video.api, video.link)
                    .createMediaSource(ShortsViewModel.mediaOf(video.link))
            )
            new.prepare()
            update()
        }

        fun update() {
            val player = player ?: return
            val isPlaying = isCurrent && isResumed && !isStopped
            if (!isCurrent && player.currentPosition > 0) player.seekTo(0)
            player.volume = if (isMuted) 0f else 1f
            player.playWhenReady = isPlaying
            binding.shortPaused.isVisible = isCurrent && isStopped
            binding.shortVideo.keepScreenOn = isPlaying
            binding.shortSound.setImageResource(
                if (isMuted) R.drawable.ic_baseline_volume_mute_24 else R.drawable.ic_baseline_volume_up_24
            )
            if (isCurrent && player.playerError != null) binding.root.post { onError(bindingAdapterPosition) }
        }

        fun updateProgress() {
            val player = player ?: return
            val duration = player.duration
            if (duration > 0) binding.shortProgress.progress =
                (player.currentPosition * binding.shortProgress.max / duration).toInt()
        }

        fun release() {
            binding.shortVideo.player = null
            binding.shortVideo.keepScreenOn = false
            binding.shortPoster.isVisible = true
            player?.release()
            player = null
        }
    }
}
