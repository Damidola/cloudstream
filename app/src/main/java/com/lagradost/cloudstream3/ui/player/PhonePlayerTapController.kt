package com.lagradost.cloudstream3.ui.player

/** Phone main-player tap state machine. Distance between taps does not matter within one side. */
internal class PhonePlayerTapController(
    private val clock: () -> Long,
    private val schedule: (Runnable, Long) -> Unit,
    private val unschedule: (Runnable) -> Unit,
    private val onSeek: (Boolean) -> Unit,
) {
    enum class Zone { LEFT, CENTER, RIGHT }

    companion object {
        const val PHONE_DOUBLE_TAP_WINDOW_MS = 280L
        const val PHONE_SEEK_CHAIN_WINDOW_MS = 650L

        fun zone(x: Float, width: Int): Zone = when {
            width <= 0 -> Zone.CENTER
            x < width * 0.35f -> Zone.LEFT
            x > width * 0.65f -> Zone.RIGHT
            else -> Zone.CENTER
        }
    }

    private class Pending(val zone: Zone, val time: Long, val action: () -> Unit)

    private var pending: Pending? = null
    private var timer: Runnable? = null
    private var touching = false
    private var suspended: Pending? = null
    private var suspendedSameSide = false
    private var chain: Zone? = null
    private var chainAt = 0L
    private var touchChain: Zone? = null

    private fun within(start: Long, now: Long, window: Long): Boolean =
        now >= start && now - start <= window

    private fun clearPending() {
        val old = timer
        timer = null
        pending = null
        if (old != null) unschedule(old)
    }

    private fun defer(zone: Zone, action: () -> Unit) {
        clearPending()
        val p = Pending(zone, clock(), action)
        pending = p
        val runnable = Runnable {
            if (pending === p) {
                pending = null
                timer = null
                p.action()
            }
        }
        timer = runnable
        schedule(runnable, PHONE_DOUBLE_TAP_WINDOW_MS)
    }

    /** Suspend the first tap before the second finger can lift past the timeout. */
    fun onDown(x: Float, width: Int, locked: Boolean) {
        if (locked) {
            reset()
            return
        }
        val now = clock()
        val z = zone(x, width)
        suspended = pending
        clearPending()
        touching = true
        suspendedSameSide = suspended?.let {
            z != Zone.CENTER && it.zone == z && within(it.time, now, PHONE_DOUBLE_TAP_WINDOW_MS)
        } ?: false
        touchChain = chain?.takeIf {
            z == it && within(chainAt, now, PHONE_SEEK_CHAIN_WINDOW_MS)
        }
    }

    fun onTap(x: Float, width: Int, locked: Boolean, onSingleTap: () -> Unit): Boolean {
        val now = clock()
        val z = zone(x, width)
        val previous = if (touching) suspended else pending
        val isSecond = if (touching) {
            suspendedSameSide
        } else {
            previous?.let {
                z != Zone.CENTER && it.zone == z && within(it.time, now, PHONE_DOUBLE_TAP_WINDOW_MS)
            } ?: false
        }
        val selectedChain = if (touching) {
            touchChain
        } else {
            chain?.takeIf { z == it && within(chainAt, now, PHONE_SEEK_CHAIN_WINDOW_MS) }
        }

        touching = false
        suspended = null
        suspendedSameSide = false
        touchChain = null
        clearPending()

        if (locked) {
            chain = null
            onSingleTap()
            return false
        }

        if (z != Zone.CENTER &&
            (selectedChain == z || (isSecond && previous?.zone == z))
        ) {
            chain = z
            chainAt = now
            onSeek(z == Zone.LEFT)
            return true
        }

        chain = null
        // Separate taps in different zones preserve the earlier single-tap action and its order.
        previous?.action?.invoke()
        if (z == Zone.CENTER) {
            onSingleTap()
        } else {
            defer(z, onSingleTap)
        }
        return false
    }

    /** Cancel pending taps when the gesture or player ends abnormally. */
    fun reset() {
        clearPending()
        touching = false
        suspended = null
        suspendedSameSide = false
        chain = null
        touchChain = null
    }
}
