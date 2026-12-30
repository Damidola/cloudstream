package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.cardview.widget.CardView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.fullScreenDialog
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.HtmlTextCleaner
import coil3.request.crossfade
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Full-screen Aniyomi/Mihon-style plugin browser:
 *  - Top bar: ← + inline editable search query + ✕ clear + Grid/columns icon + Sort icon
 *  - Second row: compact pill chips (Search + Popular / Latest / homepage categories + Sort pill)
 *  - Main grid: tight edge-to-edge 3-column rounded poster grid with bottom gradient scrim & 2-line title overlay
 *  - Immediately displays ALL already-found Search videos with live SearchViewModel sync */
object PluginSiteBrowserDialog {
    private data class TabState(
        val title: String,
        val mainPageIndex: Int? = null, // null = Search tab
        val items: MutableList<SearchResponse> = ArrayList(),
        var page: Int = 0,
        var hasNext: Boolean = true,
        var isLoading: Boolean = false,
        var initialized: Boolean = false,
        var customQuery: String? = null, // non-null if user edited query inline
    )

    private class GridHolder(
        val root: CardView,
        val poster: ImageView,
        val title: TextView,
    ) : RecyclerView.ViewHolder(root)

    private class AniyomiGridAdapter(
        private val activity: Activity,
        private val columnsProvider: () -> Int,
        private val onClick: (SearchClickCallback) -> Unit,
    ) : ListAdapter<SearchResponse, GridHolder>(object : DiffUtil.ItemCallback<SearchResponse>() {
        override fun areItemsTheSame(a: SearchResponse, b: SearchResponse) = a.url == b.url
        override fun areContentsTheSame(a: SearchResponse, b: SearchResponse) =
            a.url == b.url && a.name == b.name && a.posterUrl == b.posterUrl
    }) {
        private val radiusPx = 8.toPx.toFloat()

        fun tileSize(): Pair<Int, Int> {
            val cols = columnsProvider().coerceIn(1, 6)
            val screenW = activity.resources.displayMetrics.widthPixels - 8.toPx
            val w = (screenW / cols - 6.toPx).coerceAtLeast(1)
            val h = (w * 1.42f).toInt().coerceAtLeast(1)
            return w to h
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GridHolder {
            val card = CardView(parent.context).apply {
                radius = radiusPx
                cardElevation = 0f
                setCardBackgroundColor(activity.colorFromAttribute(R.attr.primaryGrayBackground))
                val margin = 3.toPx
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    tileSize().second
                ).apply { setMargins(margin, margin, margin, margin) }
            }
            val frame = FrameLayout(parent.context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val poster = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val scrim = View(parent.context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.TRANSPARENT, Color.argb(210, 0, 0, 0))
                )
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 58.toPx, Gravity.BOTTOM
                )
            }
            val title = TextView(parent.context).apply {
                setTextColor(Color.WHITE)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(6.toPx, 2.toPx, 6.toPx, 6.toPx)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            }
            frame.addView(poster)
            frame.addView(scrim)
            frame.addView(title)
            card.addView(frame)
            return GridHolder(card, poster, title)
        }

        override fun onBindViewHolder(holder: GridHolder, position: Int) {
            val item = getItem(position)
            val cols = columnsProvider().coerceIn(1, 6)
            val (w, h) = tileSize()
            if (holder.root.layoutParams.height != h) {
                holder.root.layoutParams = holder.root.layoutParams.apply { height = h }
            }
            holder.title.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                when {
                    cols >= 5 -> 9.5f
                    cols == 4 -> 10.5f
                    cols == 3 -> 11.5f
                    else -> 12.5f
                }
            )
            holder.title.text = HtmlTextCleaner.clean(item.name)

            val key = item.posterUrl ?: ""
            if (holder.poster.tag != key) {
                holder.poster.tag = key
                // Instant frame-1 hit from Search's shared memory cache if already loaded
                val cached = item.posterUrl?.let { Covers.inAnySize(activity, it) }
                if (cached != null) {
                    holder.poster.setImageDrawable(cached)
                }
                val cover = Covers.of(item, w to h)
                if (cover != null) {
                    Covers.show(holder.poster, cover) {
                        if (cached == null) {
                            holder.poster.loadImage(item.posterUrl) { crossfade(false) }
                        }
                    }
                } else if (cached == null) {
                    holder.poster.loadImage(item.posterUrl) { crossfade(false) }
                }
            }

            holder.root.setOnClickListener {
                onClick(SearchClickCallback(SEARCH_ACTION_LOAD, holder.root, position, item))
            }
            holder.root.setOnLongClickListener {
                onClick(SearchClickCallback(SEARCH_ACTION_SHOW_METADATA, holder.root, position, item))
                true
            }
        }
    }

    fun open(
        activity: Activity,
        siteName: String,
        initialQuery: String,
        initialSearch: ExpandableSearchList,
        initialFilters: SearchFilters,
        searchLiveData: LiveData<Map<String, ExpandableSearchList>>,
        expandSearch: suspend (String) -> HomeViewModel.ExpandableHomepageList?
    ) {
        val api: MainAPI? = getApiFromNameNull(siteName)
        val repo = api?.let { APIRepository(it) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var loadJob: Job? = null

        val textColor = activity.colorFromAttribute(R.attr.textColor)
        val grayColor = activity.colorFromAttribute(R.attr.grayTextColor)
        val bgColor = activity.colorFromAttribute(R.attr.primaryBlackBackground)
        val chipBg = activity.colorFromAttribute(R.attr.primaryGrayBackground)
        val accent = activity.colorFromAttribute(R.attr.colorPrimary)
        val outlineColor = ColorUtils.setAlphaComponent(grayColor, 95)

        val tabs = ArrayList<TabState>().apply {
            add(
                TabState(
                    title = activity.getString(R.string.site_browser_search_tab),
                    mainPageIndex = null,
                    items = initialSearch.list.toMutableList(),
                    page = initialSearch.currentPage,
                    hasNext = initialSearch.hasNext,
                    initialized = true
                )
            )
            api?.mainPage.orEmpty().forEachIndexed { mpIdx, mp ->
                add(TabState(title = mp.name, mainPageIndex = mpIdx))
            }
        }

        var currentTabIndex = 0
        var columns = PlusSettings.siteBrowserColumns
        var sort = initialFilters.sort
        var displayedCards: List<SearchResponse> = emptyList()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val dialog = fullScreenDialog(activity, root)

        // 1. Top App Bar (← | editable query | ✕ | Grid icon | Sort icon)
        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4.toPx, 4.toPx, 6.toPx, 2.toPx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 46.toPx
            )
        }

        val backBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_baseline_arrow_back_24)
            setColorFilter(textColor)
            setPadding(8.toPx, 8.toPx, 8.toPx, 8.toPx)
            layoutParams = LinearLayout.LayoutParams(40.toPx, 40.toPx)
            setOnClickListener { dialog.dismissSafe(activity) }
        }
        topBar.addView(backBtn)

        val queryInput = EditText(activity).apply {
            setText(initialQuery)
            hint = siteTitle(siteName)
            setTextColor(textColor)
            setHintTextColor(grayColor)
            textSize = 15.5f
            background = null
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(4.toPx, 0, 4.toPx, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        topBar.addView(queryInput)

        val clearBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_baseline_close_24)
            setColorFilter(grayColor)
            isVisible = initialQuery.isNotBlank()
            setPadding(7.toPx, 7.toPx, 7.toPx, 7.toPx)
            layoutParams = LinearLayout.LayoutParams(34.toPx, 34.toPx)
            setOnClickListener {
                queryInput.setText("")
                queryInput.requestFocus()
            }
        }
        queryInput.doAfterTextChanged {
            clearBtn.isVisible = !it.isNullOrBlank()
        }
        topBar.addView(clearBtn)

        val colsBtn = ImageView(activity).apply {
            setImageResource(R.drawable.baseline_grid_view_24)
            setColorFilter(textColor)
            contentDescription = activity.resources.getQuantityString(R.plurals.source_columns, columns, columns)
            setPadding(7.toPx, 7.toPx, 7.toPx, 7.toPx)
            layoutParams = LinearLayout.LayoutParams(36.toPx, 36.toPx)
        }
        topBar.addView(colsBtn)

        val sortBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_baseline_sort_24)
            setColorFilter(textColor)
            contentDescription = activity.getString(R.string.search_sort)
            setPadding(7.toPx, 7.toPx, 7.toPx, 7.toPx)
            layoutParams = LinearLayout.LayoutParams(36.toPx, 36.toPx)
        }
        topBar.addView(sortBtn)
        root.addView(topBar)

        // 2. Second Row: compact Aniyomi/Mihon pill chips (Search + Popular/Latest/categories + Sort pill)
        val chipStrip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.toPx, 2.toPx, 8.toPx, 6.toPx)
        }
        val chipScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipStrip)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(chipScroll)

        val progress = ProgressBar(activity).apply {
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(26.toPx, 26.toPx).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = 10.toPx
            }
        }
        root.addView(progress)

        // 3. Main tight edge-to-edge vertical poster grid
        val recycler = RecyclerView(activity).apply {
            itemAnimator = null
            clipToPadding = false
            setPadding(3.toPx, 0, 3.toPx, 12.toPx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(recycler)

        val adapter = AniyomiGridAdapter(activity, { columns }) { callback ->
            SearchHelper.handleSearchClickCallback(callback)
        }
        recycler.adapter = adapter
        val layoutManager = GridLayoutManager(activity, columns)
        recycler.layoutManager = layoutManager

        fun computeFiltered(tab: TabState): List<SearchResponse> {
            val f = if (tab.mainPageIndex == null) {
                initialFilters.copy(sort = sort).withDefaultsOf(PluginSearchSettings[siteName])
            } else {
                SearchFilters(sort = sort)
            }
            return SearchFilterEngine.apply(HiddenVideos.filter(tab.items), f)
        }

        fun prepareAheadCovers(cards: List<SearchResponse>, fromIndex: Int) {
            if (cards.isEmpty() || fromIndex >= cards.size) return
            val size = adapter.tileSize()
            for (i in fromIndex until minOf(cards.size, fromIndex + columns * 3)) {
                Covers.of(cards[i], size)?.let { Covers.prepare(activity, it) }
            }
        }

        fun renderCurrent(scrollToTop: Boolean = false) {
            val tab = tabs[currentTabIndex]
            val cards = computeFiltered(tab)
            displayedCards = cards
            adapter.submitList(cards)
            progress.isVisible = tab.isLoading && cards.isEmpty()
            prepareAheadCovers(cards, 0)
            if (scrollToTop) recycler.scrollToPosition(0)
        }

        fun loadMoreCurrent() {
            val tab = tabs[currentTabIndex]
            if (tab.isLoading || !tab.hasNext) return
            tab.isLoading = true
            if (displayedCards.isEmpty()) progress.isVisible = true
            val tabIdx = currentTabIndex
            loadJob = scope.launch {
                try {
                    if (tab.mainPageIndex == null) {
                        val customQ = tab.customQuery
                        if (customQ != null && repo != null) {
                            val nextPage = tab.page + 1
                            val res = withContext(Dispatchers.IO) { repo.search(customQ, nextPage) }
                            if (res is Resource.Success) {
                                val existing = tab.items.mapTo(HashSet()) { it.url }
                                val added = res.value.items.filter { existing.add(it.url) }
                                tab.items.addAll(added)
                                tab.page = nextPage
                                tab.hasNext = res.value.hasNext && added.isNotEmpty()
                            } else {
                                tab.hasNext = false
                            }
                        } else {
                            val expanded = withContext(Dispatchers.IO) { expandSearch(siteName) }
                            val latest = searchLiveData.value?.get(siteName)
                            if (latest != null && latest.list.size >= tab.items.size) {
                                tab.items.clear()
                                tab.items.addAll(latest.list)
                                tab.page = latest.currentPage
                                tab.hasNext = latest.hasNext
                            } else if (expanded != null) {
                                tab.items.clear()
                                tab.items.addAll(expanded.list.list)
                                tab.page = expanded.currentPage
                                tab.hasNext = expanded.hasNext
                            }
                        }
                    } else if (repo != null) {
                        val nextPage = tab.page + 1
                        val res = withContext(Dispatchers.IO) {
                            repo.getMainPage(nextPage, tab.mainPageIndex)
                        }
                        if (res is Resource.Success) {
                            val pages = res.value.filterNotNull()
                            val fetched = pages.flatMap { p -> p.items.flatMap { it.list } }
                            val existing = tab.items.mapTo(HashSet()) { it.url }
                            val added = fetched.filter { existing.add(it.url) }
                            tab.items.addAll(added)
                            tab.page = nextPage
                            tab.hasNext = pages.any { it.hasNext } && added.isNotEmpty()
                        } else {
                            tab.hasNext = false
                        }
                    } else {
                        tab.hasNext = false
                    }
                    tab.initialized = true
                } finally {
                    tab.isLoading = false
                    if (currentTabIndex == tabIdx) renderCurrent()
                }
            }
        }

        // Live-sync Search tab with SearchViewModel (when not overridden by an inline custom query)
        val searchObserver = Observer<Map<String, ExpandableSearchList>> { map ->
            val searchTab = tabs[0]
            if (searchTab.customQuery != null) return@Observer
            val updated = map[siteName] ?: return@Observer
            if (updated.list.size != searchTab.items.size || updated.hasNext != searchTab.hasNext) {
                searchTab.items.clear()
                searchTab.items.addAll(updated.list)
                searchTab.page = updated.currentPage
                searchTab.hasNext = updated.hasNext
                if (currentTabIndex == 0) renderCurrent()
            }
        }
        searchLiveData.observeForever(searchObserver)

        fun pillView(label: String, active: Boolean, onClick: () -> Unit): TextView {
            return TextView(activity).apply {
                text = label
                textSize = 12.5f
                maxLines = 1
                setTextColor(if (active) textColor else grayColor)
                background = GradientDrawable().apply {
                    cornerRadius = 8.toPx.toFloat()
                    if (active) {
                        setColor(ColorUtils.blendARGB(chipBg, accent, 0.22f))
                    } else {
                        setColor(Color.TRANSPARENT)
                        setStroke(1.toPx.coerceAtLeast(1), outlineColor)
                    }
                }
                setPadding(12.toPx, 5.toPx, 12.toPx, 5.toPx)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 6.toPx }
                setOnClickListener { onClick() }
            }
        }

        fun sortLabel(): String = when (sort) {
            SearchSort.DEFAULT -> activity.getString(R.string.search_sort)
            SearchSort.LONGEST -> activity.getString(R.string.search_sort_length) + " ↓"
            SearchSort.SHORTEST -> activity.getString(R.string.search_sort_length) + " ↑"
            else -> activity.getString(sort.label)
        }

        fun renderChips() {
            chipStrip.removeAllViews()
            tabs.forEachIndexed { idx, tab ->
                chipStrip.addView(pillView(tab.title, idx == currentTabIndex) {
                    if (currentTabIndex == idx) return@pillView
                    loadJob?.cancel()
                    currentTabIndex = idx
                    renderChips()
                    renderCurrent(scrollToTop = true)
                    if (!tabs[idx].initialized) loadMoreCurrent()
                })
            }
            chipStrip.addView(pillView(sortLabel(), sort != SearchSort.DEFAULT) {
                CompactSortDialog.show(activity, sort) { picked ->
                    sort = picked
                    renderChips()
                    renderCurrent(scrollToTop = true)
                }
            })
        }

        // Inline search submit right inside this plugin
        queryInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = queryInput.text?.toString()?.trim().orEmpty()
                val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(queryInput.windowToken, 0)
                if (q.isNotEmpty() && repo != null) {
                    loadJob?.cancel()
                    currentTabIndex = 0
                    tabs[0].apply {
                        customQuery = q
                        items.clear()
                        page = 0
                        hasNext = true
                        isLoading = false
                        initialized = false
                    }
                    renderChips()
                    renderCurrent(scrollToTop = true)
                    loadMoreCurrent()
                }
                true
            } else false
        }

        sortBtn.setOnClickListener {
            CompactSortDialog.show(activity, sort) { picked ->
                sort = picked
                renderChips()
                renderCurrent(scrollToTop = true)
            }
        }

        colsBtn.setOnClickListener {
            val labels = (1..6).map { n ->
                activity.resources.getQuantityString(R.plurals.source_columns, n, n)
            }
            CompactSortDialog.showOptions(
                activity,
                activity.getString(R.string.source_columns_description, columns),
                labels,
                (columns - 1).coerceIn(0, 5)
            ) { idx ->
                columns = idx + 1
                PlusSettings.siteBrowserColumns = columns
                layoutManager.spanCount = columns
                adapter.notifyDataSetChanged()
                renderCurrent()
            }
        }

        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val last = layoutManager.findLastVisibleItemPosition()
                val total = displayedCards.size
                if (last >= 0 && total > 0) {
                    prepareAheadCovers(displayedCards, last + 1)
                    if (last >= total - (columns * 2).coerceAtLeast(6)) {
                        loadMoreCurrent()
                    }
                }
            }
        })

        dialog.setOnDismissListener {
            searchLiveData.removeObserver(searchObserver)
            scope.cancel()
        }

        renderChips()
        renderCurrent()
        if (displayedCards.size < 18 && tabs[0].hasNext) {
            loadMoreCurrent()
        }
        dialog.show()
    }
}
