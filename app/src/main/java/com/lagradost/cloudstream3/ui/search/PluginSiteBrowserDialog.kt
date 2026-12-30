package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.AutofitRecyclerView
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.fullScreenDialog
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.utils.Covers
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

/** Full-screen Aniyomi-style vertical browser for a single plugin:
 *  - Immediately shows ALL videos already found in Search (zero delay, live-synced with SearchViewModel)
 *  - Default 3 columns with top Columns + Sort buttons
 *  - Category tabs at top: Search + Popular / homepage categories from the plugin
 *  - Smooth preloading ahead when scrolling without ever killing pagination on concurrent lock */
object PluginSiteBrowserDialog {
    private data class TabState(
        val title: String,
        val mainPageIndex: Int? = null, // null = Search tab
        val items: MutableList<SearchResponse> = ArrayList(),
        var page: Int = 0,
        var hasNext: Boolean = true,
        var isLoading: Boolean = false,
        var initialized: Boolean = false,
    )

    fun open(
        activity: Activity,
        siteName: String,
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

        // Top bar
        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4.toPx, 6.toPx, 8.toPx, 6.toPx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val dialog = fullScreenDialog(activity, root)

        val backBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_baseline_arrow_back_24)
            setColorFilter(textColor)
            setPadding(8.toPx, 8.toPx, 8.toPx, 8.toPx)
            layoutParams = LinearLayout.LayoutParams(40.toPx, 40.toPx)
            setOnClickListener { dialog.dismissSafe(activity) }
        }
        topBar.addView(backBtn)

        SiteIcons.of(siteName)?.let { iconUrl ->
            val icon = ImageView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(20.toPx, 20.toPx).apply {
                    marginEnd = 6.toPx
                }
            }
            SiteIcons.show(icon, iconUrl)
            topBar.addView(icon)
        }

        val titleView = TextView(activity).apply {
            text = siteTitle(siteName)
            textSize = 16f
            setTextColor(textColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(titleView)

        val sortBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_baseline_sort_24)
            setColorFilter(textColor)
            contentDescription = activity.getString(R.string.search_sort)
            setPadding(8.toPx, 8.toPx, 8.toPx, 8.toPx)
            layoutParams = LinearLayout.LayoutParams(38.toPx, 38.toPx)
        }
        topBar.addView(sortBtn)

        val colsBtn = TextView(activity).apply {
            text = columns.toString()
            textSize = 13f
            setTextColor(textColor)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 6.toPx.toFloat()
                setColor(chipBg)
            }
            setPadding(9.toPx, 4.toPx, 9.toPx, 4.toPx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, 30.toPx
            ).apply { marginStart = 4.toPx }
        }
        topBar.addView(colsBtn)
        root.addView(topBar)

        // Category tabs strip (Search + homepage categories)
        val tabStrip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(8.toPx, 2.toPx, 8.toPx, 6.toPx)
        }
        val tabScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            isVisible = tabs.size > 1
            addView(tabStrip)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(tabScroll)

        val progress = ProgressBar(activity).apply {
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(28.toPx, 28.toPx).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = 8.toPx
            }
        }
        root.addView(progress)

        val recycler = AutofitRecyclerView(activity).apply {
            clipToPadding = false
            setPadding(4.toPx, 4.toPx, 4.toPx, 16.toPx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(recycler)

        val adapter = SearchAdapter(recycler) { callback ->
            SearchHelper.handleSearchClickCallback(callback)
        }
        recycler.adapter = adapter
        val layoutManager = GridLayoutManager(activity, columns)
        recycler.layoutManager = layoutManager
        recycler.spanCount = columns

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
            val width = recycler.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
            val size = adapter.coverSizeIn(width)
            for (i in fromIndex until minOf(cards.size, fromIndex + columns * 3)) {
                Covers.of(cards[i], size)?.let { Covers.prepare(activity, it) }
            }
        }

        fun renderCurrent(scrollToTop: Boolean = false) {
            val tab = tabs[currentTabIndex]
            val cards = computeFiltered(tab)
            displayedCards = cards
            adapter.isHorizontal = cards.isNotEmpty() && cards.all { it.type == TvType.NSFW }
            adapter.submitList(cards)
            // Never show a blocking spinner when cards are already available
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
                        // Note: if expanded == null because background loadWanted holds the lock,
                        // do NOT set tab.hasNext = false; searchObserver will deliver the new items!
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

        // Live-sync Search tab with SearchViewModel so background-loaded videos appear immediately
        val searchObserver = Observer<Map<String, ExpandableSearchList>> { map ->
            val updated = map[siteName] ?: return@Observer
            val searchTab = tabs[0]
            if (updated.list.size != searchTab.items.size || updated.hasNext != searchTab.hasNext) {
                searchTab.items.clear()
                searchTab.items.addAll(updated.list)
                searchTab.page = updated.currentPage
                searchTab.hasNext = updated.hasNext
                if (currentTabIndex == 0) renderCurrent()
            }
        }
        searchLiveData.observeForever(searchObserver)

        fun renderTabs() {
            tabStrip.removeAllViews()
            tabs.forEachIndexed { idx, tab ->
                val active = idx == currentTabIndex
                val tv = TextView(activity).apply {
                    text = tab.title
                    textSize = 12.5f
                    maxLines = 1
                    setTextColor(if (active) textColor else grayColor)
                    background = GradientDrawable().apply {
                        cornerRadius = 14.toPx.toFloat()
                        setColor(
                            if (active) ColorUtils.blendARGB(chipBg, accent, 0.2f)
                            else ColorUtils.setAlphaComponent(chipBg, 140)
                        )
                    }
                    setPadding(11.toPx, 5.toPx, 11.toPx, 5.toPx)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 6.toPx }
                    setOnClickListener {
                        if (currentTabIndex == idx) return@setOnClickListener
                        loadJob?.cancel()
                        currentTabIndex = idx
                        renderTabs()
                        renderCurrent(scrollToTop = true)
                        if (!tabs[idx].initialized) loadMoreCurrent()
                    }
                }
                tabStrip.addView(tv)
            }
        }

        sortBtn.setOnClickListener {
            CompactSortDialog.show(activity, sort) { picked ->
                sort = picked
                renderCurrent(scrollToTop = true)
            }
        }

        colsBtn.setOnClickListener { anchor ->
            PopupMenu(anchor.context, anchor).apply {
                for (n in 1..6) {
                    menu.add(0, n, n, activity.resources.getQuantityString(R.plurals.source_columns, n, n))
                }
                menu.setGroupCheckable(0, true, true)
                menu.findItem(columns)?.isChecked = true
                setOnMenuItemClickListener { item ->
                    columns = item.itemId
                    PlusSettings.siteBrowserColumns = columns
                    colsBtn.text = columns.toString()
                    layoutManager.spanCount = columns
                    recycler.spanCount = columns
                    renderCurrent()
                    true
                }
            }.show()
        }

        // Smooth preloading ahead when scrolling (uses cached displayedCards, zero per-pixel re-filtering)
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

        renderTabs()
        renderCurrent()
        // If search tab still has few cards and more pages exist, load next page silently in background
        if (displayedCards.size < 18 && tabs[0].hasNext) {
            loadMoreCurrent()
        }
        dialog.show()
    }
}
