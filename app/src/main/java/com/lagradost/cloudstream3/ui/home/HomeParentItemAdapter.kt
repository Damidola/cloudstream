package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.view.ViewTreeObserver
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import androidx.core.view.children
import coil3.request.crossfade
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HomepageParentBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.BaseAdapter
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.search.SiteIcons
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.isRecyclerScrollable
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.ImageLoader.preloadImage
import com.lagradost.cloudstream3.utils.UIHelper.toPx

class LoadClickCallback(
    val action: Int = 0,
    val view: View,
    val position: Int,
    val response: LoadResponse
)

open class ParentItemAdapter(
    id: Int,
    private val clickCallback: (SearchClickCallback) -> Unit,
    private val moreInfoClickCallback: (HomeViewModel.ExpandableHomepageList) -> Unit,
    private val expandCallback: ((String) -> Unit)? = null,
    /** The name identifies the row, use this to display something else */
    private val title: (HomeViewModel.ExpandableHomepageList) -> String = { it.list.name },
    /** Address of a picture next to the title */
    private val icon: ((HomeViewModel.ExpandableHomepageList) -> String?)? = null,
    /** Shows a button for the settings of the row */
    private val settingsCallback: ((HomeViewModel.ExpandableHomepageList) -> Unit)? = null,
) : BaseAdapter<HomeViewModel.ExpandableHomepageList, Bundle>(
    id,
    diffCallback = BaseDiffCallback(
        itemSame = { a, b -> a.list.name == b.list.name },
        contentSame = { a, b ->
            com.lagradost.cloudstream3.ui.search.SearchCardDiff.sameList(a.list.list, b.list.list) &&
                    a.list.isHorizontalImages == b.list.isHorizontalImages &&
                    a.hasNext == b.hasNext &&
                    a.isLoading == b.isLoading && a.generation == b.generation
        })
) {
    internal var onHomeScrollIdle: (() -> Unit)? = null

    /** Columns on the screen with two rows of cards, 0 for a single row that scrolls */
    var columns = 0
        set(value) {
            if (field == value) return
            field = value
            val count = itemCount - headers
            if (count > 0) notifyItemRangeChanged(headers, count)
        }

    companion object {
        /** Rows of cards if there are columns */
        const val GRID_ROWS = 2

        /** Cards that are left when the next page is loaded */
        private const val CARDS_LEFT = 16

        /** Covers to the right of the screen that are loaded while the row moves */
        private const val COVERS_AHEAD = 9

        /** Cards that are on screen in a row that scrolls */
        private const val ROW_CARDS = 6

        val sharedPool =
            newSharedPool { setMaxRecycledViews(CONTENT, 24) }

        /** Width and height of the cards if there are [columns], otherwise the usual size */
        fun cardSize(context: Context, columns: Int, isWide: Boolean): Pair<Int, Int> {
            if (columns <= 0)
                return HomeChildItemAdapter.minPosterSize to HomeChildItemAdapter.maxPosterSize
            // Both sides of the list and of every card
            val space = context.resources.displayMetrics.widthPixels - 10.toPx
            val width = space / columns - 4.toPx
            return width to (if (isWide) width * 9 / 16 else (width / 0.68).toInt())
        }
    }

    private var preparedAt = 0 to 0
    private var preparedList: List<*>? = null

    /** The covers of the next [rows] below and above the screen are there before they are scrolled
     * to, and those to the right of the rows on screen */
    fun prepareAround(recyclerView: RecyclerView, rows: Int, cards: Int) {
        if (!isLayout(PHONE)) return
        val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        val list = immutableCurrentList
        // Called for every step of the scrolling
        if (last < 0 || first to last == preparedAt && list === preparedList) return
        preparedAt = first to last
        preparedList = list
        val context = recyclerView.context
        fun load(index: Int, isOnScreen: Boolean) {
            val row = list.getOrNull(index - headers)?.list ?: return
            val size = cardSize(context, columns, row.isHorizontalImages)
            val count = maxOf(cards, columns * GRID_ROWS)
            val wanted = if (isOnScreen) row.list.drop(count).take(COVERS_AHEAD) else row.list.take(count)
            for (card in wanted) Covers.prepare(context, Covers.of(card, size) ?: continue)
        }
        for (index in last + 1..last + rows) load(index, isOnScreen = false)
        for (index in first - 1 downTo first - rows) load(index, isOnScreen = false)
        // Two rows of cards do not scroll to the side
        if (columns <= 0) for (index in first..last) load(index, isOnScreen = true)
    }

    /** Eagerly preloads the first [firstCount] covers of EVERY plugin row into Coil memory cache
     * so no plugin row in Search ever has missing/lazily-loading first covers. */
    fun prepareAllFirstCovers(
        context: Context,
        rows: List<HomeViewModel.ExpandableHomepageList>,
        firstCount: Int = 3
    ) {
        if (!isLayout(PHONE) || rows.isEmpty()) return
        for (row in rows) {
            val info = row.list
            if (info.list.isEmpty()) continue
            val size = cardSize(context, columns, info.isHorizontalImages)
            for (card in info.list.take(firstCount)) {
                Covers.prepare(context, Covers.of(card, size) ?: continue)
            }
        }
    }

    internal class RowScrollListener : RecyclerView.OnScrollListener() {
        var adapter: ParentItemAdapter? = null
        var rowHolder: ParentItemHolder? = null
        var isHome: Boolean = false
        var name: String = ""
        var expandCount: Int = 0
        var coversUntil: Int = 0

        fun bind(owner: ParentItemAdapter, holder: ParentItemHolder?, home: Boolean, rowName: String) {
            adapter = owner
            rowHolder = holder
            isHome = home
            name = rowName
            expandCount = 0
            coversUntil = 0
        }

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dx <= 0) return
            val owner = adapter ?: return
            val childAdapter = recyclerView.adapter as? HomeChildItemAdapter ?: return
            val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
            val count = childAdapter.itemCount
            val last = manager.findLastVisibleItemPosition()
            if (last > coversUntil - COVERS_AHEAD && isLayout(PHONE)) {
                val videos = childAdapter.immutableCurrentList
                for (index in maxOf(last + 1, coversUntil)..last + COVERS_AHEAD) {
                    val video = videos.getOrNull(index) ?: break
                    coversUntil = index + 1
                    Covers.prepare(
                        recyclerView.context,
                        Covers.of(video, childAdapter.coverSize) ?: continue
                    )
                }
            }
            if (!childAdapter.hasNext || expandCount == count || last < count - CARDS_LEFT) return
            expandCount = count
            owner.expandCallback?.invoke(name)
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            super.onScrollStateChanged(recyclerView, newState)
            val owner = adapter ?: return
            val holder = rowHolder
            if (isHome && holder != null) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    holder.pendingHomeScroll = null
                }
                owner.rememberHomeRow(holder)
                if (newState == RecyclerView.SCROLL_STATE_IDLE) owner.onHomeScrollIdle?.invoke()
            }

            val childAdapter = recyclerView.adapter as? HomeChildItemAdapter ?: return
            val count = childAdapter.itemCount
            if (!recyclerView.isRecyclerScrollable() && childAdapter.hasNext && expandCount != count) {
                expandCount = count
                owner.expandCallback?.invoke(name)
            }
        }
    }

    data class ParentItemHolder(val binding: ViewBinding) : ViewHolderState<Bundle>(binding) {
        internal var homeOwner: java.lang.ref.WeakReference<ParentItemAdapter>? = null
        internal var homeName: String? = null
        internal var homeEpoch = 0
        internal var pendingHomeScroll: HomeScrollPosition? = null
        internal var homeBeforeDraw: ViewTreeObserver.OnPreDrawListener? = null
        internal var homeObserver: ViewTreeObserver? = null
        internal val childIcon: ImageView? = binding.root.findViewById(R.id.home_child_icon)
        internal val childSettings: View? = binding.root.findViewById(R.id.home_child_settings)
        internal val childPlace: ViewGroup? = binding.root.findViewById(R.id.home_child_place)
        internal var scrollListener: RowScrollListener? = null

        override fun save(): Bundle = Bundle().apply {
            val recyclerView = (binding as? HomepageParentBinding)?.homeChildRecyclerview
            putString("key", recyclerView?.getTag(R.id.home_child_recyclerview) as? String)
            putParcelable(
                "value",
                recyclerView?.layoutManager?.onSaveInstanceState()
            )
            (recyclerView?.adapter as? BaseAdapter<*, *>)?.save(recyclerView)
        }

        override fun restore(state: Bundle) {
            val recyclerView = (binding as? HomepageParentBinding)?.homeChildRecyclerview
            homeOwner?.get()?.let { owner ->
                owner.restoreHomeRow(this)
                return
            }
            // Something else was in this place, or it was loaded again
            if (state.getString("key") !=
                recyclerView?.getTag(R.id.home_child_recyclerview) as? String
            ) return
            recyclerView?.layoutManager?.onRestoreInstanceState(
                state.getSafeParcelable<Parcelable>("value")
            )
        }
    }

    override fun submitList(
        list: Collection<HomeViewModel.ExpandableHomepageList>?,
        commitCallback: Runnable?
    ) {
        super.submitList(list?.sortedBy { it.list.list.isEmpty() && !it.isLoading }, commitCallback)
    }

    /** The text of the titles has changed but not the rows */
    fun updateTitles() {
        val count = immutableCurrentList.size
        if (count > 0) notifyItemRangeChanged(headers, count, Any())
    }

    override fun onUpdateContent(
        holder: ViewHolderState<Bundle>,
        item: HomeViewModel.ExpandableHomepageList,
        position: Int
    ) {
        val binding = holder.view
        if (binding !is HomepageParentBinding) return
        setHomeOverscroll(binding)
        // Until now it was only the place for the videos
        if (binding.homeChildRecyclerview.isGone != item.isLoading ||
            binding.homeChildRecyclerview.getTag(R.id.home_child_recyclerview) != keyOf(item)
        )
            return onBindContent(holder, item, position)
        bindClick(binding, item)
        binding.homeChildMoreInfo.text = siteTitle(title(item))
        (binding.homeChildRecyclerview.adapter as? HomeChildItemAdapter)?.apply {
            bindVideos(binding, this, item, isSame = true)
        }
        if (columns > 0) bindGrid(binding.homeChildRecyclerview, item.list.isHorizontalImages)
    }

    /** Rows are shared with other screens; only Home stops stretching at its edges */
    private fun setHomeOverscroll(binding: HomepageParentBinding) {
        if (isLayout(PHONE) && binding.homeChildRecyclerview.itemAnimator != null)
            binding.homeChildRecyclerview.itemAnimator = null
        if (this is HomeParentItemAdapterPreview) {
            binding.homeChildRecyclerview.overScrollMode = View.OVER_SCROLL_NEVER
        } else if (isLayout(PHONE)) {
            binding.homeChildRecyclerview.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
    }

    private fun keyOf(item: HomeViewModel.ExpandableHomepageList) =
        "${item.generation} ${item.list.name}"

    /** Home keeps the horizontal position of each row across reloads, by the name of the row */
    private val homeScroll = object :
        LinkedHashMap<String, HomeScrollPosition>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, HomeScrollPosition>?
        ): Boolean = size > 300
    }
    private var homeEpoch = 0
    private val homeReference by lazy { java.lang.ref.WeakReference<ParentItemAdapter>(this) }

    internal fun rememberHomeRow(holder: ParentItemHolder) {
        if (holder.homeOwner?.get() !== this || holder.homeEpoch != homeEpoch) return
        val name = holder.homeName ?: return
        val recycler = (holder.binding as? HomepageParentBinding)?.homeChildRecyclerview ?: return
        val saved = holder.pendingHomeScroll
            ?: if ((recycler.adapter?.itemCount ?: 0) > 0) recycler.readHomeScroll() else null
        if (saved != null) homeScroll[name] = saved
    }

    internal fun saveHomeRows(recycler: RecyclerView) {
        for (child in recycler.children) {
            (recycler.getChildViewHolder(child) as? ParentItemHolder)?.let { rememberHomeRow(it) }
        }
    }

    internal fun homeCardStart(name: String): Int = homeScroll[name]?.position ?: 0

    internal fun resetHomeRows() {
        homeScroll.clear()
        homeEpoch++
    }

    internal fun restoreHomeRow(holder: ParentItemHolder) {
        val recycler = (holder.binding as? HomepageParentBinding)?.homeChildRecyclerview ?: return
        val name = holder.homeName ?: return
        val count = recycler.adapter?.itemCount ?: 0
        if (count <= 0) return
        val saved = homeScroll[name] ?: HomeScrollPosition(0, 0)
        holder.pendingHomeScroll = recycler.writeHomeScroll(saved, count)
        holder.homeBeforeDraw?.let { old ->
            val observer = holder.homeObserver
            if (observer != null && observer.isAlive) observer.removeOnPreDrawListener(old)
            else recycler.viewTreeObserver.removeOnPreDrawListener(old)
        }
        val observer = recycler.viewTreeObserver
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (observer.isAlive) observer.removeOnPreDrawListener(this)
                else recycler.viewTreeObserver.removeOnPreDrawListener(this)
                holder.pendingHomeScroll = null
                holder.homeBeforeDraw = null
                holder.homeObserver = null
                return true
            }
        }
        holder.homeBeforeDraw = listener
        holder.homeObserver = observer
        observer.addOnPreDrawListener(listener)
    }

    override fun onClearView(holder: ViewHolderState<Bundle>) {
        if (this is HomeParentItemAdapterPreview) {
            (holder as? ParentItemHolder)?.let { rememberHomeRow(it) }
        }
        super.onClearView(holder)
    }

    private fun bindVideos(
        binding: HomepageParentBinding, adapter: HomeChildItemAdapter,
        item: HomeViewModel.ExpandableHomepageList, isSame: Boolean
    ) {
        val list = item.list.list
        adapter.hasNext = item.hasNext
        // When updating the same row in-place, diff incrementally so visible cards never rebind.
        // When binding a recycled holder to a different category row, swap synchronously in O(1)
        // so GapWorker prefetches the new row's cards on the same frame without a background DiffUtil stall.
        if (isSame) adapter.submitList(list) else adapter.submitIncomparableList(list)
    }

    override fun onBindContent(
        holder: ViewHolderState<Bundle>,
        item: HomeViewModel.ExpandableHomepageList,
        position: Int
    ) {
        val startFocus = R.id.nav_rail_view
        val endFocus = FOCUS_SELF
        val binding = holder.view
        if (binding !is HomepageParentBinding) return
        setHomeOverscroll(binding)
        val info = item.list
        val rowHolder = holder as? ParentItemHolder
        val isHome = this is HomeParentItemAdapterPreview
        var resetHomeScroll = false
        if (rowHolder != null) {
            if (isHome) {
                rememberHomeRow(rowHolder)
                resetHomeScroll = rowHolder.homeOwner?.get() !== this ||
                    rowHolder.homeName != info.name || rowHolder.homeEpoch != homeEpoch
            }
            rowHolder.pendingHomeScroll = null
            rowHolder.homeOwner = if (isHome) homeReference else null
            rowHolder.homeName = if (isHome) info.name else null
            rowHolder.homeEpoch = homeEpoch
        }
        val newKey = keyOf(item)
        val sameRowKey = binding.homeChildRecyclerview.getTag(R.id.home_child_recyclerview) == newKey
        bindPlace(binding, rowHolder, item.isLoading)
        bindClick(binding, item)
        binding.homeChildRecyclerview.setTag(R.id.home_child_recyclerview, newKey)
        binding.apply {
            val targetSize = if (columns > 0) cardSize(homeChildRecyclerview.context, columns, info.isHorizontalImages) else null
            val currentAdapter = homeChildRecyclerview.adapter as? HomeChildItemAdapter
            if (currentAdapter == null) {
                homeChildRecyclerview.setRecycledViewPool(HomeChildItemAdapter.sharedPool)
                if (isLayout(PHONE)) {
                    homeChildRecyclerview.itemAnimator = null
                    homeChildRecyclerview.layoutTransition = null
                    homeChildRecyclerview.setHasFixedSize(true)
                    homeChildRecyclerview.setItemViewCacheSize(12)
                }
                homeChildRecyclerview.adapter = HomeChildItemAdapter(
                    id = id + position + 100,
                    clickCallback = clickCallback,
                    nextFocusUp = homeChildRecyclerview.nextFocusUpId,
                    nextFocusDown = homeChildRecyclerview.nextFocusDownId,
                ).apply {
                    // Set cardSize BEFORE bindVideos so cards are bound once with the exact coverSize (no double-bind flicker)
                    cardSize = targetSize
                    // All rows look the same on phones
                    isHorizontal = info.isHorizontalImages && !isLayout(PHONE)
                    bindVideos(binding, this, item, isSame = true)
                }
            } else {
                currentAdapter.apply {
                    if (cardSize != targetSize) cardSize = targetSize
                    // All rows look the same on phones
                    val targetHoriz = info.isHorizontalImages && !isLayout(PHONE)
                    if (isHorizontal != targetHoriz) isHorizontal = targetHoriz
                    this.clickCallback = this@ParentItemAdapter.clickCallback
                    nextFocusUp = homeChildRecyclerview.nextFocusUpId
                    nextFocusDown = homeChildRecyclerview.nextFocusDownId
                    bindVideos(binding, this, item, isSame = sameRowKey)
                }
            }

            if (columns > 0) bindGrid(homeChildRecyclerview, info.isHorizontalImages)
            else {
                val existingLm = homeChildRecyclerview.layoutManager as? com.lagradost.cloudstream3.ui.result.LinearListLayout
                if (existingLm == null || existingLm.orientation != RecyclerView.HORIZONTAL) {
                    homeChildRecyclerview.setLinearListLayout(
                        isHorizontal = true,
                        nextLeft = startFocus,
                        nextRight = endFocus,
                    )
                }
                (homeChildRecyclerview.layoutManager as? LinearLayoutManager)?.let { lm ->
                    if (lm.initialPrefetchItemCount != ROW_CARDS) lm.initialPrefetchItemCount = ROW_CARDS
                }
            }
            if (isHome && rowHolder != null &&
                (homeScroll.containsKey(info.name) || resetHomeScroll)
            ) {
                restoreHomeRow(rowHolder)
            }
            val titleText = siteTitle(title(item))
            if (homeChildMoreInfo.text != titleText) homeChildMoreInfo.text = titleText
            // The views are shared with pages that do not have this
            (rowHolder?.childIcon ?: root.findViewById(R.id.home_child_icon))?.apply {
                val url = icon?.invoke(item)
                val show = url != null
                if (isVisible != show) isVisible = show
                if (url != null) SiteIcons.show(this, url)
            }
            (rowHolder?.childSettings ?: root.findViewById(R.id.home_child_settings))?.apply {
                val show = settingsCallback != null
                if (isVisible != show) isVisible = show
                if (show) setOnClickListener { settingsCallback?.invoke(item) }
            }

            // Reuse a single scroll listener per holder so scrolling never clears/allocates listeners on bind
            val listener = rowHolder?.scrollListener ?: RowScrollListener().also {
                homeChildRecyclerview.clearOnScrollListeners()
                homeChildRecyclerview.addOnScrollListener(it)
                rowHolder?.scrollListener = it
            }
            listener.bind(this@ParentItemAdapter, rowHolder, isHome, info.name)
        }
    }

    /** Two rows that are scrolled to the right together */
    private fun bindGrid(recycler: RecyclerView, isWide: Boolean) {
        val adapter = recycler.adapter as? HomeChildItemAdapter ?: return
        val context = recycler.context
        val size = cardSize(context, columns, isWide)
        if (adapter.cardSize != size) {
            adapter.cardSize = size
            adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
        // A row alone would have a hole below it
        val rows = if (adapter.itemCount <= columns) 1 else GRID_ROWS
        val manager = recycler.layoutManager as? GridLayoutManager
            ?: GridLayoutManager(context, rows, RecyclerView.HORIZONTAL, false)
                .also { recycler.layoutManager = it }
        manager.spanCount = rows
        // All cards of the next row are made before it is on screen and not while it comes
        manager.initialPrefetchItemCount = (columns + 1) * rows
    }

    private fun bindClick(
        binding: HomepageParentBinding, item: HomeViewModel.ExpandableHomepageList
    ) {
        if (!isLayout(PHONE or EMULATOR)) return
        binding.homeChildMoreInfo.setOnClickListener {
            if (!item.isLoading) moreInfoClickCallback.invoke(item)
        }
    }

    /** Subtle dark-gray skeleton cards of the same size so loading rows never show a black void */
    private fun bindPlace(
        binding: HomepageParentBinding,
        rowHolder: ParentItemHolder?,
        isLoading: Boolean
    ) {
        if (binding.homeChildRecyclerview.isGone != isLoading) {
            binding.homeChildRecyclerview.isGone = isLoading
        }
        val place = rowHolder?.childPlace ?: binding.root.findViewById<ViewGroup>(R.id.home_child_place) ?: return
        if (place.isVisible != isLoading) place.isVisible = isLoading
        if (!isLoading) return
        val ctx = place.context
        val height = HomeChildItemAdapter.rowHeight(ctx)
        if (place.layoutParams.height != height)
            place.layoutParams = place.layoutParams.apply { this.height = height }
        if (place.childCount == 0) {
            val row = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                setPadding(8.toPx, 4.toPx, 8.toPx, 4.toPx)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val cardW = HomeChildItemAdapter.minPosterSize.takeIf { it > 0 } ?: 116.toPx
            val cardH = (height - 8.toPx).coerceAtLeast(120.toPx)
            val strokePx = 1.toPx.coerceAtLeast(1)
            val radiusPx = 10.toPx.toFloat()
            repeat(4) {
                val card = View(ctx).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = radiusPx
                        setColor(com.lagradost.cloudstream3.ui.search.SiteSkeletonCard.SKELETON_COLOR)
                        setStroke(strokePx, com.lagradost.cloudstream3.ui.search.SiteSkeletonCard.SKELETON_STROKE_COLOR)
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(cardW, cardH).apply {
                        marginEnd = 8.toPx
                    }
                }
                row.addView(card)
            }
            place.addView(row)
        }
    }

    override fun onCreateContent(parent: ViewGroup): ParentItemHolder {
        val layoutResId = when {
            isLayout(TV) -> R.layout.homepage_parent_tv
            isLayout(EMULATOR) -> R.layout.homepage_parent_emulator
            else -> R.layout.homepage_parent
        }

        val inflater = LayoutInflater.from(parent.context)
        val binding = try {
            HomepageParentBinding.bind(inflater.inflate(layoutResId, parent, false))
        } catch (t: Throwable) {
            logError(t)
            // just in case someone forgot we don't want to crash
            HomepageParentBinding.inflate(inflater)
        }

        return ParentItemHolder(binding)
    }
}

@Suppress("DEPRECATION")
inline fun <reified T> Bundle.getSafeParcelable(key: String): T? =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) getParcelable(key)
    else getParcelable(key, T::class.java)