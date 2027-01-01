package com.lagradost.cloudstream3.ui.shorts

/**
 * Rules that keep the TikTok feed from running into a dead end at the bottom:
 * how far ahead it looks, when the tag priority gives way so that videos keep coming,
 * and how long it waits before it tries again after a round without anything new.
 */
object ShortsFeedFlow {
    /** All workers look for more while fewer than this many videos are ahead */
    const val PREFETCH_AHEAD = 12

    /** With this few videos ahead the tag priority is relaxed, so the feed never stops */
    const val STARVING_AHEAD = 4

    /** After so many rounds in a row without anything new the tag priority is relaxed */
    const val EMPTY_ROUNDS_BEFORE_RELAX = 2

    /** A site that does not answer within this time is left behind for now */
    const val SOURCE_TIMEOUT_MS = 10_000L

    /** The longest a site is left alone after it did not answer */
    const val MAX_COOLDOWN_MS = 60_000L

    /** Waiting after a round without anything new while the user still has videos ahead */
    const val EMPTY_WAIT_MS = 2_000L

    /** Waiting after a round without anything new when the user is at or near the bottom */
    const val STARVING_WAIT_MS = 500L

    /** @param ahead Videos after the one on screen */
    fun isHungry(ahead: Int): Boolean = ahead < PREFETCH_AHEAD

    /** The user is on the last video or right before it */
    fun nearEnd(position: Int, size: Int): Boolean = size <= 0 || position >= size - 2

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
