package com.lagradost.cloudstream3.ui.shorts

/**
 * Rules that keep the TikTok feed from running into a dead end at the bottom:
 * how far ahead it looks, when the tag priority gives way so that videos keep coming,
 * and how long it waits before it tries again after a round without anything new.
 */
object ShortsFeedFlow {
    /** All workers look for more while fewer than this many videos are ahead */
    const val PREFETCH_AHEAD = 20

    const val FAST_WORKERS = 2
    const val NATIVE_CHECKS_AT_ONCE = 4
    const val RESERVE_WAIT_MS = 1_500L

    /** On cold start (0 videos in feed), serve ready disk reserve after 300ms while live workers fill behind */
    const val COLD_START_RESERVE_MS = 300L

    /** Below this many videos ahead, boost worker concurrency on fast sources so rapid swipes never hit bottom */
    const val BOOST_WORKERS_AHEAD = 10

    /** Strict upper bound on pre-prepared ExoPlayer instances so MediaCodec never exhausts on phones */
    const val MAX_PREPARED_PLAYERS = 2

    fun activeWorkers(
        ahead: Int,
        isOpen: Boolean,
        baseWorkers: Int = 7,
        calmWorkers: Int = 2,
        boostWorkers: Int = 10,
    ): Int {
        if (!isOpen || !isHungry(ahead)) return calmWorkers
        return if (ahead <= BOOST_WORKERS_AHEAD) boostWorkers else baseWorkers
    }

    /** With this few videos ahead the tag priority is relaxed, so the feed never stops */
    const val STARVING_AHEAD = 4

    /** After so many rounds in a row without anything new the tag priority is relaxed */
    const val EMPTY_ROUNDS_BEFORE_RELAX = 2

    /** A site that does not answer within this time is left behind for now */
    const val SOURCE_TIMEOUT_MS = 10_000L

    /** Recover a current video that keeps buffering, but never interrupt a pause or a page transition. */
    const val PLAYER_STALL_RECOVERY_MS = 10_000L

    /** Stop showing an endless spinner when the first feed result never arrives. */
    const val INITIAL_EMPTY_STATE_TIMEOUT_MS = 30_000L

    fun shouldShowInitialEmptyState(elapsedMs: Long, hasVideos: Boolean): Boolean =
        !hasVideos && elapsedMs >= INITIAL_EMPTY_STATE_TIMEOUT_MS

    /** Stop spinning as soon as a full initial search round (or empty source resolution) yields no videos. */
    fun shouldFinishInitialLoadWithoutVideos(hasVideos: Boolean, emptyRounds: Int): Boolean =
        !hasVideos && emptyRounds >= 1

    fun shouldRecoverPlayerStall(
        isPlaying: Boolean,
        isResumed: Boolean,
        hasPlayer: Boolean,
        isBuffering: Boolean,
        stalledForMs: Long,
    ): Boolean =
        isPlaying && isResumed && hasPlayer && isBuffering &&
            stalledForMs >= PLAYER_STALL_RECOVERY_MS

    /** The longest a site is left alone after it did not answer */
    const val MAX_COOLDOWN_MS = 60_000L

    /** Waiting after a round without anything new while the user still has videos ahead */
    const val EMPTY_WAIT_MS = 2_000L

    /** Waiting after a round without anything new when the user is at or near the bottom */
    const val STARVING_WAIT_MS = 500L

    /** @param ahead Videos after the one on screen */
    fun isHungry(ahead: Int): Boolean = ahead < PREFETCH_AHEAD

    /** Trigger pagination several items before the end so rapid swiping never stalls at the tail. */
    fun nearEnd(position: Int, size: Int): Boolean = size <= 0 || position >= size - 5

    fun prefetchAheadWindow(isLowRam: Boolean): Int = if (isLowRam) 14 else 30

