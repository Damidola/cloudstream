package com.lagradost.cloudstream3.ui.home

import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.children
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

internal data class HomeScrollPosition(val position: Int, val offset: Int)

internal fun RecyclerView.readHomeScroll(): HomeScrollPosition? {
    val manager = layoutManager as? LinearLayoutManager ?: return null
    val reverse = manager.orientation == RecyclerView.HORIZONTAL &&
        ((layoutDirection == View.LAYOUT_DIRECTION_RTL) != manager.reverseLayout)
    var view: View? = null
    var position = RecyclerView.NO_POSITION
    if (reverse) {
        for (child in children) {
            if (child.left >= width - paddingRight || child.right <= paddingLeft) continue
            val p = getChildViewHolder(child).layoutPosition
            if (p >= 0 && (position < 0 || p < position)) {
                view = child
                position = p
            }
        }
    } else {
        position = manager.findFirstVisibleItemPosition()
        if (position != RecyclerView.NO_POSITION) view = manager.findViewByPosition(position)
    }
    if (view == null) return null
    val params = view.layoutParams as? RecyclerView.LayoutParams ?: return null
    val offset = when {
        manager.orientation == RecyclerView.VERTICAL ->
            manager.getDecoratedTop(view) - params.topMargin - paddingTop
        reverse ->
            width - paddingRight - (manager.getDecoratedRight(view) + params.rightMargin)
        else ->
            manager.getDecoratedLeft(view) - params.leftMargin - paddingLeft
    }
    return HomeScrollPosition(position, offset)
}

internal fun RecyclerView.writeHomeScroll(saved: HomeScrollPosition, count: Int): HomeScrollPosition? {
    val manager = layoutManager as? LinearLayoutManager ?: return null
    if (count <= 0) return null
    val position = saved.position.coerceIn(0, count - 1)
    val target = HomeScrollPosition(position, if (position == saved.position) saved.offset else 0)
    manager.scrollToPositionWithOffset(target.position, target.offset)
    return target
}

/** Keeps the visible row and its offset while Home receives new data */
internal class HomeScrollState(
    private val recycler: RecyclerView,
    private val adapter: ParentItemAdapter,
    private val site: () -> String?
) : ViewTreeObserver.OnPreDrawListener {
    private data class Anchor(
        val scroll: HomeScrollPosition,
        val name: String?,
        val following: List<String>
    )

    private var displayedSite: String? = null
    private var incomingSite: String? = null
    private var displayed: List<HomeViewModel.ExpandableHomepageList> = emptyList()
    private var snapshot: Anchor? = null
    private var pending: Anchor? = null
    private var cleared = false
    private var captured = false

    init {
        adapter.beforeCommit = { beforeUpdate() }
        adapter.afterCommit = { afterUpdate() }
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) clearPending()
                if (newState == RecyclerView.SCROLL_STATE_IDLE) adapter.saveHomeRows(recyclerView)
            }
        })
    }

    override fun onPreDraw(): Boolean {
        clearPending()
        return true
    }

    private fun clearPending() {
        pending = null
        recycler.viewTreeObserver.removeOnPreDrawListener(this)
    }

    fun beforeSubmit(success: Boolean) {
        if (success) {
            incomingSite = site()
        } else {
            saveCurrent()
            cleared = true
        }
    }

    fun saveCurrent() {
        adapter.saveHomeRows(recycler)
        if (!cleared && displayed.isNotEmpty()) {
            snapshot = capture() ?: snapshot
        }
    }

    private fun anchor(scroll: HomeScrollPosition, list: List<HomeViewModel.ExpandableHomepageList>): Anchor? {
        val index = scroll.position - adapter.headers
        if (index < 0) return Anchor(scroll, null, emptyList())
        val name = list.getOrNull(index)?.list?.name ?: return null
        return Anchor(scroll, name, list.drop(index + 1).take(4).map { it.list.name })
    }

    private fun capture(): Anchor? = pending ?: recycler.readHomeScroll()?.let { anchor(it, displayed) }

    private fun beforeUpdate() {
        captured = true
        if (!cleared && displayed.isNotEmpty()) saveCurrent()
    }

    private fun afterUpdate() {
        val next = adapter.immutableCurrentList
        val changed = captured
        captured = false
        if (!changed && !cleared && displayed.isNotEmpty() && next.isNotEmpty()) {
            // Equal content does not move anything
            displayed = next
            return
        }
        if (next.isEmpty()) {
            cleared = true
            displayed = emptyList()
            return
        }
        val previous = displayed
        val wasCleared = cleared
        val oldSite = displayedSite
        val newSite = incomingSite ?: site()
        cleared = false
        displayed = next
        displayedSite = newSite

        val saved = snapshot
        snapshot = null
        if (oldSite == null) return

        if (oldSite != newSite) {
            // A different site starts at its beginning
            adapter.resetHomeRows()
            clearPending()
            (recycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
            return
        }
        if (saved == null) return

        var target = saved.scroll
        if (saved.name == null) {
            target = HomeScrollPosition(0, saved.scroll.offset)
        } else {
            val same = next.indexOfFirst { it.list.name == saved.name }
            if (same >= 0) {
                target = HomeScrollPosition(same + adapter.headers, saved.scroll.offset)
            } else {
                val following = saved.following.firstNotNullOfOrNull { name ->
                    next.indexOfFirst { it.list.name == name }.takeIf { it >= 0 }
                }
                target = if (following != null) {
                    HomeScrollPosition(following + adapter.headers, 0)
                } else {
                    HomeScrollPosition(
                        saved.scroll.position.coerceIn(0, next.size + adapter.headers - 1),
                        0
                    )
                }
            }
        }

        val generations = previous.associate { it.list.name to it.generation }
        val refreshed = next.any { row ->
            generations[row.list.name]?.let { it != row.generation } ?: false
        }
        if (!wasCleared && !refreshed && target == saved.scroll && pending == null) return

        val restored = recycler.writeHomeScroll(target, next.size + adapter.headers) ?: return
        pending = anchor(restored, next)
        recycler.viewTreeObserver.removeOnPreDrawListener(this)
        recycler.viewTreeObserver.addOnPreDrawListener(this)
    }
}
