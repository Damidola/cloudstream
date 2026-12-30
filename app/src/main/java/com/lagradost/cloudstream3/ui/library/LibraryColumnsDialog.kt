package com.lagradost.cloudstream3.ui.library

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import java.lang.ref.WeakReference

fun Context.libraryColumns(): Int {
    val chosen = PlusSettings.libraryColumns
    return if (isLayout(PHONE) && chosen in 1..6) chosen else getSpanCount()
}

/** Compact choice of how many cards are next to each other */
object LibraryColumnsDialog {
    private var shown: WeakReference<PopupWindow>? = null

    fun dismiss() {
        shown?.get()?.dismiss()
        shown = null
    }

    fun show(activity: Activity, anchor: View, onPicked: () -> Unit) {
        if (shown?.get()?.isShowing == true) {
            dismiss()
            return
        }
        if (!anchor.isAttachedToWindow || activity.isFinishing) return
        LibrarySortDialog.dismiss()
        val current = activity.libraryColumns()
        val chosen = activity.colorFromAttribute(R.attr.colorPrimary)
        val normal = activity.colorFromAttribute(R.attr.textColor)

        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(4.toPx, 4.toPx, 4.toPx, 4.toPx)
        }
        list.addView(TextView(activity).apply {
            setText(R.string.library_columns)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(normal)
            alpha = 0.7f
            setPadding(10.toPx, 5.toPx, 10.toPx, 5.toPx)
        })
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
        }
        val popup = PopupWindow(scroll, 0, 0, true)

        for (count in 1..6) {
            val isChosen = count == current
            val color = if (isChosen) chosen else normal
            val label = activity.resources.getQuantityString(R.plurals.library_columns_count, count, count)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(10.toPx, 0, 10.toPx, 0)
                isSelected = isChosen
                contentDescription = label
                if (isChosen) background = GradientDrawable().apply {
                    setColor((chosen and 0x00FFFFFF) or 0x26000000)
                    cornerRadius = 8.toPx.toFloat()
                } else {
                    val value = TypedValue()
                    if (activity.theme.resolveAttribute(
                            android.R.attr.selectableItemBackground, value, true
                        )
                    ) setBackgroundResource(value.resourceId)
                }
            }
            row.addView(object : View(activity) {
                private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
                override fun onDraw(canvas: Canvas) {
                    val gap = if (count >= 5) 2f * resources.displayMetrics.density
                    else 3f * resources.displayMetrics.density
                    val w = (width - gap * (count - 1)) / count
                    val h = minOf(height.toFloat(), w * 1.45f)
                    val top = (height - h) / 2f
                    for (i in 0 until count) {
                        val left = i * (w + gap)
                        canvas.drawRoundRect(
                            RectF(left, top, left + w, top + h),
                            1.5f * resources.displayMetrics.density,
                            1.5f * resources.displayMetrics.density, paint
                        )
                    }
                }
            }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LinearLayout.LayoutParams(34.toPx, 16.toPx))
            row.addView(TextView(activity).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(color)
                if (isChosen) setTypeface(null, Typeface.BOLD)
                maxLines = 1
                setPadding(10.toPx, 0, 0, 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (isChosen) row.addView(TextView(activity).apply {
                text = "✓"
                setTextColor(color)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            row.setOnClickListener {
                if (!popup.isShowing) return@setOnClickListener
                popup.dismiss()
                PlusSettings.libraryColumns = count
                onPicked()
            }
            list.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 38.toPx
            ))
        }

        val visible = Rect()
        anchor.getWindowVisibleDisplayFrame(visible)
        val onScreen = IntArray(2)
        anchor.getLocationOnScreen(onScreen)
        val gap = 4.toPx
        val margin = 8.toPx
        val maxWidth = (visible.width() - 2 * margin).coerceAtLeast(1)

        val probe = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
        }
        var textWidth = 0f
        for (count in 1..6) {
            textWidth = maxOf(
                textWidth,
                probe.paint.measureText(
                    activity.resources.getQuantityString(R.plurals.library_columns_count, count, count)
                )
            )
        }
        val width = (textWidth.toInt() + 116.toPx)
            .coerceIn(minOf(170.toPx, maxWidth), minOf(250.toPx, maxWidth))
        list.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val above = (onScreen[1] - gap - visible.top - margin).coerceAtLeast(0)
        val below = (visible.bottom - (onScreen[1] + anchor.height) - gap - margin).coerceAtLeast(0)
        val upward = below < list.measuredHeight && above > below
        val available = if (upward) above else below
        val height = if (available > 0) minOf(list.measuredHeight, available) else list.measuredHeight

        val alignRight = onScreen[0] + anchor.width / 2 >= visible.centerX()
        val wantedX = if (alignRight) onScreen[0] + anchor.width - width else onScreen[0]
        val x = wantedX.coerceIn(
            visible.left + margin, maxOf(visible.left + margin, visible.right - margin - width)
        )
        val y = if (upward) onScreen[1] - gap - height else onScreen[1] + anchor.height + gap

        popup.width = width
        popup.height = height
        popup.setBackgroundDrawable(GradientDrawable().apply {
            setColor(activity.colorFromAttribute(R.attr.boxItemBackground))
            cornerRadius = 12.toPx.toFloat()
            setStroke(
                1.toPx.coerceAtLeast(1),
                activity.colorFromAttribute(R.attr.iconGrayBackground)
            )
        })
        popup.elevation = 8.toPx.toFloat()
        popup.isOutsideTouchable = true
        popup.animationStyle = 0
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                popup.dismiss()
            }
        }
        anchor.addOnAttachStateChangeListener(detach)
        popup.setOnDismissListener {
            anchor.removeOnAttachStateChangeListener(detach)
            if (shown?.get() === popup) shown = null
        }
        popup.showAsDropDown(
            anchor, x - onScreen[0], y - (onScreen[1] + anchor.height), Gravity.LEFT
        )
        shown = WeakReference(popup)
    }
}