    fun parallelCardChecks(isNative: Boolean, isLowRam: Boolean): Int = when {
        isLowRam -> 2
        isNative -> NATIVE_CHECKS_AT_ONCE
        else -> 3
    }

    fun preparedPlayersBudget(isLowRam: Boolean): Int =
        if (isLowRam) 1 else MAX_PREPARED_PLAYERS

    fun preloadStartWindow(isLowRam: Boolean): Int =
        if (isLowRam) 2 else 4

    /**
     * Pinned and selected tags keep their priority while there are enough videos ahead.
     * When the buffer runs low, or rounds keep coming back empty, non-matching videos
     * are let through again so swiping down never ends. Blocked tags stay blocked.
     */
    fun relaxTags(ahead: Int, emptyRounds: Int): Boolean =
        ahead <= STARVING_AHEAD || emptyRounds >= EMPTY_ROUNDS_BEFORE_RELAX

    fun emptyWaitMs(ahead: Int, emptyRounds: Int): Long =
        if (ahead <= STARVING_AHEAD) STARVING_WAIT_MS
        else if (emptyRounds >= EMPTY_ROUNDS_BEFORE_RELAX) EMPTY_WAIT_MS
        else EMPTY_WAIT_MS * 2

    /** While few videos are ahead, prioritize fast native Shorts plugins for instant playable clips */
    fun preferFastSources(ahead: Int): Boolean = ahead <= STARVING_AHEAD

    fun isDedicatedFastWorker(worker: Int): Boolean = worker in 0 until FAST_WORKERS

    /** Metadata already resolves the user's filters; otherwise retain the full media probe. */
    fun canSkipNativeProbe(
        native: Boolean,
        directMp4: Boolean,
        duration: Int?,
        exactDuration: Boolean,
        maxSeconds: Int,
        minSeconds: Int,
        requireVertical: Boolean,
        vertical: Boolean?,
        quality: Int,
        unknownQuality: Int,
        minQuality: Int,
        maxQuality: Int,
    ): Boolean {
        if (!native || !directMp4) return false
        if (requireVertical && vertical == false) return false
        if (FeedPick.isTooShort(duration, exactDuration)) return false
        if (duration == null) {
            if (maxSeconds > 0 || minSeconds > 0) return false
        } else {
            if (!ShortsFilter.mayFit(duration, exactDuration, maxSeconds, minSeconds)) return false
            if (!exactDuration) {
                if (minSeconds > 0 && duration < minSeconds) return false
                if (maxSeconds > 0 && duration > maxSeconds) return false
            }
        }
        val knownQuality = quality > 0 && quality != unknownQuality
        if (knownQuality) {
            if (quality < minQuality || quality > maxQuality) return false
        } else if (minQuality > 0) {
            return false
        }
        return true
    }

    /** How long a site rests after [breaks] failures in a row, never longer than [MAX_COOLDOWN_MS] */
    fun cooldownMs(breaks: Int, baseMs: Long): Long =
        (baseMs * breaks.coerceAtLeast(1)).coerceAtMost(MAX_COOLDOWN_MS)

    data class PurgeResult<T>(
        val kept: List<T>,
        val removed: List<T>,
        val removedCurrent: Boolean,
    )

    /** Purges blocked videos from [currentPosition] onward while keeping already-passed items intact */
    fun <T> purgeFrom(items: List<T>, currentPosition: Int, isBlocked: (T) -> Boolean): PurgeResult<T> {
        if (items.isEmpty()) return PurgeResult(emptyList(), emptyList(), false)
        val current = currentPosition.coerceAtLeast(0)
        val kept = ArrayList<T>(items.size)
        val removed = ArrayList<T>()
        var removedCurrent = false
        for (index in items.indices) {
            val item = items[index]
            if (index >= current && isBlocked(item)) {
                removed += item
                if (index == current) removedCurrent = true
            } else {
                kept += item
            }
        }
        return PurgeResult(kept, removed, removedCurrent)
    }
}
