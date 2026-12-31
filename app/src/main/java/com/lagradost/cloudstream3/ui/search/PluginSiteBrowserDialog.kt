package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.navigation.NavController
import androidx.navigation.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.AutofitRecyclerView
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.ui.result.PageAhead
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
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private val RESULT_DESTINATIONS = setOf(
    R.id.navigation_results_phone,
    R.id.navigation_results_tv,
    R.id.navigation_player,
)

/**
 * Full-screen plugin browser when tapping a plugin header in Search:
 * - Clean Aniyomi-style top bar with inline search, clear, compact PopupMenu for Columns & Sort
 * - Horizontal pill chips (Search + all api.mainPage categories + Sort pill)
 * - Uses real AutofitRecyclerView + SearchAdapter so EVERY card has duration, 3-dot menu,
 *   long-press GIF/clip preview, tap-to-open, and zero cover flicker
 * - Pauses preloading during active scroll (120fps) and resumes on SCROLL_STATE_IDLE
 */
object PluginSiteBrowserDialog {

    private class TabState(
        val title: String,
        val mainPageIndex: Int?,
        val items: MutableList<SearchResponse> = ArrayList(),
        var page: Int = 0,
        var hasNext: Boolean = true,
        var isLoading: Boolean = false,
        var initialized: Boolean = false,
        var customQuery: String? = null
    )

    /** Opens the full-screen Aniyomi-style plugin browser directly from Home on its category tabs */
    fun openForHome(
        activity: Activity,
        siteName: String,
        initialItems: List<SearchResponse> = emptyList(),
        initialCategoryName: String? = null,
        onDismiss: () -> Unit = {}
    ) {
        open(
            activity = activity,
            siteName = siteName,
            initialQuery = "",
            initialSearch = ExpandableSearchList(emptyList(), 0, false),
            initialFilters = SearchFilters(),
            searchLiveData = androidx.lifecycle.MutableLiveData(emptyMap()),
            expandSearch = { null },
            startOnCategory = true,
            initialCategoryItems = initialItems,
            initialCategoryName = initialCategoryName,
            returnDestinationId = R.id.navigation_home,
            onDismissCallback = onDismiss
        )
    }

