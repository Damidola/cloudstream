package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.toPx

/** Compact bottom-sheet pickers for Sort and Columns:
 *  - Always opens cleanly at the bottom (STATE_EXPANDED, skipCollapsed = true)
 *  - No icons, no reset button, muted active highlight */
object CompactSortDialog {
    private fun createSheet(activity: Activity, titleText: String): Pair<BottomSheetDialog, LinearLayout> {
        val dialog = BottomSheetDialog(activity)
        val grayColor = activity.colorFromAttribute(R.attr.grayTextColor)
        val sheetBg = activity.colorFromAttribute(R.attr.primaryBlackBackground)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(sheetBg)
            setPadding(12.toPx, 10.toPx, 12.toPx, 14.toPx)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val title = TextView(activity).apply {
            text = titleText
            textSize = 13.5f
            setTextColor(grayColor)
            setPadding(4.toPx, 0, 4.toPx, 4.toPx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(title)
        return dialog to root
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
            setPadding(12.toPx, 7.toPx, 12.toPx, 7.toPx)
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

    private fun present(dialog: BottomSheetDialog, root: LinearLayout) {
        dialog.setContentView(root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    /** Compact bottom-sheet Sort picker: Default selectable + single Length row with toggleable arrow */
    fun show(activity: Activity, current: SearchSort, onPick: (SearchSort) -> Unit) {
        val (dialog, root) = createSheet(activity, activity.getString(R.string.search_sort))

        addOptionRow(activity, root, activity.getString(SearchSort.DEFAULT.label), current == SearchSort.DEFAULT) {
            onPick(SearchSort.DEFAULT)
            dialog.dismissSafe(activity)
        }

        val isLength = current == SearchSort.LONGEST || current == SearchSort.SHORTEST
        val lengthArrow = if (current == SearchSort.SHORTEST) "↑" else "↓"
        addOptionRow(activity, root, activity.getString(R.string.search_sort_length), isLength, lengthArrow) {
            val next = if (current == SearchSort.LONGEST) SearchSort.SHORTEST else SearchSort.LONGEST
            onPick(next)
            dialog.dismissSafe(activity)
        }

        for (sort in listOf(SearchSort.NEWEST, SearchSort.POPULAR, SearchSort.RATING, SearchSort.NAME)) {
            addOptionRow(activity, root, activity.getString(sort.label), current == sort) {
                onPick(sort)
                dialog.dismissSafe(activity)
            }
        }

        present(dialog, root)
    }

    /** Compact bottom-sheet generic options picker (used for Columns & Downloads Sort) */
    fun showOptions(
        activity: Activity,
        title: String,
        options: List<String>,
        selectedIndex: Int,
        onPick: (Int) -> Unit
    ) {
        val (dialog, root) = createSheet(activity, title)
        options.forEachIndexed { idx, label ->
            addOptionRow(activity, root, label, idx == selectedIndex) {
                onPick(idx)
                dialog.dismissSafe(activity)
            }
        }
        present(dialog, root)
    }
}
