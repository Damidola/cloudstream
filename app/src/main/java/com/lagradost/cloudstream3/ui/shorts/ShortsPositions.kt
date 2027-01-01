package com.lagradost.cloudstream3.ui.shorts

import android.graphics.Bitmap
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** Playback positions of the Shorts feed for this session, also across replacement links. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object ShortsPositions {
    private const val LIMIT = 1_000
    val savedPositions = LinkedHashMap<String, Long>()
    private val frameCache = object : android.util.LruCache<String, Bitmap>(
        com.lagradost.cloudstream3.utils.MemoryBudget.current().shortsFrameBytes
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount.coerceAtLeast(1)
    }

    fun trimFrames(part: Int) {
        if (part <= 0) frameCache.evictAll()
        else frameCache.trimToSize((frameCache.maxSize() / part).coerceAtLeast(0))
    }

    private fun key(video: ShortVideo) = video.card.url.ifBlank {
        video.api.name + "|" + video.card.name
    }

    internal fun resumable(position: Long, duration: Long, ended: Boolean = false): Long? =
        position.takeIf {
            it > 500L && !ended && (duration <= 0L || it < duration - 300L)
        }

    fun save(video: ShortVideo, player: ExoPlayer, override: Long? = null) {
        if (player.mediaItemCount == 0) return
        val position = (override ?: player.currentPosition).coerceAtLeast(0L)
        val duration = player.duration.takeIf { it > 0 } ?: video.durationMs
        video.durationMs = duration
        val saved = resumable(
            position, duration,
            ended = override == null && player.playbackState == Player.STATE_ENDED
        )
        val key = key(video)
        if (saved != null) {
            savedPositions.remove(key)
            savedPositions[key] = saved
            video.positionMs = saved
            while (savedPositions.size > LIMIT) {
                val oldest = savedPositions.keys.first()
                savedPositions.remove(oldest)
                frameCache.remove(oldest)
            }
        } else {
            savedPositions.remove(key)
            video.positionMs = 0L
        }
        video.frame?.takeIf { !it.isRecycled }?.let { frameCache.put(key, it) }
    }

    fun restore(video: ShortVideo): Long {
        val key = key(video)
        savedPositions[key]?.let { video.positionMs = it }
        if (video.frame == null || video.frame?.isRecycled == true) {
            frameCache.get(key)?.takeIf { !it.isRecycled }?.let { video.frame = it }
        }
        return video.positionMs
    }

    fun saved(video: ShortVideo): Long? = savedPositions[key(video)]
}