    fun open(
        activity: Activity,
        siteName: String,
        initialQuery: String,
        initialSearch: ExpandableSearchList,
        initialFilters: SearchFilters,
        searchLiveData: LiveData<Map<String, ExpandableSearchList>>,
        startOnCategory: Boolean = false,
        initialCategoryItems: List<SearchResponse> = emptyList(),
        initialCategoryName: String? = null,
        returnDestinationId: Int = R.id.navigation_search,
        onDismissCallback: (() -> Unit)? = null,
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

        var currentTabIndex = if (startOnCategory && tabs.size > 1) {
            val matchedIdx = initialCategoryName?.let { wanted ->
                tabs.indexOfFirst { it.mainPageIndex != null && it.title.equals(wanted, ignoreCase = true) }
            } ?: -1
            if (matchedIdx > 0) matchedIdx else 1
        } else 0
        if (startOnCategory && currentTabIndex in tabs.indices && initialCategoryItems.isNotEmpty()) {
            tabs[currentTabIndex].apply {
                items.addAll(initialCategoryItems)
                page = 1
                hasNext = true
                initialized = true
            }
        }
        var columns = PlusSettings.siteBrowserColumns
        var sort = initialFilters.sort
        var minSeconds = initialFilters.minSeconds
        var maxSeconds = initialFilters.maxSeconds
        var displayedCards: List<SearchResponse> = emptyList()
        var isScrolling = false
        var pendingIdleCheck = false
        var hiddenForResult = false

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val dialog = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar).apply {
            setContentView(root)
            // Keep the phone status bar (clock, battery) visible above the plugin page
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
            window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window?.statusBarColor = android.graphics.Color.BLACK
            window?.decorView?.let { decor ->
                @Suppress("DEPRECATION")
                decor.systemUiVisibility = decor.systemUiVisibility and
                    android.view.View.SYSTEM_UI_FLAG_FULLSCREEN.inv() and
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN.inv()
            }
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.statusBars() or
                    androidx.core.view.WindowInsetsCompat.Type.navigationBars()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Restore dialog automatically when returning from an opened video card back to Search
        val navController: NavController? = try {
            activity.findNavController(R.id.nav_host_fragment)
        } catch (_: Throwable) {
            null
        }
        val navListener = NavController.OnDestinationChangedListener { _, destination, _ ->
            if (hiddenForResult && destination.id in RESULT_DESTINATIONS) {
                // The card is on screen now, so closing the plugin page never reveals Search/Home
                dialog.window?.decorView?.postDelayed({
                    if (hiddenForResult && dialog.isShowing &&
                        navController?.currentDestination?.id in RESULT_DESTINATIONS &&
                        !activity.isFinishing && !activity.isDestroyed
                    ) dialog.hide()
                }, 60L)
            } else if (hiddenForResult && destination.id == returnDestinationId) {
                hiddenForResult = false
                if (!activity.isFinishing && !activity.isDestroyed) {
                    dialog.show()
                }
            }
        }
        navController?.addOnDestinationChangedListener(navListener)

        // 1. Top App Bar (← | inline editable query | ✕ | Grid icon | Sort icon)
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
                val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(queryInput, InputMethodManager.SHOW_IMPLICIT)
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

        // No top loading bar: categories preload in background and switch cleanly without flicker

        // 3. Main Grid: real AutofitRecyclerView + SearchAdapter (duration, 3 dots, long-press GIF preview, tap-to-open, zero flicker)
        val recycler = AutofitRecyclerView(activity).apply {
            setRecycledViewPool(SearchAdapter.sharedPool)
            clipToPadding = false
            setPadding(4.toPx, 2.toPx, 4.toPx, 12.toPx)
            itemAnimator = null
            setItemViewCacheSize(20)
            spanCount = columns
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val swipeArea = CategorySwipeLayout(activity)
        recycler.layoutParams = android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        recycler.folderPaging = tabs.size > 2
        swipeArea.addView(recycler)
        root.addView(swipeArea, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val adapter = SearchAdapter(recycler) { callback ->
            if (callback.action == SEARCH_ACTION_LOAD) {
                // Keep the plugin page on top until the card is shown (no Search/Home flash)
                hiddenForResult = true
            }
            SearchHelper.handleSearchClickCallback(callback, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.PLUGIN)
            if (callback.action == SEARCH_ACTION_LOAD) {
                // Safety net if the destination change is not reported
                root.postDelayed({
                    if (hiddenForResult && dialog.isShowing &&
                        navController?.currentDestination?.id in RESULT_DESTINATIONS &&
                        !activity.isFinishing && !activity.isDestroyed
                    ) dialog.hide()
                }, 700L)
            }
        }
        adapter.instantCover = true
        recycler.adapter = adapter

        fun applyFilterAndSort(raw: List<SearchResponse>): List<SearchResponse> {
            val activeFilters = initialFilters.copy(
                sort = sort,
                minSeconds = minSeconds,
                maxSeconds = maxSeconds
            )
            return SearchFilterEngine.apply(raw, activeFilters)
        }

        // Every cover of the current tab is loaded ahead, top to bottom, a few at a time, with the
        // same size the grid cards use, so scrolling down never shows black cards
        var preloadJob: Job? = null
        var preloadTab = -1
        var preloadSize: Pair<Int, Int>? = null
        var waitingForLayout = false
        val preloaded = HashSet<String>()

        /** Size the grid really binds with; before the first layout the estimate can differ and Coil would miss */
        fun boundCoverSize(): Pair<Int, Int> {
            if (recycler.measuredWidth > 0) return adapter.coverSize
            val width = (activity.resources.displayMetrics.widthPixels - 8.toPx).coerceAtLeast(1)
            return SearchAdapter.coverSizeIn(width, columns.coerceAtLeast(1), false)
        }

        fun preloadAllCovers(cards: List<SearchResponse>, fromIndex: Int = 0) {
            val coverSize = boundCoverSize()
            if (coverSize.first <= 0 || coverSize.second <= 0) return
            if (recycler.measuredWidth <= 0) {
                // Preload again with the exact laid-out size, so every key matches the cards
                if (!waitingForLayout) {
                    waitingForLayout = true
                    recycler.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, orr: Int, ob: Int
                        ) {
                            if (recycler.measuredWidth <= 0) return
                            recycler.removeOnLayoutChangeListener(this)
                            waitingForLayout = false
                            if (!scope.coroutineContext[Job]!!.isCancelled) preloadAllCovers(displayedCards, 0)
                        }
                    })
                }
            }
            if (preloadTab != currentTabIndex || preloadSize != coverSize) {
                preloadJob?.cancel()
                preloaded.clear()
                preloadTab = currentTabIndex
                preloadSize = coverSize
            }
            val covers = cards.drop(fromIndex.coerceAtLeast(0)).mapNotNull { Covers.of(it, coverSize) }
                .filter { preloaded.add(it.key) }
            if (covers.isEmpty()) return
            val previous = preloadJob
            preloadJob = scope.launch {
                // The preload of the tab before may have been cancelled, this one still goes on
                previous?.let {
                    try {
                        it.join()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        if (!it.isCancelled) throw e
                    }
                }
                val gate = kotlinx.coroutines.sync.Semaphore(10)
                kotlinx.coroutines.coroutineScope {
                    for (cover in covers) launch(Dispatchers.IO) {
                        gate.withPermit { Covers.prepareAll(activity, listOf(cover), 15_000) }
                    }
                }
            }
        }

