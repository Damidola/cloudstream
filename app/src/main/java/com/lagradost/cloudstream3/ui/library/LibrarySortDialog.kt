package com.lagradost.cloudstream3.ui.library

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.StringRes
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.LibrarySortRowBinding
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.toPx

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

    fun show(
        activity: Activity, available: List<ListSorting>, current: ListSorting?,
        onPicked: (ListSorting) -> Unit
    ) {
        val dialog = BottomSheetDialog(activity)
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 10.toPx, 0, 10.toPx)
        }
        val chosen = activity.colorFromAttribute(R.attr.colorPrimary)
        val normal = activity.colorFromAttribute(R.attr.textColor)
        val inflater = LayoutInflater.from(activity)
        for (order in orders) {
            if (order.down !in available || order.up !in available) continue
            val row = LibrarySortRowBinding.inflate(inflater, list, true)
            val isChosen = current == order.down || current == order.up
            row.sortName.setText(order.name)
            row.sortName.setTextColor(if (isChosen) chosen else normal)
            if (isChosen) row.sortName.setTypeface(null, Typeface.BOLD)

            fun pick(sorting: ListSorting) {
                dialog.dismissSafe(activity)
                if (sorting != current) onPicked(sorting)
            }

            fun bind(arrow: ImageView, sorting: ListSorting) {
                val isCurrent = sorting == current
                arrow.contentDescription = activity.getString(sorting.stringRes)
                arrow.imageTintList = ColorStateList.valueOf(if (isCurrent) chosen else normal)
                arrow.alpha = if (isCurrent) 1f else 0.45f
                arrow.setOnClickListener { pick(sorting) }
            }
            bind(row.sortDown, order.down)
            bind(row.sortUp, order.up)
            // The line itself turns the direction around
            row.sortRow.setOnClickListener {
                pick(if (current == order.down) order.up else order.down)
            }
        }
        dialog.setContentView(list)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }
}
