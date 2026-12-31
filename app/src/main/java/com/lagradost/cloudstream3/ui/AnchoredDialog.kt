package com.lagradost.cloudstream3.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import kotlin.math.abs

/** Where the screen was touched last, menus open there */
object TouchPoint {
    private const val MAX_AGE_MS = 1_500L
    private const val SWIPE_PX = 60f
    private var x = 0
    private var y = 0
    private var time = -MAX_AGE_MS

    private var downY = 0f
    private var isSwipe = false

    /** Called once for every finger that moves up, also if there is nothing to scroll */
    var onSwipeUp: (() -> Unit)? = null

    fun remember(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.rawY
                isSwipe = false
            }

            MotionEvent.ACTION_MOVE -> if (!isSwipe && downY - event.rawY > SWIPE_PX) {
                isSwipe = true
                onSwipeUp?.invoke()
            }
        }
        x = event.rawX.toInt()
        y = event.rawY.toInt()
        time = SystemClock.uptimeMillis()
    }

    /** Null if something else than a touch opens the menu */
    fun recent(): Rect? =
        if (SystemClock.uptimeMillis() - time < MAX_AGE_MS) Rect(x, y, x, y) else null

    fun of(view: View): Rect {
        val place = IntArray(2)
        view.getLocationOnScreen(place)
        return Rect(place[0], place[1], place[0] + view.width, place[1] + view.height)
    }
}

/** Does not get higher than [limit], so that a long list scrolls */
private class LimitedFrame(context: Context, private val limit: Int) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) limit
        else minOf(limit, size)
        super.onMeasure(
            widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST)
        )
    }
}

/** A small window directly above [anchor], or below it if there is not enough space.
 * In the middle of the screen without one. */
fun anchoredDialog(
    activity: Activity,
    root: View,
    anchor: Rect?,
    widthDp: Int = 280,
    dimAmount: Float = 0.35f,
    border: Boolean = false
): Dialog {
    val density = activity.resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    val decor = activity.window.decorView
    val screenWidth = decor.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
    val screenHeight = decor.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
    val width = minOf(dp(widthDp), screenWidth - dp(24))
    val isAbove = anchor != null &&
            (anchor.top > dp(340) || anchor.top > screenHeight - anchor.bottom)
    val space = when {
        anchor == null -> screenHeight * 2 / 3
        // The bars of the system are there too
        isAbove -> anchor.top - dp(40)
        else -> screenHeight - anchor.bottom - dp(56)
    }

    val dialog = Dialog(activity, R.style.AlertDialogCustom)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val frame = LimitedFrame(activity, minOf(space, screenHeight * 2 / 3).coerceAtLeast(dp(160)))
    frame.addView(
        root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )
    frame.background = GradientDrawable().apply {
        cornerRadius = 16 * density
        setColor(activity.colorFromAttribute(R.attr.boxItemBackground))
        if (border) {
            val strokeColor = (activity.colorFromAttribute(R.attr.textColor) and 0x00FFFFFF) or 0x33000000
            setStroke(dp(1).coerceAtLeast(1), strokeColor)
        }
    }
    frame.clipToOutline = true
    dialog.setContentView(frame)
    dialog.setCanceledOnTouchOutside(true)
    // Right next to it
    val gap = dp(2)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (dimAmount <= 0f) {
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0f)
        } else {
            setDimAmount(dimAmount)
        }
        if (anchor == null) return@apply
        // The position counts from the edge of the screen, not from the bars or the camera
        clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )
        attributes = attributes.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            gravity = Gravity.LEFT or if (isAbove) Gravity.BOTTOM else Gravity.TOP
            x = (anchor.centerX() - width / 2)
                .coerceIn(dp(12), maxOf(dp(12), screenWidth - width - dp(12)))
            y = if (isAbove) screenHeight - anchor.top + gap else anchor.bottom + gap
        }
    }
    if (anchor != null) keepAt(dialog, frame, isAbove) { height ->
        if (isAbove) anchor.top - gap - height else anchor.bottom + gap
    }
    return dialog
}

/** Some phones still move the window, so it is put right before it is drawn */
private fun keepAt(dialog: Dialog, frame: View, isAbove: Boolean, topFor: (height: Int) -> Int) {
    frame.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            frame.viewTreeObserver.removeOnPreDrawListener(this)
            val place = IntArray(2)
            frame.getLocationOnScreen(place)
            val distance = topFor(frame.height) - place[1]
            val window = dialog.window
            if (window == null || abs(distance) <= 2) return true
            window.attributes = window.attributes.apply {
                y += if (isAbove) -distance else distance
            }
            return false
        }
    })
}
