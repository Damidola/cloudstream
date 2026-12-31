package com.lagradost.cloudstream3.ui.library

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import androidx.annotation.StringRes
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.LibrarySortRowBinding
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import java.lang.ref.WeakReference
import kotlin.math.ceil

/** One line for everything that can be sorted, with an arrow for each direction */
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
            setPadding(0, 4.toPx, 0, 4.toPx)
        }
        val chosen = activity.colorFromAttribute(R.attr.colorPrimary)
        val normal = activity.colorFromAttribute(R.attr.textColor)
        val background = GradientDrawable().apply {
            setColor(activity.colorFromAttribute(R.attr.boxItemBackground))
            cornerRadius = 12.toPx.toFloat()
            setStroke(1.toPx.coerceAtLeast(1), androidx.core.graphics.ColorUtils.setAlphaComponent(activity.colorFromAttribute(R.attr.grayTextColor), 115))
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
        val inflater = LayoutInflater.from(activity)
        for (order in orders) {
            if (order.down !in available || order.up !in available) continue
            val row = LibrarySortRowBinding.inflate(inflater, list, true)
            val isChosen = current == order.down || current == order.up
            row.sortName.setText(order.name)
            row.sortName.setTextColor(if (isChosen) chosen else normal)
            if (isChosen) row.sortName.setTypeface(null, Typeface.BOLD)
            textWidth = maxOf(textWidth, row.sortName.paint.measureText(row.sortName.text.toString()))

            fun pick(sorting: ListSorting) {
                if (!popup.isShowing) return
                popup.dismiss()
                if (sorting != current) onPicked(sorting)
            }

            // One arrow per line: it shows the direction, and tapping it turns the direction around
            row.sortUp.visibility = View.GONE
            row.sortRow.layoutParams?.let { lp ->
                lp.height = 36.toPx
                row.sortRow.layoutParams = lp
            }
            row.sortRow.setPadding(12.toPx, 0, 4.toPx, 0)
            row.sortName.textSize = 14f
            row.sortDown.layoutParams?.let { lp ->
                lp.width = 32.toPx
                lp.height = 32.toPx
                row.sortDown.layoutParams = lp
            }
            row.sortDown.setPadding(6.toPx, 6.toPx, 6.toPx, 6.toPx)
            val isUp = current == order.up
            row.sortDown.setImageResource(if (isUp) R.drawable.sort_up_24 else R.drawable.sort_down_24)
            row.sortDown.contentDescription = activity.getString((if (isUp) order.up else order.down).stringRes)
            row.sortDown.imageTintList = ColorStateList.valueOf(if (isChosen) chosen else normal)
            row.sortDown.alpha = if (isChosen) 1f else 0.45f
            row.sortDown.setOnClickListener {
                pick(if (current == order.down) order.up else order.down)
            }
            // The line itself turns the direction around
            row.sortRow.setOnClickListener {
                pick(if (current == order.down) order.up else order.down)
            }
        }

        val visible = Rect()
        anchor.getWindowVisibleDisplayFrame(visible)
        val onScreen = IntArray(2)
        anchor.getLocationOnScreen(onScreen)
        val gap = 6.toPx
        val margin = 8.toPx

        val maxWidth = (visible.width() - 2 * margin).coerceAtLeast(1)
        val width = (ceil(textWidth).toInt() + 84.toPx)
            .coerceIn(minOf(150.toPx, maxWidth), minOf(260.toPx, maxWidth))
        list.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val above = (onScreen[1] - gap - visible.top - margin).coerceAtLeast(0)
        val below = (visible.bottom - (onScreen[1] + anchor.height) - gap - margin).coerceAtLeast(0)
        // Only the optional icon in the top bar opens downward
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

        // Positioned relative to the button before the first frame, so the menu does not jump
        popup.showAsDropDown(
            anchor,
            x - onScreen[0],
            y - (onScreen[1] + anchor.height),
            Gravity.LEFT
        )
        shown = WeakReference(popup)
    }
}
