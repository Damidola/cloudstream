package com.lagradost.cloudstream3.ui.shorts

/**
 * Keeps the TikTok feed mixed. Fast Shorts plugins may be preferred while the buffer is low, but
 * only while they are not already most of the recent videos, so regular sites keep their share.
 */
internal class ShortsDiversity(private val window: Int = WINDOW) {
    private val recent = ArrayDeque<Boolean>()

    @Synchronized
    fun record(nativeShorts: Boolean) {
        recent.addLast(nativeShorts)
        while (recent.size > window) recent.removeFirst()
    }

    /** True when Shorts plugins already make up more than [MAX_NATIVE_SHARE] of the recent videos. */
    @Synchronized
    fun nativeDominates(): Boolean {
        if (recent.size < MIN_SAMPLE) return false
        val native = recent.count { it }
        return native.toDouble() / recent.size > MAX_NATIVE_SHARE
    }

    @Synchronized
    fun nativeShare(): Double = if (recent.isEmpty()) 0.0 else recent.count { it }.toDouble() / recent.size

    @Synchronized
    fun clear() = recent.clear()

    companion object {
        const val WINDOW = 12
        const val MIN_SAMPLE = 4
        const val MAX_NATIVE_SHARE = 0.5

        /** Fast-source preference is dropped while Shorts plugins dominate the recent feed. */
        fun allowFastPreference(requested: Boolean, nativeDominates: Boolean): Boolean =
            requested && !nativeDominates
    }
}