        fun prepareAheadCovers(cards: List<SearchResponse>, fromIndex: Int) {
            preloadAllCovers(cards, fromIndex)
        }

        fun renderCurrent(scrollToTop: Boolean = false) {
            val tab = tabs[currentTabIndex]
            val cards = applyFilterAndSort(tab.items)
            displayedCards = cards
            adapter.submitList(cards)
            if (scrollToTop) recycler.scrollToPosition(0)
            prepareAheadCovers(cards, 0)
        }

        // Live-sync Search tab with SearchViewModel background pagination
        val searchObserver = Observer<Map<String, ExpandableSearchList>> { map ->
            val latest = map[siteName] ?: return@Observer
            val searchTab = tabs[0]
            if (searchTab.customQuery != null) return@Observer
            if (latest.list.size > searchTab.items.size) {
                val existingUrls = searchTab.items.mapTo(HashSet()) { it.url }
                for (item in latest.list) {
                    if (existingUrls.add(item.url)) searchTab.items.add(item)
                }
                searchTab.page = maxOf(searchTab.page, latest.currentPage)
                searchTab.hasNext = latest.hasNext
                if (currentTabIndex == 0) renderCurrent()
            }
        }
        searchLiveData.observeForever(searchObserver)

        fun loadMoreCurrent() {
            val tab = tabs[currentTabIndex]
            if (tab.isLoading || !tab.hasNext) return
            tab.isLoading = true

            loadJob = scope.launch {
                try {
                    if (tab.mainPageIndex == null) {
                        val custom = tab.customQuery
                        if (custom != null && repo != null) {
                            val nextPage = tab.page + 1
                            val res = withContext(Dispatchers.IO) {
                                repo.search(custom, nextPage)
                            }
                            if (res is Resource.Success) {
                                val existing = tab.items.mapTo(HashSet()) { it.url }
                                for (item in res.value.items) {
                                    if (existing.add(item.url)) tab.items.add(item)
                                }
                                tab.page = nextPage
                                tab.hasNext = res.value.hasNext && res.value.items.isNotEmpty()
                            } else {
                                tab.hasNext = false
                            }
                        } else {
                            val before = tab.items.size
                            val expanded = withContext(Dispatchers.IO) { expandSearch(siteName) }
                            val latestFromVm = searchLiveData.value?.get(siteName)
                            val candidateList = expanded?.list?.list ?: latestFromVm?.list
                            if (candidateList != null) {
                                val existing = tab.items.mapTo(HashSet()) { it.url }
                                for (item in candidateList) {
                                    if (existing.add(item.url)) tab.items.add(item)
                                }
                            }
                            if (expanded != null) {
                                tab.page = expanded.currentPage
                                tab.hasNext = expanded.hasNext && tab.items.size > before
                            } else if (latestFromVm != null) {
                                tab.page = maxOf(tab.page, latestFromVm.currentPage)
                                tab.hasNext = latestFromVm.hasNext
                            }
                        }
                    } else if (repo != null) {
                        val nextPage = tab.page + 1
                        val res = withContext(Dispatchers.IO) {
                            repo.getMainPage(nextPage, tab.mainPageIndex)
                        }
                        if (res is Resource.Success) {
                            val pages = res.value.filterNotNull()
                            val newItems = pages.flatMap { it.items }.flatMap { it.list }
                            val existing = tab.items.mapTo(HashSet()) { it.url }
                            var added = 0
                            for (item in newItems) {
                                if (existing.add(item.url)) {
                                    tab.items.add(item)
                                    added++
                                }
                            }
                            tab.page = nextPage
                            tab.hasNext = added > 0 && pages.any { it.hasNext }
                        } else {
                            tab.hasNext = false
                        }
                    } else {
                        tab.hasNext = false
                    }
                    tab.initialized = true
                } finally {
                    tab.isLoading = false
                    renderCurrent()
                }
            }
        }

