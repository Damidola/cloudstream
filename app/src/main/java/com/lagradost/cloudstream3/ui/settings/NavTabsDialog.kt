package com.lagradost.cloudstream3.ui.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.NavTabs
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import java.util.Collections

/** Which tabs are at the bottom and in which order, nothing changes before it is confirmed */
object NavTabsDialog {
    private class Row(
        layout: LinearLayout, val icon: ImageView, val title: TextView, val switch: SwitchCompat,
        val handle: ImageView
    ) : RecyclerView.ViewHolder(layout)

    private class Rows(val tabs: MutableList<NavTabs>, val shown: MutableSet<NavTabs>) :
        RecyclerView.Adapter<Row>() {
        var onDrag: (Row) -> Unit = {}

        override fun getItemCount() = tabs.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val context = parent.context
            val color = context.colorFromAttribute(R.attr.textColor)
            fun icon() = ImageView(context).apply { imageTintList = ColorStateList.valueOf(color) }
            val icon = icon()
            val title = TextView(context).apply {
                textSize = 16f
                setTextColor(color)
            }
            val switch = SwitchCompat(context)
            val handle = icon().apply { setImageResource(R.drawable.drag_handle_24) }
            val layout = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20.toPx, 0, 12.toPx, 0)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 54.toPx
                )
                addView(icon, LinearLayout.LayoutParams(24.toPx, 24.toPx))
                addView(title, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = 16.toPx })
                addView(switch)
                addView(handle, LinearLayout.LayoutParams(44.toPx, 44.toPx))
                handle.setPadding(10.toPx, 10.toPx, 10.toPx, 10.toPx)
            }
            return Row(layout, icon, title, switch, handle)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: Row, position: Int) {
            val tab = tabs[position]
            holder.icon.setImageResource(tab.icon)
            holder.title.setText(tab.title)
            holder.switch.setOnCheckedChangeListener(null)
            holder.switch.isChecked = tab in shown
            // Nobody could turn anything on again without the settings
            holder.switch.isEnabled = tab != NavTabs.SETTINGS
            holder.switch.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) shown += tab else shown -= tab
            }
            holder.handle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onDrag(holder)
                false
            }
        }
    }

    fun show(activity: Activity) {
        val shown = NavTabs.shown()
        val rows = Rows((shown + NavTabs.missing()).toMutableList(), shown.toMutableSet())
        val list = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = rows
            setPadding(0, 8.toPx, 0, 0)
        }
        // Holding a row moves it too
        val helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun onMove(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                Collections.swap(rows.tabs, from, to)
                rows.notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        })
        helper.attachToRecyclerView(list)
        rows.onDrag = { helper.startDrag(it) }

        AlertDialog.Builder(activity, R.style.AlertDialogCustom)
            .setTitle(R.string.nav_tabs).setView(list)
            .setPositiveButton(R.string.ok) { _, _ ->
                val new = rows.tabs.filter { it in rows.shown }
                if (new == shown) return@setPositiveButton
                PlusSettings.navTabs = new.map { it.key }
                activity.recreate()
            }
            .setNegativeButton(R.string.cancel, null).show()
    }
}
