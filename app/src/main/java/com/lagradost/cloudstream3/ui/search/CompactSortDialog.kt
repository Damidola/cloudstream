package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.toPx

/**
 * Compact anchored PopupWindow pickers for Sort and Columns:
 * - Anchored directly to the tapped chip/button (never pops up from the bottom!)
 * - Clean dark rounded card, compact rows, muted highlight, no reset button
 */
object CompactSortDialog {
    private fun createPopup(activity: Activity, titleText: String?): Pair<PopupWindow, LinearLayout> {
        val grayColor = activity.colorFromAttribute(R.attr.grayTextColor)
        val sheetBg = activity.colorFromAttribute(R.attr.primaryBlackBackground)
        val border = ColorUtils.setAlphaComponent(grayColor, 75)

        val cardBg = GradientDrawable().apply {
            cornerRadius = 12.toPx.toFloat()
            setColor(sheetBg)
            setStroke(1.toPx.coerceAtLeast(1), border)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(6.toPx, 5.toPx, 6.toPx, 6.toPx)
            elevation = 12.toPx.toFloat()
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        if (!titleText.isNullOrBlank()) {
            val title = TextView(activity).apply {
                text = titleText
                textSize = 12.5f
                setTextColor(grayColor)
                setPadding(6.toPx, 0, 6.toPx, 2.toPx)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            root.addView(title)
        }

        val popup = PopupWindow(
            root,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            isOutsideTouchable = true
            elevation = 12.toPx.toFloat()
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        return popup to root
    }

    /** Every row as wide as the widest one, and no wider than the content needs */
    private fun equalizeRows(root: LinearLayout) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val inner = root.measuredWidth - root.paddingLeft - root.paddingRight
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child is LinearLayout) child.layoutParams = child.layoutParams.apply { width = inner }
        }
    }

    private fun showAnchored(activity: Activity, popup: PopupWindow, anchor: View?) {
        if (anchor != null && anchor.isAttachedToWindow) {
            popup.showAsDropDown(anchor, 0, 4.toPx, Gravity.START)
        } else {
            val decor = activity.window?.decorView ?: return
            popup.showAtLocation(decor, Gravity.CENTER, 0, 0)
        }
    }

    private fun addOptionRow(
        activity: Activity,
        root: LinearLayout,
        label: String,
        active: Boolean,
        trailing: String? = null,
        onClick: () -> Unit
    ) {
        val textColor = activity.colorFromAttribute(R.attr.textColor)
        val grayColor = activity.colorFromAttribute(R.attr.grayTextColor)
        val bgColor = activity.colorFromAttribute(R.attr.primaryGrayBackground)
        val accent = activity.colorFromAttribute(R.attr.colorPrimary)
        val mutedActiveBg = ColorUtils.blendARGB(bgColor, accent, 0.16f)
        val mutedStroke = ColorUtils.setAlphaComponent(accent, 110)

        val bg = GradientDrawable().apply {
            cornerRadius = 8.toPx.toFloat()
            setColor(if (active) mutedActiveBg else ColorUtils.setAlphaComponent(bgColor, 130))
            if (active) setStroke(1.toPx.coerceAtLeast(1), mutedStroke)
        }

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(8.toPx, 5.toPx, 8.toPx, 5.toPx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 2.toPx }
            setOnClickListener { onClick() }
        }
        val tv = TextView(activity).apply {
            text = label
            textSize = 13f
            setTextColor(if (active) textColor else grayColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        row.addView(tv)
        if (trailing != null) {
            val tr = TextView(activity).apply {
                text = trailing
                textSize = 14f
                setTextColor(if (active) textColor else grayColor)
                setPadding(6.toPx, 0, 0, 0)
            }
            row.addView(tr)
        }
        root.addView(row)
    }

    /** Compact anchored Sort popup: Default ("as is") + single Length with toggleable ↓/↑ + other sorts, no Reset */
    fun show(
        activity: Activity,
        current: SearchSort,
        anchor: View? = null,
        onPicked: (SearchSort) -> Unit
    ) {
        val (popup, root) = createPopup(activity, null)

        // 1. Default ("as is")
        addOptionRow(
            activity, root,
            activity.getString(R.string.search_sort_default),
            active = current == SearchSort.DEFAULT
        ) {
            popup.dismiss()
            onPicked(SearchSort.DEFAULT)
        }

        // 2. Single Length row with toggleable direction arrow (↓ longest / ↑ shortest)
        val isLength = current == SearchSort.LONGEST || current == SearchSort.SHORTEST
        val lengthArrow = if (current == SearchSort.SHORTEST) "↑" else "↓"
        addOptionRow(
            activity, root,
            activity.getString(R.string.search_sort_length),
            active = isLength,
            trailing = lengthArrow
        ) {
            val next = when (current) {
                SearchSort.LONGEST -> SearchSort.SHORTEST
                else -> SearchSort.LONGEST
            }
            popup.dismiss()
            onPicked(next)
        }

        // 3. Other real sort options (compact, no icons)
        for (option in listOf(SearchSort.NEWEST, SearchSort.POPULAR, SearchSort.RATING, SearchSort.NAME)) {
            addOptionRow(
                activity, root,
                activity.getString(option.label),
                active = current == option
            ) {
                popup.dismiss()
                onPicked(option)
            }
        }

        equalizeRows(root)
        showAnchored(activity, popup, anchor)
    }

    /** Compact anchored popup for any option list (e.g., Columns 1..9, Downloads Sort) */
    fun showOptions(
        activity: Activity,
        title: String,
        options: List<String>,
        selectedIndex: Int,
        anchor: View? = null,
        onPicked: (Int) -> Unit
    ) {
        val (popup, root) = createPopup(activity, title)
        options.forEachIndexed { idx, label ->
            addOptionRow(activity, root, label, active = idx == selectedIndex) {
                popup.dismiss()
                onPicked(idx)
            }
        }
        equalizeRows(root)
        showAnchored(activity, popup, anchor)
    }
}
