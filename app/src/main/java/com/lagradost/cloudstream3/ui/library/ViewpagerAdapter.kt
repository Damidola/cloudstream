package com.lagradost.cloudstream3.ui.library

import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.ui.setRecycledViewPool

import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.doOnAttach
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView.OnFlingListener
import com.google.android.material.appbar.AppBarLayout
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.LibraryViewpagerPageBinding
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.BaseAdapter
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.home.getSafeParcelable
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import java.util.Collections
import java.util.WeakHashMap

class ViewpagerAdapterViewHolderState(val binding: LibraryViewpagerPageBinding) :
    ViewHolderState<Bundle>(binding) {
    private fun toTop() {
        binding.pageRecyclerview.stopScroll()
        (binding.pageRecyclerview.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)
            ?.scrollToPositionWithOffset(0, 0)
    }

    /** A folder never opened in this process starts at the very top */
    fun startAtTop() = toTop()

    override fun save(): Bundle =
        Bundle().apply {
            putParcelable(
                "pageRecyclerview",
                binding.pageRecyclerview.layoutManager?.onSaveInstanceState()
            )
        }

    override fun restore(state: Bundle) {
        state.getSafeParcelable<Parcelable>("pageRecyclerview")?.let { recycle ->
            binding.pageRecyclerview.layoutManager?.onRestoreInstanceState(recycle)
        }
    }
}

private val librarySharedPool =
    newSharedPool { setMaxRecycledViews(BaseAdapter.CONTENT, 40) }

class ViewpagerAdapter(
    private val selection: LibrarySelection,
    val scrollCallback: (isScrollingDown: Boolean) -> Unit,
    val clickCallback: (SearchClickCallback) -> Unit
) : BaseAdapter<SyncAPI.Page, Bundle>(
    id = "ViewpagerAdapter".hashCode(),
    diffCallback = BaseDiffCallback(
        itemSame = { a, b ->
            a.title == b.title
        },
        contentSame = { a, b ->
            a.items == b.items && a.title == b.title
        }
    )) {

    private val pages = Collections.newSetFromMap(WeakHashMap<PageAdapter, Boolean>())

    fun updateSelection() = pages.forEach { it.updateSelection() }

    private val lists = WeakHashMap<com.lagradost.cloudstream3.ui.AutofitRecyclerView, Boolean>()

    fun updateColumns() {
        for (list in lists.keys.toList()) {
            val columns = list.context.libraryColumns()
            val page = list.adapter as? PageAdapter
            if (page != null) page.updateColumns(columns)
            else if (list.spanCount != columns) list.spanCount = columns
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Bundle> {
        return ViewpagerAdapterViewHolderState(
            LibraryViewpagerPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
    }

    override fun onUpdateContent(
        holder: ViewHolderState<Bundle>,
        item: SyncAPI.Page,
        position: Int
    ) {
        val binding = holder.view
        if (binding !is LibraryViewpagerPageBinding) return
        val list = binding.pageRecyclerview
        val adapter = list.adapter as? PageAdapter ?: return
        val old = adapter.immutableCurrentList.map { it.url }
        val new = item.items.map { it.url }
        val both = old.toSet().intersect(new.toSet())
        // Only another order begins at the top, nobody wants to lose the place for one new video
        val isSameOrder = isLayout(PHONE) && old.filter { it in both } == new.filter { it in both }
        adapter.submitList(item.items) { list.post { adapter.prepareCovers() } }
        if (!isSameOrder || both.isEmpty()) list.scrollToPosition(0)
    }

    override fun onBindContent(holder: ViewHolderState<Bundle>, item: SyncAPI.Page, position: Int) {
        val binding = holder.view
        if (binding !is LibraryViewpagerPageBinding) return

        val previousFolder = binding.pageRecyclerview.getTag(R.id.page_recyclerview)
        val folder = item.title.toString()
        if (previousFolder != folder) {
            // Restored afterwards from BaseAdapter's in-memory state, only within this process
            (holder as? ViewpagerAdapterViewHolderState)?.startAtTop()
        }
        binding.pageRecyclerview.setTag(R.id.page_recyclerview, folder)
        binding.pageRecyclerview.tag = position
        binding.pageRecyclerview.apply {
            // Android must not restore this folder's scroll position from a previous process
            isSaveEnabled = false
            val columns = binding.root.context.libraryColumns()
            lists[this] = true
            val existing = adapter as? PageAdapter
            if (existing != null && isLayout(PHONE) &&
                com.lagradost.cloudstream3.utils.PlusSettings.libraryColumns in 1..6
            ) existing.updateColumns(columns)
            else if (spanCount != columns) spanCount = columns
            // Disable Android 12+ rubbery stretch overscroll on folder covers
            overScrollMode = android.view.View.OVER_SCROLL_NEVER
            // Changes would blink
            if (isLayout(PHONE)) {
                folderPaging = true
                val bottom = (8 * resources.displayMetrics.density + 0.5f).toInt()
                clipToPadding = true
                if (paddingTop != 0 || paddingBottom != bottom)
                    setPadding(paddingLeft, 0, paddingRight, bottom)
                setRecycledViewPool(librarySharedPool)
                setHasFixedSize(true)
                itemAnimator = null
                layoutAnimation = null
                layoutTransition = null
                setItemViewCacheSize(16)
                layoutManager?.isItemPrefetchEnabled = true
            }
            if (adapter == null) { //  || rebind
                // On phones the width is known before the first layout
                val create = {
                    adapter = PageAdapter(
                        this,
                        selection,
                        clickCallback
                    ).apply {
                        pages += this
                        submitList(item.items) { post { prepareCovers() } }
                    }
                }
                if (isLayout(PHONE)) create()
                else doOnAttach { create() }
            } else {
                (adapter as? PageAdapter)?.apply { submitList(item.items) { post { prepareCovers() } } }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                    val diff = scrollY - oldScrollY

                    //Expand the top Appbar based on scroll direction up/down, simulate phone behavior
                    if (isLayout(TV or EMULATOR)) {
                        binding.root.rootView.findViewById<AppBarLayout>(R.id.search_bar)
                            ?.apply {
                                if (diff <= 0)
                                    setExpanded(true)
                                else
                                    setExpanded(false)
                            }
                    }
                    if (diff == 0) return@setOnScrollChangeListener
                    (adapter as? PageAdapter)?.prepareCovers()

                    scrollCallback.invoke(diff > 0)
                }
            } else {
                onFlingListener = object : OnFlingListener() {
                    override fun onFling(velocityX: Int, velocityY: Int): Boolean {
                        scrollCallback.invoke(velocityY > 0)
                        return false
                    }
                }
            }
        }
    }
}