package com.lagradost.cloudstream3.ui

import android.app.Activity
import android.os.Looper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.home.HomeChildItemAdapter
import com.lagradost.cloudstream3.ui.home.ParentItemAdapter
import com.lagradost.cloudstream3.ui.search.SearchAdapter

/** Making the views of a card is the slowest part of scrolling. So there are some before the first
 * swipe, made one by one while the phone has nothing else to do. */
object ReadyViews {
    private const val ROWS = 5
    private const val CARDS = 30
    private const val RESULTS = 18

    /** Has to be called on the main thread, when the homepage is there */
    fun prepare(activity: Activity) {
        val rows = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            setRecycledViewPool(ParentItemAdapter.sharedPool)
        }
        val row = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
            setRecycledViewPool(HomeChildItemAdapter.sharedPool)
        }
        val results = AutofitRecyclerView(activity).apply {
            setRecycledViewPool(SearchAdapter.sharedPool)
        }
        val wanted = listOf(
            Triple(row, HomeChildItemAdapter(id = 0) {}, CARDS),
            Triple(rows, ParentItemAdapter(id = 0, {}, {}), ROWS),
            Triple(results, SearchAdapter(results) {}, RESULTS),
        )
        Looper.myQueue().addIdleHandler {
            !activity.isDestroyed && safe { wanted.any { (list, adapter, count) -> add(list, adapter, count) } } == true
        }
    }

    /** @return False if there are enough */
    private fun add(list: RecyclerView, adapter: RecyclerView.Adapter<*>, count: Int): Boolean {
        val pool = list.recycledViewPool
        val old = pool.getRecycledViewCount(BaseAdapter.CONTENT)
        if (old >= count) return false
        pool.putRecycledView(adapter.createViewHolder(list, BaseAdapter.CONTENT))
        // Otherwise the pool is full
        return pool.getRecycledViewCount(BaseAdapter.CONTENT) > old
    }
}