        fun pillView(label: String, selected: Boolean, onClick: () -> Unit): TextView =
            TextView(activity).apply {
                text = label
                textSize = 12.5f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) textColor else grayColor)
                setPadding(12.toPx, 5.toPx, 12.toPx, 5.toPx)
                background = GradientDrawable().apply {
                    cornerRadius = 14.toPx.toFloat()
                    if (selected) {
                        setColor(ColorUtils.setAlphaComponent(accent, 52))
                        setStroke(1.toPx, ColorUtils.setAlphaComponent(accent, 150))
                    } else {
                        setColor(ColorUtils.setAlphaComponent(chipBg, 140))
                        setStroke(1.toPx, outlineColor)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 6.toPx }
                setOnClickListener { onClick() }
            }

        fun sortLabel(): String = when (sort) {
            SearchSort.LONGEST -> activity.getString(R.string.search_sort_length) + " ↓"
            SearchSort.SHORTEST -> activity.getString(R.string.search_sort_length) + " ↑"
            SearchSort.DEFAULT -> activity.getString(R.string.search_sort)
            else -> activity.getString(sort.label)
        }

        // Compact anchored popup for Sort: Default + single Length with toggleable arrow + other sorts
        fun showSortMenu(anchor: View, onPicked: () -> Unit) {
            CompactSortDialog.show(activity, sort, anchor) { picked ->
                sort = picked
                onPicked()
            }
        }

        // Compact anchored popup for Columns (1..6)
        fun showColumnsMenu(anchor: View) {
            val labels = (1..6).map { n ->
                activity.resources.getQuantityString(R.plurals.source_columns, n, n)
            }
            CompactSortDialog.showOptions(
                activity,
                activity.getString(R.string.source_columns_description, columns),
                labels,
                (columns - 1).coerceIn(0, 5),
                anchor
            ) { idx ->
                val n = (idx + 1).coerceIn(1, 6)
                columns = n
                PlusSettings.siteBrowserColumns = n
                recycler.spanCount = n
                recycler.requestLayout()
                renderCurrent()
            }
        }

        var renderedChipIndex = -1

        var refreshChips: () -> Unit = {}

        fun selectTab(idx: Int) {
            if (idx !in tabs.indices || currentTabIndex == idx) return
            currentTabIndex = idx
            recycler.stopScroll()
            recycler.animate().cancel()
            recycler.translationX = 0f
            recycler.alpha = 1f
            refreshChips()
            renderCurrent(scrollToTop = true)
            if (!tabs[idx].initialized && !tabs[idx].isLoading) loadMoreCurrent()
        }

        fun renderChips() {
            chipStrip.removeAllViews()
            tabs.forEachIndexed { idx, tab ->
                chipStrip.addView(pillView(tab.title, idx == currentTabIndex) {
                    selectTab(idx)
                })
            }
            lateinit var sortPill: TextView
            sortPill = pillView(sortLabel(), sort != SearchSort.DEFAULT) {
                showSortMenu(sortPill) {
                    renderChips()
                    renderCurrent(scrollToTop = true)
                }
            }
            chipStrip.addView(sortPill)

            val hasLength = minSeconds != null || maxSeconds != null
            val lengthLabel = if (hasLength) {
                SearchFilterSheets.lengthName(activity, minSeconds, maxSeconds)
            } else {
                activity.getString(R.string.search_length)
            }
            lateinit var lengthPill: TextView
            lengthPill = pillView(lengthLabel, hasLength) {
                SearchFilterSheets.pickLength(activity, minSeconds, maxSeconds, lengthPill) { min, max ->
                    minSeconds = min
                    maxSeconds = max
                    renderChips()
                    renderCurrent(scrollToTop = true)
                }
            }
            chipStrip.addView(lengthPill)

            val selectedIndex = currentTabIndex
            if (renderedChipIndex != selectedIndex) {
                val animate = renderedChipIndex != -1
                renderedChipIndex = selectedIndex
                fun revealSelected() {
                    if (selectedIndex != currentTabIndex) return
                    val chip = chipStrip.getChildAt(selectedIndex) ?: return
                    if (chipScroll.width <= 0) return
                    val maxScroll = maxOf(0, chipStrip.width - chipScroll.width)
                    val x = (chip.left - (chipScroll.width - chip.width) / 2).coerceIn(0, maxScroll)
                    if (animate) chipScroll.smoothScrollTo(x, 0) else chipScroll.scrollTo(x, 0)
                }
                if (chipScroll.width > 0 && chipScroll.isLaidOut) {
                    chipStrip.viewTreeObserver.addOnPreDrawListener(
                        object : android.view.ViewTreeObserver.OnPreDrawListener {
                            override fun onPreDraw(): Boolean {
                                if (chipStrip.viewTreeObserver.isAlive)
                                    chipStrip.viewTreeObserver.removeOnPreDrawListener(this)
                                revealSelected()
                                return true
                            }
                        }
                    )
                    chipStrip.requestLayout()
                } else {
                    chipScroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            v: View, l: Int, t: Int, r: Int, b: Int,
                            oldL: Int, oldT: Int, oldR: Int, oldB: Int
                        ) {
                            if (v.width <= 0) return
                            v.removeOnLayoutChangeListener(this)
                            revealSelected()
                        }
                    })
                }
            }
        }

        fun adjacentCategory(step: Int): Int? {
            if (tabs.size <= 1) return null
            // Index 0 is Search; gestures move between the site's category tabs.
            val target = if (currentTabIndex == 0) {
                if (step > 0) 1 else -1
            } else currentTabIndex + step
            return target.takeIf { it in 1 until tabs.size }
        }

        if (tabs.size > 1) {
            swipeArea.canMove = { step -> adjacentCategory(step) != null }
            swipeArea.onMove = { step, direction ->
                val target = adjacentCategory(step)
                if (target != null) {
                    selectTab(target)
                    recycler.translationX = -direction * recycler.width * 0.22f
                    recycler.alpha = 0.75f
                    recycler.animate().translationX(0f).alpha(1f)
                        .setDuration(180L)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .start()
                }
            }
        }

        refreshChips = { renderChips() }

        fun submitInlineSearch() {
            val q = queryInput.text?.toString()?.trim().orEmpty()
            val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(queryInput.windowToken, 0)
            queryInput.clearFocus()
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
        }

        // Inline search submit directly inside this plugin (Search, Done, or hardware Enter)
        queryInput.setOnEditorActionListener { _, actionId, event ->
            val isEnter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || isEnter) {
                submitInlineSearch()
                true
            } else false
        }

        sortBtn.setOnClickListener {
            showSortMenu(sortBtn) {
                renderChips()
                renderCurrent(scrollToTop = true)
            }
        }

        colsBtn.setOnClickListener {
            showColumnsMenu(colsBtn)
        }

        fun checkIdlePreload() {
            val lm = recycler.layoutManager as? GridLayoutManager ?: return
            val last = lm.findLastVisibleItemPosition()
            val total = displayedCards.size
            if (last >= 0 && total > 0) {
                prepareAheadCovers(displayedCards, last + 1)
                if (last >= total - (columns * 2).coerceAtLeast(6)) {
                    loadMoreCurrent()
                }
            }
        }

        // Smooth 120fps scrolling: pause cover/page preloading while dragging or flinging, resume on IDLE
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                isScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                PageAhead.isPaused = isScrolling
                if (!isScrolling && pendingIdleCheck) {
                    pendingIdleCheck = false
                    checkIdlePreload()
                }
            }

            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                if (isScrolling) {
                    pendingIdleCheck = true
                    return
                }
                checkIdlePreload()
            }
        })

        dialog.setOnDismissListener {
            preloadJob?.cancel()
            PageAhead.isPaused = false
            hiddenForResult = false
            navController?.removeOnDestinationChangedListener(navListener)
            searchLiveData.removeObserver(searchObserver)
            scope.cancel()
            onDismissCallback?.invoke()
        }

        // Background-preload other category pills (first ~12 videos + their covers) so tapping a pill is instant
        fun preloadOtherCategories() {
            val r = repo ?: return
            val otherIndices = tabs.indices.filter { it != currentTabIndex && tabs[it].mainPageIndex != null && !tabs[it].initialized }
            if (otherIndices.isEmpty()) return
            val gate = kotlinx.coroutines.sync.Semaphore(2)
            for (tabIdx in otherIndices) {
                scope.launch {
                    gate.acquire()
                    try {
                        val tab = tabs[tabIdx]
                        val mpIdx = tab.mainPageIndex ?: return@launch
                        if (tab.initialized || tab.isLoading) return@launch
                        tab.isLoading = true
                        val res = withContext(Dispatchers.IO) { r.getMainPage(1, mpIdx) }
                        if (res is Resource.Success) {
                            val pages = res.value.filterNotNull()
                            val newItems = pages.flatMap { it.items }.flatMap { it.list }
                            val existing = tab.items.mapTo(HashSet()) { it.url }
                            var added = 0
                            for (item in newItems) {
                                if (existing.add(item.url)) {
                                    tab.items.add(item)
                                    added++
                                }
                            }
                            tab.page = 1
                            tab.hasNext = added > 0 && pages.any { it.hasNext }
                            val coverSize = adapter.coverSize
                            if (coverSize.first > 0 && coverSize.second > 0) {
                                for (card in tab.items.take(12)) {
                                    Covers.of(card, coverSize)?.let { Covers.prepare(activity, it) }
                                }
                            }
                        } else {
                            tab.hasNext = false
                        }
                        tab.initialized = true
                    } finally {
                        tabs[tabIdx].isLoading = false
                        if (currentTabIndex == tabIdx) renderCurrent()
                        gate.release()
                    }
                }
            }
        }

        renderChips()
        renderCurrent()
        if (!tabs[currentTabIndex].initialized || (displayedCards.size < 18 && tabs[currentTabIndex].hasNext)) {
            loadMoreCurrent()
        }
        dialog.show()
        preloadOtherCategories()
    }
}

