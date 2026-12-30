
package com.lagradost.cloudstream3.ui.home

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Moves between the two existing lists without reloading or fading them */
class HomeEditorSwipeLayout(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    var first: View? = null
    var second: View? = null
    var isFirst: () -> Boolean = { true }
    var onSwitched: (Boolean) -> Unit = {}
    var isDragging: () -> Boolean = { false }
    var startsOnHandle: (Float, Float) -> Boolean = { _, _ -> false }

    private val config = ViewConfiguration.get(context)
    private val slop = config.scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var swiping = false
    private var blocked = false
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var tracker: VelocityTracker? = null
    private var animator: ValueAnimator? = null
    private var settling: (() -> Unit)? = null
    private var from: View? = null
    private var to: View? = null
    private var direction = 0f
    private var offset = 0f

    init {
        clipChildren = true
    }

    private fun resetTracking() {
        tracker?.recycle()
        tracker = null
        swiping = false
        pointer = MotionEvent.INVALID_POINTER_ID
    }

    fun finishImmediately() {
        val finish = settling ?: return
        settling = null
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        finish()
    }

    fun cancelSettling() {
        if (settling == null) return
        settling = null
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        first?.translationX = 0f
        second?.translationX = 0f
        from = null
        to = null
    }

    private fun blockedDrag(): Boolean = isDragging()

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishImmediately()
                resetTracking()
                blocked = blockedDrag() || startsOnHandle(ev.x, ev.y)
                downX = ev.x
                downY = ev.y
                downTime = ev.eventTime
                pointer = ev.getPointerId(0)
                tracker = VelocityTracker.obtain().also { it.addMovement(ev) }
            }

            MotionEvent.ACTION_MOVE -> {
                if (swiping) return true
                if (blocked) return false
                if (blockedDrag()) {
                    blocked = true
                    return false
                }
                val index = ev.findPointerIndex(pointer)
                if (index < 0) return false
                tracker?.addMovement(ev)
                val dx = ev.getX(index) - downX
                val dy = ev.getY(index) - downY
                if (abs(dy) > slop && abs(dy) >= abs(dx)) {
                    blocked = true
                    return false
                }
                if (abs(dx) > slop && abs(dx) > abs(dy) * 1.3f) {
                    // A long press belongs to the item under the finger
                    if (ev.eventTime - downTime >= ViewConfiguration.getLongPressTimeout()) {
                        blocked = true
                        return false
                    }
                    val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
                    val forward = if (rtl) dx > 0 else dx < 0
                    val currentFirst = isFirst()
                    if (forward != currentFirst || width == 0) {
                        blocked = true
                        return false
                    }
                    from = if (currentFirst) first else second
                    to = if (currentFirst) second else first
                    if (from == null || to == null) {
                        blocked = true
                        return false
                    }
                    direction = if (dx < 0) -1f else 1f
                    swiping = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    to?.visibility = View.VISIBLE
                    move(dx)
                    return true
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> if (!swiping) blocked = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!swiping) resetTracking()
        }
        return swiping
    }

    private fun move(dx: Float) {
        val w = width.toFloat()
        val distance = max(0f, min(w, dx * direction))
        offset = distance * direction
        from?.translationX = offset
        to?.translationX = offset - direction * w
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) return true
        if (!swiping) {
            // Empty parts of a list still receive the gesture
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    onInterceptTouchEvent(ev)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> resetTracking()
                MotionEvent.ACTION_POINTER_DOWN -> blocked = true
            }
            return true
        }
        tracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val index = ev.findPointerIndex(pointer)
                if (index >= 0) move(ev.getX(index) - downX)
            }

            MotionEvent.ACTION_UP -> {
                tracker?.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
                val velocity = (tracker?.getXVelocity(pointer) ?: 0f) * direction
                val distance = abs(offset)
                val commit = (distance > width * 0.25f && velocity > -config.scaledMinimumFlingVelocity * 4) ||
                    (distance > slop && velocity > max(800f, config.scaledMinimumFlingVelocity * 8f))
                settle(commit)
                resetTracking()
            }

            MotionEvent.ACTION_CANCEL -> {
                settle(false)
                resetTracking()
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // Keep following the original pointer unless it was lifted
                if (ev.getPointerId(ev.actionIndex) == pointer) {
                    settle(abs(offset) > width * 0.25f)
                    resetTracking()
                }
            }
        }
        return true
    }

    private fun settle(commit: Boolean) {
        val old = from ?: return
        val next = to ?: return
        val nextIsFirst = next === first
        val start = offset
        val end = if (commit) direction * width else 0f
        val finish = {
            if (commit) onSwitched(nextIsFirst)
            first?.let {
                it.translationX = 0f
                it.visibility = if (isFirst()) View.VISIBLE else View.GONE
            }
            second?.let {
                it.translationX = 0f
                it.visibility = if (isFirst()) View.GONE else View.VISIBLE
            }
            from = null
            to = null
        }
        settling = finish
        val animation = ValueAnimator.ofFloat(start, end)
        animator = animation
        animation.duration = 160L
        animation.interpolator = DecelerateInterpolator()
        animation.addUpdateListener {
            val value = it.animatedValue as Float
            offset = value
            old.translationX = value
            next.translationX = value - direction * width
        }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                val done = settling ?: return
                settling = null
                animator = null
                done()
            }
        })
        animation.start()
    }

    override fun onDetachedFromWindow() {
        settling = null
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        first?.translationX = 0f
        second?.translationX = 0f
        resetTracking()
        super.onDetachedFromWindow()
    }
}
