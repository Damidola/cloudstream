package com.lagradost.cloudstream3.ui.library

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import java.lang.ref.WeakReference
import kotlin.math.ceil

/** One compact line per sort mode, with the direction arrow right next to the label */
object LibrarySortDialog {
    /** @param down What is new, high or first in the alphabet is on top */
    private class Order(@StringRes val name: Int, val down: ListSorting, val up: ListSorting)

    private val orders = listOf(
        Order(R.string.sort_updated, ListSorting.UpdatedNew, ListSorting.UpdatedOld),
        Order(R.string.sort_release_date, ListSorting.ReleaseDateNew, ListSorting.ReleaseDateOld),
        Order(R.string.sort_name, ListSorting.AlphabeticalA, ListSorting.AlphabeticalZ),
        Order(R.string.sort_rating, ListSorting.RatingHigh, ListSorting.RatingLow),
    )

    private var shown: WeakReference<PopupWindow>? = null

    fun dismiss() {
        shown?.get()?.dismiss()
        shown = null
    }

    fun show(
        activity: Activity, anchor: View, available: List<ListSorting>, current: ListSorting?,
        onPicked: (ListSorting) -> Unit
    ) {
        dismiss()
        if (!anchor.isAttachedToWindow || activity.isFinishing) return

        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(4.toPx, 4.toPx, 4.toPx, 4.toPx)
        }
        val chosen = activity.colorFromAttribute(R.attr.colorPrimary)
        val normal = activity.colorFromAttribute(R.attr.textColor)
        val strokePx = (1.5f * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val background = GradientDrawable().apply {
            setColor(activity.colorFromAttribute(R.attr.boxItemBackground))
            cornerRadius = 12.toPx.toFloat()
            setStroke(
                1.toPx.coerceAtLeast(1),
                androidx.core.graphics.ColorUtils.setAlphaComponent(
                    activity.colorFromAttribute(R.attr.grayTextColor), 115
                )
            )
        }
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val popup = PopupWindow(
            scroll,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )

        var textWidth = 0f
        for (order in orders) {
            if (order.down !in available || order.up !in available) continue
            val isChosen = current == order.down || current == order.up
            val isUp = current == order.up
            val color = if (isChosen) chosen else normal

            fun pick(sorting: ListSorting) {
                if (!popup.isShowing) return
                popup.dismiss()
                if (sorting != current) onPicked(sorting)
            }

            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(8.toPx, 0, 6.toPx, 0)
                isSelected = isChosen
                if (isChosen) {
                    this.background = GradientDrawable().apply {
                        setColor((chosen and 0x00FFFFFF) or 0x1A000000)
                        setStroke(strokePx, chosen)
                        cornerRadius = 8.toPx.toFloat()
                    }
                } else {
                    val value = TypedValue()
                    if (activity.theme.resolveAttribute(
                            android.R.attr.selectableItemBackground, value, true
                        )
                    ) setBackgroundResource(value.resourceId)
                }
            }

            val label = TextView(activity).apply {
                setText(order.name)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(color)
                if (isChosen) setTypeface(null, Typeface.BOLD)
                maxLines = 1
            }
            textWidth = maxOf(textWidth, label.paint.measureText(label.text.toString()))
            row.addView(label, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            val arrow = ImageView(activity).apply {
                setImageResource(if (isUp) R.drawable.sort_up_24 else R.drawable.sort_down_24)
                contentDescription = activity.getString((if (isUp) order.up else order.down).stringRes)
                imageTintList = ColorStateList.valueOf(color)
                alpha = if (isChosen) 1f else 0.45f
                setPadding(2.toPx, 2.toPx, 2.toPx, 2.toPx)
            }
            row.addView(arrow, LinearLayout.LayoutParams(20.toPx, 20.toPx).apply {
                marginStart = 5.toPx
            })

            val onClick = View.OnClickListener {
                pick(if (current == order.down) order.up else order.down)
            }
            row.setOnClickListener(onClick)
            arrow.setOnClickListener(onClick)

            list.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 34.toPx
            ))
        }

        val visible = Rect()
        anchor.getWindowVisibleDisplayFrame(visible)
        val onScreen = IntArray(2)
        anchor.getLocationOnScreen(onScreen)
        val gap = 6.toPx
        val margin = 8.toPx

        val maxWidth = (visible.width() - 2 * margin).coerceAtLeast(1)
        // Tight fit: list padding (8dp) + row padding (14dp) + gap (5dp) + arrow (20dp) + text + 4dp safety
        val width = (ceil(textWidth).toInt() + 51.toPx)
            .coerceAtMost(minOf(240.toPx, maxWidth))
        list.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val above = (onScreen[1] - gap - visible.top - margin).coerceAtLeast(0)
        val below = (visible.bottom - (onScreen[1] + anchor.height) - gap - margin).coerceAtLeast(0)
        val upward = anchor.id != R.id.library_sort || (below < list.measuredHeight && above > below)
        val availableHeight = if (upward) above else below
        val height = if (availableHeight > 0) minOf(list.measuredHeight, availableHeight)
        else list.measuredHeight

        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val alignRight = onScreen[0] + anchor.width / 2 >= visible.centerX() ||
                (!rtl && anchor.id == R.id.sort_fab)
        val wantedX = if (alignRight) onScreen[0] + anchor.width - width else onScreen[0]
        val x = wantedX.coerceIn(visible.left + margin, maxOf(visible.left + margin, visible.right - margin - width))
        val y = if (upward) onScreen[1] - gap - height else onScreen[1] + anchor.height + gap

        popup.width = width
        popup.height = height
        popup.setBackgroundDrawable(background)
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
            anchor,
            x - onScreen[0],
            y - (onScreen[1] + anchor.height),
            Gravity.LEFT
        )
        shown = WeakReference(popup)
    }
}