/** Horizontal category paging around the vertical grid. Vertical drags remain with the RecyclerView. */
private class CategorySwipeLayout(context: android.content.Context) : android.widget.FrameLayout(context) {
    var canMove: ((Int) -> Boolean)? = null
    var onMove: ((step: Int, direction: Float) -> Unit)? = null

    private val config = android.view.ViewConfiguration.get(context)
    private val slop = config.scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var downTime = 0L
    private var tracking = false
    private var dragging = false
    private var velocity: android.view.VelocityTracker? = null

    private val rtl get() = layoutDirection == View.LAYOUT_DIRECTION_RTL

    private fun stepFor(dx: Float): Int {
        val left = dx < 0f
        return if (left != rtl) 1 else -1
    }

    private val content: View? get() = getChildAt(0)

    private fun resetTracking() {
        tracking = false
        dragging = false
        velocity?.recycle()
        velocity = null
    }

    private fun begin(e: android.view.MotionEvent) {
        resetTracking()
        if (onMove == null) return
        startX = e.rawX
        startY = e.rawY
        downTime = e.eventTime
        tracking = true
        velocity = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
        content?.let {
            it.animate().cancel()
            it.translationX = 0f
            it.alpha = 1f
        }
    }

    private fun decide(e: android.view.MotionEvent): Boolean {
        if (!tracking || dragging) return dragging
        if (e.pointerCount > 1) {
            tracking = false
            return false
        }
        val dx = e.rawX - startX
        val dy = e.rawY - startY
        val ax = kotlin.math.abs(dx)
        val ay = kotlin.math.abs(dy)
        if (ay > slop && ay >= ax) {
            tracking = false
        } else if (ax > slop * 1.5f && ax > ay * 1.35f) {
            // Holding a card opens its GIF preview; don't turn that long press into a page change.
            if (e.eventTime - downTime >= android.view.ViewConfiguration.getLongPressTimeout()) {
                tracking = false
                return false
            }
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            (content as? RecyclerView)?.stopScroll()
        }
        return dragging
    }

