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
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute

/** Where the screen was touched last, menus open there */
object TouchPoint {
    private const val MAX_AGE_MS = 1_500L
    private var x = 0
    private var y = 0
    private var time = -MAX_AGE_MS

    fun remember(event: MotionEvent) {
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
fun anchoredDialog(activity: Activity, root: View, anchor: Rect?, widthDp: Int = 280): Dialog {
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
    }
    frame.clipToOutline = true
    dialog.setContentView(frame)
    dialog.setCanceledOnTouchOutside(true)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        setDimAmount(0.35f)
        if (anchor == null) return@apply
        // The position counts from the edge of the screen and not from the bars
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )
        attributes = attributes.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
            gravity = Gravity.LEFT or if (isAbove) Gravity.BOTTOM else Gravity.TOP
            x = (anchor.centerX() - width / 2)
                .coerceIn(dp(12), maxOf(dp(12), screenWidth - width - dp(12)))
            y = if (isAbove) screenHeight - anchor.top + dp(8) else anchor.bottom + dp(8)
        }
    }
    return dialog
}
