package com.lagradost.cloudstream3.ui.search

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

/** Flows search history chips left to right, each as wide as its own text, wrapping to the next
 * line only when it no longer fits. Scrolls vertically when there are more lines than fit. */
class HistoryFlowLayoutManager(private val gap: Int) : RecyclerView.LayoutManager() {
    private var scrollY = 0
    private var contentHeight = 0

    override fun generateDefaultLayoutParams(): RecyclerView.LayoutParams =
        RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )

    override fun isAutoMeasureEnabled(): Boolean = false

    override fun canScrollVertically(): Boolean = true

    private fun availableWidth() = (width - paddingLeft - paddingRight).coerceAtLeast(1)

    private fun measure(child: View) {
        val lp = child.layoutParams as RecyclerView.LayoutParams
        val maxW = (availableWidth() - lp.leftMargin - lp.rightMargin).coerceAtLeast(1)
        val wSpec = View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST)
        val hSpec = if (lp.height == ViewGroup.LayoutParams.MATCH_PARENT) {
            View.MeasureSpec.makeMeasureSpec(
                (height - paddingTop - paddingBottom - lp.topMargin - lp.bottomMargin).coerceAtLeast(0),
                View.MeasureSpec.EXACTLY
            )
        } else {
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        }
        child.measure(wSpec, hSpec)
    }

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        detachAndScrapAttachedViews(recycler)
        if (itemCount == 0) {
            scrollY = 0
            contentHeight = 0
            return
        }
        val left = paddingLeft
        val right = width - paddingRight
        var x = left
        var y = paddingTop
        var rowHeight = 0
        for (i in 0 until itemCount) {
            val child = recycler.getViewForPosition(i)
            addView(child)
            measure(child)
            val lp = child.layoutParams as RecyclerView.LayoutParams
            val cw = getDecoratedMeasuredWidth(child) + lp.leftMargin + lp.rightMargin
            val ch = getDecoratedMeasuredHeight(child) + lp.topMargin + lp.bottomMargin
            // The clear-history footer always gets its own full line
            val fullLine = lp.width == ViewGroup.LayoutParams.MATCH_PARENT
            if (x > left && (fullLine || x + cw > right)) {
                x = left
                y += rowHeight + gap
                rowHeight = 0
            }
            if (fullLine && x == left && rowHeight > 0) {
                y += rowHeight + gap
                rowHeight = 0
            }
            val top = y - scrollY
            layoutDecoratedWithMargins(child, x, top, x + cw, top + ch)
            rowHeight = maxOf(rowHeight, ch)
            x += cw + gap
            if (fullLine) {
                x = left
                y += rowHeight + gap
                rowHeight = 0
            }
        }
        contentHeight = y + rowHeight + paddingBottom - paddingTop
        val maxScroll = (contentHeight - (height - paddingTop - paddingBottom)).coerceAtLeast(0)
        if (scrollY > maxScroll) {
            val fix = scrollY - maxScroll
            scrollY = maxScroll
            offsetChildrenVertical(fix)
        }
    }

    override fun scrollVerticallyBy(
        dy: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State
    ): Int {
        val viewport = height - paddingTop - paddingBottom
        val maxScroll = (contentHeight - viewport).coerceAtLeast(0)
        val target = (scrollY + dy).coerceIn(0, maxScroll)
        val delta = target - scrollY
        if (delta == 0) return 0
        scrollY = target
        offsetChildrenVertical(-delta)
        return delta
    }

    override fun computeVerticalScrollOffset(state: RecyclerView.State): Int = scrollY
    override fun computeVerticalScrollRange(state: RecyclerView.State): Int =
        contentHeight + paddingTop + paddingBottom
    override fun computeVerticalScrollExtent(state: RecyclerView.State): Int = height
}