    private fun springBack() {
        content?.animate()?.translationX(0f)?.alpha(1f)?.setDuration(150L)?.start()
    }

    override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> begin(e)
            android.view.MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                return decide(e)
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                if (dragging) springBack()
                tracking = false
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> resetTracking()
        }
        return false
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (onMove == null) return super.onTouchEvent(e)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                begin(e)
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                if (decide(e)) {
                    val dx = e.rawX - startX
                    val allowed = canMove?.invoke(stepFor(dx)) == true
                    content?.translationX = dx * (if (allowed) 0.45f else 0.12f)
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (dragging && tracking) {
                    velocity?.addMovement(e)
                    velocity?.computeCurrentVelocity(1000)
                    val dx = e.rawX - startX
                    val vx = velocity?.xVelocity ?: 0f
                    val density = resources.displayMetrics.density
                    val distance = maxOf(56f * density, width * 0.16f)
                    val fling = kotlin.math.abs(dx) > 24f * density &&
                        kotlin.math.abs(vx) > 700f * density && (vx < 0f) == (dx < 0f)
                    val step = stepFor(dx)
                    if ((kotlin.math.abs(dx) >= distance || fling) && canMove?.invoke(step) == true) {
                        onMove?.invoke(step, if (dx < 0f) -1f else 1f)
                    } else springBack()
                } else if (dragging) {
                    springBack()
                }
                resetTracking()
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                if (dragging) springBack()
                resetTracking()
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                if (dragging) springBack()
                tracking = false
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        content?.animate()?.cancel()
        content?.translationX = 0f
        content?.alpha = 1f
        resetTracking()
        super.onDetachedFromWindow()
    }
}
