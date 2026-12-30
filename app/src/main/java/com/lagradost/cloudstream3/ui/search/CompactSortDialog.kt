package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.toPx

/** Compact sort picker: no icons, single Length row with toggleable direction arrow, X reset on far right */
object CompactSortDialog {
    fun show(activity: Activity, current: SearchSort, onPick: (SearchSort) -> Unit) {
        val dialog = BottomSheetDialog(activity)
        val textColor = activity.colorFromAttribute(R.attr.textColor)
        val grayColor = activity.colorFromAttribute(R.attr.grayTextColor)
        val bgColor = activity.colorFromAttribute(R.attr.primaryGrayBackground)
        val accent = activity.colorFromAttribute(R.attr.colorPrimary)
        val mutedActiveBg = ColorUtils.blendARGB(bgColor, accent, 0.16f)
        val mutedStroke = ColorUtils.setAlphaComponent(accent, 110)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.toPx, 10.toPx, 12.toPx, 12.toPx)
        }

        // Header row: title on left, X reset button on far right
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 6.toPx }
        }
        val title = TextView(activity).apply {
            text = activity.getString(R.string.search_sort)
            textSize = 14f
            setTextColor(textColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val reset = ImageView(activity).apply {
            setImageResource(R.drawable.ic_baseline_close_24)
            setColorFilter(if (current != SearchSort.DEFAULT) textColor else grayColor)
            contentDescription = activity.getString(R.string.reset_btn)
            val size = 30.toPx
            layoutParams = LinearLayout.LayoutParams(size, size)
            setPadding(6.toPx, 6.toPx, 6.toPx, 6.toPx)
            setOnClickListener {
                onPick(SearchSort.DEFAULT)
                dialog.dismissSafe(activity)
            }
        }
        header.addView(title)
        header.addView(reset)
        root.addView(header)

        fun itemBg(active: Boolean) = GradientDrawable().apply {
            cornerRadius = 8.toPx.toFloat()
            setColor(if (active) mutedActiveBg else ColorUtils.setAlphaComponent(bgColor, 130))
            if (active) setStroke(1.toPx.coerceAtLeast(1), mutedStroke)
        }

        fun addRow(label: String, active: Boolean, trailing: String? = null, onClick: () -> Unit) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = itemBg(active)
                setPadding(12.toPx, 8.toPx, 12.toPx, 8.toPx)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 4.toPx }
                setOnClickListener { onClick() }
            }
            val tv = TextView(activity).apply {
                text = label
                textSize = 13.5f
                setTextColor(if (active) textColor else grayColor)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(tv)
            if (trailing != null) {
                val arrow = TextView(activity).apply {
                    text = trailing
                    textSize = 15f
                    setTextColor(if (active) textColor else grayColor)
                    setPadding(8.toPx, 0, 2.toPx, 0)
                }
                row.addView(arrow)
            }
            root.addView(row)
        }

        // Single Length row with toggleable direction arrow (↓ Longest / ↑ Shortest)
        val isLength = current == SearchSort.LONGEST || current == SearchSort.SHORTEST
        val lengthArrow = if (current == SearchSort.SHORTEST) "↑" else "↓"
        addRow(
            label = activity.getString(R.string.search_sort_length),
            active = isLength,
            trailing = lengthArrow
        ) {
            val next = if (current == SearchSort.LONGEST) SearchSort.SHORTEST else SearchSort.LONGEST
            onPick(next)
            dialog.dismissSafe(activity)
        }

        // Remaining sort options without icons
        val others = listOf(
            SearchSort.NEWEST,
            SearchSort.POPULAR,
            SearchSort.RATING,
            SearchSort.NAME
        )
        for (sort in others) {
            addRow(
                label = activity.getString(sort.label),
                active = current == sort
            ) {
                onPick(sort)
                dialog.dismissSafe(activity)
            }
        }

        dialog.setContentView(root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }
}
