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
import androidx.viewpager2.widget.ViewPager2
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.AutofitRecyclerView
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.ui.result.PageAhead
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.abs

private val RESULT_DESTINATIONS = setOf(
    R.id.navigation_results_phone,
    R.id.navigation_results_tv,
    R.id.navigation_player,
)

/**
 * Full-screen plugin browser when tapping a plugin header in Search or Home:
 * - Clean Aniyomi-style top bar with inline search, clear, compact PopupMenu for Columns & Sort
 * - Horizontal pill chips (Search at index 0 + all api.mainPage categories + Sort & Length pills)
 * - Real ViewPager2 with per-tab AutofitRecyclerView + SearchAdapter sharing SearchAdapter.sharedPool,
 *   giving uninterrupted 1:1 horizontal swiping across all tabs (including swiping right back to the
 *   preserved Search results at index 0 with scroll position intact)
 * - Immediate HiddenVideos ("Don't show") filtering and live removal
 */
object PluginSiteBrowserDialog {

    internal const val MIN_VISIBLE_VIDEOS = 12
    internal const val BATCH_COVER_PRELOAD_TIMEOUT_MS = 1_800L

    internal fun orderedMainPages(
        siteName: String,
        api: MainAPI,
    ): List<Pair<Int, com.lagradost.cloudstream3.MainPageData>> {
        val indexed = api.mainPage.mapIndexed { idx, mp -> idx to mp }
        if (indexed.size <= 1) return indexed
        return com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.rankItemsByTagScore(indexed) { (_, mp) ->
            com.lagradost.cloudstream3.ui.shorts.ShortsShared.tagScoreFor(siteName, mp.name, emptyList())
        }
    }

    internal fun defaultCategoryFor(
        siteName: String,
        api: MainAPI,
    ): Pair<Int, com.lagradost.cloudstream3.MainPageData>? = orderedMainPages(siteName, api).firstOrNull()

    /** Decodes every cover of a batch (up to 12) in parallel, each with its own short timeout. */
    internal suspend fun preloadCoversInParallel(
        context: android.content.Context,
        covers: List<Covers.Cover>,
        timeoutMs: Long = BATCH_COVER_PRELOAD_TIMEOUT_MS,
    ) = kotlinx.coroutines.coroutineScope {
        covers.distinctBy { it.key }.map { cover ->
            async(Dispatchers.IO) {
                kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { Covers.prepareAll(context, listOf(cover), timeoutMs) }
            }
        }.awaitAll()
        Unit
    }

    internal fun filterCards(raw: List<SearchResponse>, filters: SearchFilters): List<SearchResponse> {
        return SearchFilterEngine.apply(HiddenVideos.filter(raw), filters)
    }

    internal fun swipeTargetTab(currentIndex: Int, step: Int, tabCount: Int): Int? {
        if (tabCount <= 1 || step == 0) return null
        val target = currentIndex + step
        return target.takeIf { it in 0 until tabCount }
    }

    private class TabState(
        val title: String,
        val mainPageIndex: Int?,
        val items: MutableList<SearchResponse> = ArrayList(),
        var page: Int = 0,
        var hasNext: Boolean = true,
        var isLoading: Boolean = false,
        var initialized: Boolean = false,
        var userScrolled: Boolean = false,
        var customQuery: String? = null,
        var loadJob: Job? = null,
        var displayedCards: List<SearchResponse> = emptyList(),
    )

    private class PageViewHolder(
        val recycler: AutofitRecyclerView,
        val adapter: SearchAdapter,
    ) : RecyclerView.ViewHolder(recycler) {
        var boundTabIndex: Int = -1
        var isScrolling: Boolean = false
        var pendingIdleCheck: Boolean = false
    }

    /** Opens the full-screen Aniyomi-style plugin browser directly from Home on its category tabs */
    fun openForHome(
        activity: Activity,
        siteName: String,
        initialItems: List<SearchResponse> = emptyList(),
        initialCategoryName: String? = null,
        returnDestinationId: Int = R.id.navigation_home,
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
            returnDestinationId = returnDestinationId,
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

        val textColor = activity.colorFromAttribute(R.attr.textColor)
        val grayColor = activity.colorFromAttribute(R.attr.grayTextColor)
        val bgColor = activity.colorFromAttribute(R.attr.primaryBlackBackground)
        val chipBg = activity.colorFromAttribute(R.attr.primaryGrayBackground)
        val accent = activity.colorFromAttribute(R.attr.colorPrimary)
        val outlineColor = ColorUtils.setAlphaComponent(grayColor, 95)

        fun searchTab() = TabState(
            title = activity.getString(R.string.site_browser_search_tab),
            mainPageIndex = null,
            items = initialSearch.list.toMutableList(),
            page = initialSearch.currentPage,
            hasNext = initialSearch.hasNext,
            initialized = true
        )

        val orderedPages = api?.let { orderedMainPages(siteName, it) }.orEmpty()
        // Opened without a search word (a site tile on an empty Search, or Home): there is no Search
        // page, so swiping left onto an empty page is impossible. It is added once a word is searched.
        var hasSearchTab = initialQuery.isNotBlank() || orderedPages.isEmpty()
        val tabs = ArrayList<TabState>().apply {
            if (hasSearchTab) add(searchTab())
            for ((mpIdx, mp) in orderedPages) {
                add(TabState(title = mp.name, mainPageIndex = mpIdx))
            }
        }

        val firstCategoryIndex = if (hasSearchTab) 1 else 0
        var currentTabIndex = if (startOnCategory && tabs.size > firstCategoryIndex) {
            val matchedIdx = initialCategoryName?.let { wanted ->
                tabs.indexOfFirst { it.mainPageIndex != null && it.title.equals(wanted, ignoreCase = true) }
            } ?: -1
            if (matchedIdx >= firstCategoryIndex) matchedIdx else firstCategoryIndex
        } else 0
        var seededFromCacheTab: Int? = null
        if (startOnCategory && currentTabIndex in tabs.indices) {
            if (initialCategoryItems.isNotEmpty()) {
                tabs[currentTabIndex].apply {
                    items.addAll(initialCategoryItems)
                    page = 1
                    hasNext = true
                    initialized = true
                }
            } else {
                val activeMpIdx = tabs[currentTabIndex].mainPageIndex
                val activeCatKey = activeMpIdx?.let { api?.mainPage?.getOrNull(it)?.data }
                val cached = SitePreviewCache.preferredCached(
                    SitePreviewCache.getFreshForCategory(siteName, activeCatKey),
                    SitePreviewCache.getDiskSnapshot(activity, siteName, activeCatKey),
                ) { list ->
                    filterCards(list, initialFilters.withDefaultsOf(PluginSearchSettings[siteName])).size
                }
                if (cached != null && cached.items.isNotEmpty()) {
                    tabs[currentTabIndex].apply {
                        items.addAll(cached.items)
                        page = cached.lastPage.coerceAtLeast(1)
                        hasNext = cached.hasNext || cached.fromDisk
                        initialized = true
                    }
                    seededFromCacheTab = currentTabIndex
                }
            }
        }
        var columns = PlusSettings.siteBrowserColumns
        var sort = initialFilters.sort
        var minSeconds = initialFilters.minSeconds
        var maxSeconds = initialFilters.maxSeconds
        var isPagerDragging = false
        var pendingSettledTab: Int? = null
        var hiddenForResult = false

        val activeHolders = LinkedHashMap<Int, PageViewHolder>()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val keepBottomBar = SiteBrowserBottomBar.keepsBottomBar(
            returnDestinationId,
            com.lagradost.cloudstream3.ui.settings.Globals.isLayout(com.lagradost.cloudstream3.ui.settings.Globals.PHONE) &&
                activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT,
        )
        var hiddenForTab = false
        val hiddenForTabFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
        suspend fun awaitReturnFromOtherTab() {
            if (hiddenForTab) hiddenForTabFlow.first { !it }
        }
        var bottomBarListenerAdded = false
        var knownDialogTop: Int? = null
        var skippedBarFrames = 0

        @Suppress("DEPRECATION")
        fun matchSystemNavigationBar(window: android.view.Window) {
            window.navigationBarColor = activity.window.navigationBarColor
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                window.navigationBarDividerColor = activity.window.navigationBarDividerColor
            }
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                window.isNavigationBarContrastEnforced = activity.window.isNavigationBarContrastEnforced
            }
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                val light = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                val decor = window.decorView
                val desired = (decor.systemUiVisibility and light.inv()) or
                    (activity.window.decorView.systemUiVisibility and light)
                if (decor.systemUiVisibility != desired) decor.systemUiVisibility = desired
            }
        }

        fun fitAboveBottomBar(dialog: android.app.Dialog) {
            if (!keepBottomBar) return
            val window = dialog.window ?: return
            val bar = activity.findViewById<View>(R.id.nav_view) ?: return
            val decor = window.decorView
            if (!bottomBarListenerAdded) {
                window.setGravity(Gravity.TOP or Gravity.FILL_HORIZONTAL)
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
                dialog.setCanceledOnTouchOutside(false)
                window.setDimAmount(0f)
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                window.setWindowAnimations(0)
                matchSystemNavigationBar(window)
            }

            val barAt = IntArray(2)
            val decorAt = IntArray(2)
            val activityAt = IntArray(2)
            val applySize: (Boolean) -> Boolean = { beforeDraw ->
                if (bar.visibility != View.VISIBLE || bar.height <= 0) {
                    false
                } else {
                    bar.getLocationOnScreen(barAt)
                    val full = activity.window.decorView.height
                    if (full <= 0) {
                        false
                    } else {
                        val top: Int
                        if (beforeDraw || (decor.isAttachedToWindow && decor.isLaidOut && decor.height > 0)) {
                            top = decorAt.also { decor.getLocationOnScreen(it) }[1]
                            knownDialogTop = top
                        } else if (knownDialogTop != null) {
                            top = knownDialogTop!!
                        } else {
                            activity.window.decorView.getLocationOnScreen(activityAt)
                            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
                            val statusTop = insets?.getInsets(
                                androidx.core.view.WindowInsetsCompat.Type.statusBars() or
                                    androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                            )?.top ?: 0
                            // Android 15+ enforces edge-to-edge; older dialog windows start below the status bar.
                            top = activityAt[1] + if (
                                android.os.Build.VERSION.SDK_INT >= 35 && activity.applicationInfo.targetSdkVersion >= 35
                            ) 0 else statusTop
                        }
                        val height = SiteBrowserBottomBar.windowHeight(top, barAt[1], full)
                        val changed = window.attributes.height != height
                        if (changed) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height)
                        changed || (beforeDraw && decor.height > 0 && top + decor.height > barAt[1])
                    }
                }
            }

            applySize(false)
            if (!bottomBarListenerAdded) {
                bottomBarListenerAdded = true
                decor.viewTreeObserver.addOnPreDrawListener {
                    if (!dialog.isShowing || decor.height <= 0) {
                        true
                    } else {
                        val needsResize = applySize(true)
                        if (needsResize && skippedBarFrames < 3) {
                            skippedBarFrames++
                            decor.invalidate()
                            false
                        } else {
                            if (!needsResize) skippedBarFrames = 0
                            true
                        }
                    }
                }
            }
        }

        val dialog: android.app.Dialog = object : android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar) {
            override fun show() {
                if (!isShowing || window?.decorView?.visibility != View.VISIBLE) {
                    skippedBarFrames = 0
                    fitAboveBottomBar(this)
                }
                super.show()
            }
        }.apply {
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
            // Above the visible bottom tab bar there is no system gesture inset to pad for
            val bottomPad = if (keepBottomBar) 0 else bars.bottom
            v.setPadding(bars.left, bars.top, bars.right, bottomPad)
            insets
        }

        // Restore dialog automatically when returning from an opened video card back to Search/Home
        val navController: NavController? = try {
            activity.findNavController(R.id.nav_host_fragment)
        } catch (_: Throwable) {
            null
        }
        var dialogWaitingForPlayer = false
        var blockedDialogTouch = false
        val releaseDialogForPlayer: () -> Unit = {
            if (dialogWaitingForPlayer) {
                dialogWaitingForPlayer = false
                if (hiddenForResult && dialog.isShowing &&
                    navController?.currentDestination?.id in RESULT_DESTINATIONS &&
                    !activity.isFinishing && !activity.isDestroyed
                ) dialog.hide()
            }
            if (blockedDialogTouch) {
                dialog.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                blockedDialogTouch = false
            }
        }
        val navListener = NavController.OnDestinationChangedListener { _, destination, _ ->
            if (keepBottomBar) {
                when (
                    SiteBrowserBottomBar.onDestination(
                        destination.id,
                        returnDestinationId,
                        hiddenForResult,
                        hiddenForTab,
                        destination.id in RESULT_DESTINATIONS,
                    )
                ) {
                    SiteBrowserBottomBar.TabAction.HIDE_FOR_TAB -> {
                        hiddenForTab = true
                        hiddenForTabFlow.value = true
                        if (dialog.isShowing) dialog.hide()
                    }
                    SiteBrowserBottomBar.TabAction.SHOW_AFTER_TAB -> {
                        hiddenForTab = false
                        hiddenForTabFlow.value = false
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            dialog.show()
                            fitAboveBottomBar(dialog)
                            com.lagradost.cloudstream3.ui.ScreenPicture.registerDialog(dialog)
                        }
                    }
                    SiteBrowserBottomBar.TabAction.NONE -> Unit
                }
            }
            if (hiddenForResult && destination.id in RESULT_DESTINATIONS) {
                // The card is on screen now, so closing the plugin page never reveals Search/Home
                if (destination.id == R.id.navigation_player &&
                    com.lagradost.cloudstream3.ui.ScreenPicture.isHoldingPlayer
                ) {
                    if (!dialogWaitingForPlayer) {
                        dialogWaitingForPlayer = true
                        dialog.window?.let { window ->
                            val flag = android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            if ((window.attributes.flags and flag) == 0) {
                                window.addFlags(flag)
                                blockedDialogTouch = true
                            }
                        }
                        com.lagradost.cloudstream3.ui.ScreenPicture.addRemovalListener(releaseDialogForPlayer)
                    }
                } else dialog.window?.decorView?.postDelayed({
                    if (hiddenForResult && dialog.isShowing &&
                        navController?.currentDestination?.id in RESULT_DESTINATIONS &&
                        !com.lagradost.cloudstream3.ui.ScreenPicture.isHoldingPlayer &&
                        !activity.isFinishing && !activity.isDestroyed
                    ) dialog.hide()
                }, 60L)
            } else if (hiddenForResult && destination.id == returnDestinationId) {
                hiddenForResult = false
                com.lagradost.cloudstream3.ui.ScreenPicture.removeRemovalListener(releaseDialogForPlayer)
                dialogWaitingForPlayer = false
                if (blockedDialogTouch) {
                    dialog.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                    blockedDialogTouch = false
                }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    dialog.show()
                    fitAboveBottomBar(dialog)
                    com.lagradost.cloudstream3.ui.ScreenPicture.registerDialog(dialog)
                }
            }
        }
        navController?.addOnDestinationChangedListener(navListener)

        // 1. Top App Bar (<- | inline editable query | X | Grid icon | Sort icon)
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

        var onClearSearch: () -> Unit = {}

        val searchIcon = ImageView(activity).apply {
            setImageResource(R.drawable.search_icon)
            setColorFilter(textColor)
            contentDescription = activity.getString(R.string.search)
            isVisible = true
            setPadding(7.toPx, 7.toPx, 7.toPx, 7.toPx)
            layoutParams = LinearLayout.LayoutParams(36.toPx, 36.toPx)
        }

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
        searchIcon.setOnClickListener {
            queryInput.requestFocus()
            val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(queryInput, InputMethodManager.SHOW_IMPLICIT)
        }
        topBar.addView(queryInput)

        val clearBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_baseline_close_24)
            setColorFilter(grayColor)
            isVisible = initialQuery.isNotBlank()
            setPadding(7.toPx, 7.toPx, 7.toPx, 7.toPx)
            layoutParams = LinearLayout.LayoutParams(34.toPx, 34.toPx)
            setOnClickListener {
                onClearSearch()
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
        topBar.addView(searchIcon)
        topBar.addView(colsBtn)

        val sortBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_baseline_sort_24)
            setColorFilter(textColor)
            contentDescription = activity.getString(R.string.search_sort)
            setPadding(7.toPx, 7.toPx, 7.toPx, 7.toPx)
            layoutParams = LinearLayout.LayoutParams(36.toPx, 36.toPx)
        }
        topBar.addView(sortBtn)

        val settingsBtn = ImageView(activity).apply {
            setImageResource(R.drawable.settings_icon_outline)
            setColorFilter(textColor)
            contentDescription = activity.getString(R.string.title_settings)
            setPadding(7.toPx, 7.toPx, 7.toPx, 7.toPx)
            layoutParams = LinearLayout.LayoutParams(36.toPx, 36.toPx)
        }
        topBar.addView(settingsBtn)
        root.addView(topBar)

        // 2. Second Row: compact Aniyomi/Mihon pill chips (Search + Popular/Latest/categories + Sort & Length pills)
        val chipStrip = SiteBrowserTabStrip(activity, accent, textColor, grayColor).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.toPx, 6.toPx, 12.toPx, 8.toPx)
        }
        val chipScroll = SiteBrowserTabScroll(activity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(20.toPx)
            addView(chipStrip)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(chipScroll)

        // 3. Main Pager: real ViewPager2 with one AutofitRecyclerView per tab for 1:1 smooth swiping
        val pager = ViewPager2(activity).apply {
            orientation = ViewPager2.ORIENTATION_HORIZONTAL
            offscreenPageLimit = 2
            isUserInputEnabled = tabs.size > 1
            overScrollMode = View.OVER_SCROLL_NEVER
            setPageTransformer(SiteBrowserPageTransformer(8.toPx.toFloat()))
            (getChildAt(0) as? RecyclerView)?.apply {
                overScrollMode = View.OVER_SCROLL_NEVER
                itemAnimator = null
                setHasFixedSize(true)
                // ViewPager2 normally waits for the larger paging slop.
                setScrollingTouchSlop(RecyclerView.TOUCH_SLOP_DEFAULT)
            }
        }
        root.addView(
            pager,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        fun currentActiveFilters(): SearchFilters =
            initialFilters.copy(
                sort = sort,
                minSeconds = minSeconds,
                maxSeconds = maxSeconds
            ).withDefaultsOf(PluginSearchSettings[siteName])

        fun applyFilterAndSort(raw: List<SearchResponse>): List<SearchResponse> =
            filterCards(raw, currentActiveFilters())

        suspend fun filterOffMain(raw: List<SearchResponse>): List<SearchResponse> {
            if (raw.isEmpty()) return emptyList()
            val snapshot = raw.toList()
            val activeFilters = currentActiveFilters()
            return withContext(Dispatchers.Default) { filterCards(snapshot, activeFilters) }
        }

        // Every cover of the active tab is loaded ahead, top to bottom, a few at a time, with the
        // same size the grid cards use, so scrolling down never shows black cards
        var preloadJob: Job? = null
        var preloadTab = -1
        var preloadSize: Pair<Int, Int>? = null
        val preloaded = HashSet<String>()

        fun boundCoverSize(tabIndex: Int): Pair<Int, Int> {
            val holder = activeHolders[tabIndex]
            if (holder != null && holder.recycler.measuredWidth > 0) return holder.adapter.coverSize
            val width = (activity.resources.displayMetrics.widthPixels - 8.toPx).coerceAtLeast(1)
            return SearchAdapter.coverSizeIn(width, columns.coerceAtLeast(1), false)
        }

        fun preloadAllCovers(tabIndex: Int, cards: List<SearchResponse>, fromIndex: Int = 0) {
            if (tabIndex != currentTabIndex) return
            val coverSize = boundCoverSize(tabIndex)
            if (coverSize.first <= 0 || coverSize.second <= 0) return
            if (preloadTab != tabIndex || preloadSize != coverSize) {
                preloadJob?.cancel()
                preloaded.clear()
                preloadTab = tabIndex
                preloadSize = coverSize
            }
            val covers = cards.drop(fromIndex.coerceAtLeast(0)).mapNotNull { Covers.of(it, coverSize) }
                .filter { preloaded.add(it.key) }
            if (covers.isEmpty()) return
            val previous = preloadJob
            preloadJob = scope.launch {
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

        fun updatePauseState() {
            val anyScrolling = activeHolders.values.any { it.isScrolling }
            PageAhead.isPaused = isPagerDragging || anyScrolling
        }

        suspend fun prepareBatchCoversBeforeDisplay(tabIndex: Int, cards: List<SearchResponse>) {
            if (cards.isEmpty()) return
            val coverSize = boundCoverSize(tabIndex)
            if (coverSize.first <= 0 || coverSize.second <= 0) return
            val toWarm = cards.take(MIN_VISIBLE_VIDEOS).mapNotNull { Covers.of(it, coverSize) }
            if (toWarm.isEmpty()) return
            withContext(Dispatchers.IO) {
                preloadCoversInParallel(activity, toWarm)
            }
            if (preloadTab == tabIndex && preloadSize == coverSize) {
                toWarm.forEach { preloaded.add(it.key) }
            }
        }

        fun displayListFor(tab: TabState, cards: List<SearchResponse>): List<SearchResponse> {
            // No gray skeleton cards: only real videos are shown, and their covers are decoded ahead
            return cards.filterNot { SiteSkeletonCard.isSkeleton(it) }
        }

        fun pinToTop(recycler: RecyclerView) {
            (recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(0, 0)
                ?: recycler.scrollToPosition(0)
        }

        fun submitDisplayList(tabIndex: Int, cards: List<SearchResponse>, scrollToTop: Boolean, triggerPreload: Boolean) {
            if (tabIndex !in tabs.indices) return
            val tab = tabs[tabIndex]
            if (scrollToTop) tab.userScrolled = false
            tab.displayedCards = cards
            val toShow = displayListFor(tab, cards)
            val holder = activeHolders[tabIndex]
            if (holder != null && holder.boundTabIndex == tabIndex) {
                val current = holder.adapter.immutableCurrentList
                val unchanged = !scrollToTop &&
                    current.size == toShow.size &&
                    toShow.indices.all { i -> current[i].url == toShow[i].url }
                val shouldPinTop = scrollToTop || !tab.userScrolled
                if (!unchanged) {
                    holder.adapter.submitList(toShow)
                    if (shouldPinTop) {
                        pinToTop(holder.recycler)
                        holder.recycler.post {
                            if (holder.boundTabIndex == tabIndex && !tab.userScrolled) {
                                pinToTop(holder.recycler)
                            }
                        }
                    }
                } else if (shouldPinTop) {
                    pinToTop(holder.recycler)
                }
            }
            if (triggerPreload && !isPagerDragging && tabIndex == currentTabIndex && cards.isNotEmpty()) {
                preloadAllCovers(tabIndex, cards, 0)
            }
        }

        fun renderTab(
            tabIndex: Int,
            scrollToTop: Boolean = false,
            triggerPreload: Boolean = true,
            preFiltered: List<SearchResponse>? = null,
            fastBindOnly: Boolean = false,
        ) {
            if (tabIndex !in tabs.indices) return
            val tab = tabs[tabIndex]
            if (preFiltered != null) {
                submitDisplayList(tabIndex, preFiltered, scrollToTop, triggerPreload)
                return
            }
            if (fastBindOnly) {
                // Zero filtering on Main during swipe: immediately show cached cards or gray skeletons
                submitDisplayList(tabIndex, tab.displayedCards, scrollToTop, triggerPreload = false)
                if (tab.items.isNotEmpty() && tab.displayedCards.isEmpty()) {
                    scope.launch {
                        val filtered = filterOffMain(tab.items)
                        val latest = tabs.indexOf(tab)
                        if (latest >= 0) submitDisplayList(latest, filtered, scrollToTop, triggerPreload)
                    }
                }
                return
            }
            if (tab.items.isEmpty()) {
                submitDisplayList(tabIndex, emptyList(), scrollToTop, triggerPreload)
                return
            }
            scope.launch {
                val filtered = filterOffMain(tab.items)
                val latest = tabs.indexOf(tab)
                if (latest >= 0) submitDisplayList(latest, filtered, scrollToTop, triggerPreload)
            }
        }

        fun renderAllAttached(scrollToTop: Boolean = false) {
            for (tabIndex in activeHolders.keys.toList()) {
                renderTab(tabIndex, scrollToTop = scrollToTop)
            }
            if (currentTabIndex !in activeHolders) {
                renderTab(currentTabIndex, scrollToTop = scrollToTop)
            }
        }

        fun loadMore(tabIndex: Int) {
            if (tabIndex !in tabs.indices) return
            val tab = tabs[tabIndex]
            if (tab.isLoading || !tab.hasNext) return
            tab.isLoading = true
            // Immediately show gray skeleton cards (12 for empty tab, 1 row at bottom for pagination)
            submitDisplayList(tabIndex, tab.displayedCards, scrollToTop = false, triggerPreload = false)

            tab.loadJob = scope.launch {
                val visibleBefore = filterOffMain(tab.items)
                val beforeUrls = visibleBefore.mapTo(HashSet()) { it.url }
                val requiredNew = SiteBrowserLoading.requiredNew(
                    visibleBefore.size, initial = !tab.initialized || visibleBefore.size < MIN_VISIBLE_VIDEOS
                )
                try {
                    var pagesFetched = 0
                    var unchangedPages = 0
                    while (tab.hasNext && pagesFetched < SiteBrowserLoading.MAX_PAGES_PER_BATCH) {
                        if (pagesFetched > 0 && SiteBrowserLoading.newCount(
                                filterOffMain(tab.items).map { it.url }, beforeUrls
                            ) >= requiredNew) break
                        pagesFetched++
                        if (tab.mainPageIndex == null) {
                            val custom = tab.customQuery
                            if (custom != null && repo != null) {
                                val nextPage = tab.page + 1
                                val res = withContext(Dispatchers.IO) {
                                    repo.search(custom, nextPage)
                                }
                                if (res is Resource.Success) {
                                    val existing = tab.items.mapTo(HashSet()) { it.url }
                                    var added = 0
                                    for (item in res.value.items) {
                                        if (existing.add(item.url)) {
                                            tab.items.add(item)
                                            added++
                                        }
                                    }
                                    tab.page = nextPage
                                    unchangedPages = if (added == 0) unchangedPages + 1 else 0
                                    tab.hasNext = res.value.hasNext &&
                                        unchangedPages < SiteBrowserLoading.MAX_UNCHANGED_PAGES
                                } else {
                                    tab.hasNext = false
                                }
                            } else {
                                val beforeRaw = tab.items.size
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
                                    unchangedPages = if (tab.items.size == beforeRaw) unchangedPages + 1 else 0
                                    tab.hasNext = expanded.hasNext &&
                                        unchangedPages < SiteBrowserLoading.MAX_UNCHANGED_PAGES
                                } else if (latestFromVm != null) {
                                    tab.page = maxOf(tab.page, latestFromVm.currentPage)
                                    tab.hasNext = latestFromVm.hasNext && tab.items.size > beforeRaw
                                } else {
                                    tab.hasNext = false
                                }
                            }
                        } else if (repo != null) {
                            val tabCatKey = api?.mainPage?.getOrNull(tab.mainPageIndex)?.data
                            if (tab.page == 0 &&
                                (SitePreviewCache.getFreshForCategory(siteName, tabCatKey) != null || SitePreviewCache.isLoading(siteName))
                            ) {
                                val warmed = SitePreviewCache.getFreshForCategory(siteName, tabCatKey)
                                    ?: SitePreviewCache.awaitInFlight(siteName)?.takeIf {
                                        tabCatKey == null || it.categoryKey == tabCatKey
                                    }
                                if (warmed != null && warmed.items.isNotEmpty()) {
                                    val existing = tab.items.mapTo(HashSet()) { it.url }
                                    for (item in warmed.items) {
                                        if (existing.add(item.url)) tab.items.add(item)
                                    }
                                    tab.page = warmed.lastPage.coerceAtLeast(1)
                                    tab.hasNext = warmed.hasNext
                                    continue
                                }
                            }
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
                                unchangedPages = if (added == 0) unchangedPages + 1 else 0
                                tab.hasNext = pages.any { it.hasNext } &&
                                    unchangedPages < SiteBrowserLoading.MAX_UNCHANGED_PAGES
                            } else {
                                tab.hasNext = false
                            }
                        } else {
                            tab.hasNext = false
                        }
                        val currentVisible = filterOffMain(tab.items)
                        val newCards = currentVisible.filter { it.url !in beforeUrls }
                        // Kick off async thumbnail decode without blocking card display
                        val currentIdx = tabs.indexOf(tab)
                        if (currentIdx >= 0) {
                            val coverSize = boundCoverSize(currentIdx)
                            for (card in newCards.take(MIN_VISIBLE_VIDEOS)) {
                                Covers.of(card, coverSize)?.let { Covers.prepare(activity, it) }
                            }
                        }
                        // Cache in-site search results for 0ms repeat queries
                        tab.customQuery?.let { q ->
                            if (tab.items.isNotEmpty()) {
                                SiteSearchCache.put(siteName, q, tab.items, tab.page, tab.hasNext)
                            }
                        }
                        if (newCards.mapTo(HashSet()) { it.url }.size >= requiredNew) break
                    }
                    tab.initialized = true
                } finally {
                    tab.isLoading = false
                    val filtered = filterOffMain(tab.items)
                    val index = tabs.indexOf(tab)
                    if (index >= 0) renderTab(index, preFiltered = filtered)
                }
            }
        }

        fun checkIdlePreload(holder: PageViewHolder) {
            val tabIndex = holder.boundTabIndex
            if (tabIndex !in tabs.indices) return
            val lm = holder.recycler.layoutManager as? GridLayoutManager ?: return
            val last = lm.findLastVisibleItemPosition()
            val cards = tabs[tabIndex].displayedCards
            val total = cards.size
            if (last >= 0 && total > 0) {
                if (tabIndex == currentTabIndex) {
                    preloadAllCovers(tabIndex, cards, last + 1)
                }
                if (SiteBrowserLoading.shouldLoadMore(last, cards.size, columns)) {
                    loadMore(tabIndex)
                }
            }
        }

        val pagerAdapter = object : RecyclerView.Adapter<PageViewHolder>() {
            override fun getItemCount(): Int = tabs.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
                val rv = AutofitRecyclerView(activity).apply {
                    setRecycledViewPool(SearchAdapter.sharedPool)
                    clipToPadding = false
                    setPadding(4.toPx, 2.toPx, 4.toPx, 12.toPx)
                    itemAnimator = null
                    setHasFixedSize(true)
                    setItemViewCacheSize(16)
                    layoutManager?.isItemPrefetchEnabled = true
                    spanCount = columns
                    folderPaging = tabs.size > 1
                    lockVerticalPagingGesture = true
                    overScrollMode = View.OVER_SCROLL_NEVER
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                val pageAdapter = SearchAdapter(rv) { callback ->
                    if (callback.action == SEARCH_ACTION_LOAD) {
                        // Keep the plugin page on top until the card is shown (no Search/Home flash)
                        hiddenForResult = true
                    }
                    SearchHelper.handleSearchClickCallback(
                        callback,
                        PlusSettings.PlayOnTapPlace.PLUGIN
                    )
                    if (callback.action == SEARCH_ACTION_LOAD) {
                        // Safety net if the destination change is not reported
                        root.postDelayed({
                            if (hiddenForResult && dialog.isShowing &&
                                navController?.currentDestination?.id in RESULT_DESTINATIONS &&
                                !com.lagradost.cloudstream3.ui.ScreenPicture.isHoldingPlayer &&
                                !activity.isFinishing && !activity.isDestroyed
                            ) dialog.hide()
                        }, 700L)
                    }
                }
                pageAdapter.instantCover = true
                pageAdapter.grayCoverPlaceholder = false
                rv.adapter = pageAdapter

                val holder = PageViewHolder(rv, pageAdapter)
                rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                        holder.isScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                        updatePauseState()
                        if (!holder.isScrolling && holder.pendingIdleCheck) {
                            holder.pendingIdleCheck = false
                            checkIdlePreload(holder)
                        }
                    }

                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        if (holder.isScrolling && dy != 0) {
                            tabs.getOrNull(holder.boundTabIndex)?.userScrolled = true
                        }
                        if (dy <= 0) return
                        checkIdlePreload(holder)
                        if (holder.isScrolling) {
                            holder.pendingIdleCheck = true
                        }
                    }
                })
                return holder
            }

            override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
                val previousTab = holder.boundTabIndex
                if (previousTab != -1 && activeHolders[previousTab] === holder) {
                    activeHolders.remove(previousTab)
                }
                holder.boundTabIndex = position
                activeHolders[position] = holder
                if (holder.recycler.spanCount != columns) {
                    holder.recycler.spanCount = columns
                }
                holder.recycler.folderPaging = tabs.size > 1
                holder.recycler.isVisible = true
                holder.recycler.alpha = 1f
                holder.recycler.scaleX = 1f
                holder.recycler.scaleY = 1f
                holder.recycler.translationX = 0f
                val tabForBind = tabs.getOrNull(position)
                if (tabForBind != null && !tabForBind.userScrolled) {
                    pinToTop(holder.recycler)
                }
                renderTab(position, triggerPreload = !isPagerDragging, fastBindOnly = true)
                val tab = tabs[position]
                if (!isPagerDragging && (!tab.initialized || tab.displayedCards.size < MIN_VISIBLE_VIDEOS) && !tab.isLoading && tab.hasNext) {
                    loadMore(position)
                }
            }

            override fun onViewRecycled(holder: PageViewHolder) {
                val prev = holder.boundTabIndex
                if (prev != -1 && activeHolders[prev] === holder) {
                    activeHolders.remove(prev)
                }
                holder.boundTabIndex = -1
                holder.isScrolling = false
                holder.pendingIdleCheck = false
                super.onViewRecycled(holder)
            }
        }
        pager.adapter = pagerAdapter
        seededFromCacheTab?.let { tabIdx ->
            val cachedTab = tabs.getOrNull(tabIdx) ?: return@let
            val mpIdx = cachedTab.mainPageIndex ?: return@let
            val tabCatKey = api?.mainPage?.getOrNull(mpIdx)?.data
            scope.launch {
                val fresh = SitePreviewCache.refreshInBackground(activity, siteName)
                if (fresh != null && !fresh.fromDisk && fresh.items.isNotEmpty() &&
                    (tabCatKey == null || fresh.categoryKey == tabCatKey)
                ) {
                    val existing = cachedTab.items.mapTo(HashSet()) { it.url }
                    var added = 0
                    for (item in fresh.items) {
                        if (existing.add(item.url)) {
                            cachedTab.items.add(item)
                            added++
                        }
                    }
                    if (!cachedTab.isLoading && fresh.lastPage > cachedTab.page) {
                        cachedTab.page = fresh.lastPage
                        cachedTab.hasNext = fresh.hasNext
                    }
                    val index = tabs.indexOf(cachedTab)
                    if (added > 0 && index >= 0 && dialog.isShowing) renderTab(index, triggerPreload = false)
                }
            }
        }

        // Live-sync Search tab with SearchViewModel background pagination
        val searchObserver = Observer<Map<String, ExpandableSearchList>> { map ->
            val latest = map[siteName] ?: return@Observer
            if (!hasSearchTab) return@Observer
            val searchTab = tabs[0]
            if (searchTab.customQuery != null) return@Observer
            if (latest.list.size > searchTab.items.size) {
                val existingUrls = searchTab.items.mapTo(HashSet()) { it.url }
                for (item in latest.list) {
                    if (existingUrls.add(item.url)) searchTab.items.add(item)
                }
                searchTab.page = maxOf(searchTab.page, latest.currentPage)
                searchTab.hasNext = latest.hasNext
                renderTab(0)
            }
        }
        searchLiveData.observeForever(searchObserver)

        // Immediately remove any video marked "Don't show" from every tab in the plugin browser
        val hiddenObserver = Observer<Int> {
            for (tab in tabs) {
                if (tab.items.isNotEmpty()) {
                    val filtered = HiddenVideos.filter(tab.items)
                    if (filtered.size != tab.items.size) {
                        tab.items.clear()
                        tab.items.addAll(filtered)
                    }
                }
            }
            renderAllAttached()
        }
        HiddenVideos.version.observeForever(hiddenObserver)

        fun pillView(label: String, selected: Boolean, onClick: () -> Unit): TextView =
            TextView(activity).apply {
                text = label
                textSize = 12.5f
                // One constant typeface for every pill so selecting never changes its width
                setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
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
                for (holder in activeHolders.values) {
                    holder.recycler.spanCount = n
                    holder.recycler.requestLayout()
                }
                renderAllAttached()
            }
        }

        var warmNextCategory: () -> Unit = {}
        var renderedChipIndex = -1
        /** True while a tapped tab glides into place; swipes and settles move the strip with scrollTo */
        var chipTapScroll = false
        var refreshChips: () -> Unit = {}
        var visualPosition = currentTabIndex.toFloat()
        var renderedChipTabs: List<TabState> = emptyList()

        fun settleTab(idx: Int) {
            if (idx !in tabs.indices) return
            warmNextCategory()
            // Pills are not rebuilt when the selection changes: colours follow showPosition() in place
            renderedChipIndex = idx
            renderTab(idx, triggerPreload = true)
            val tab = tabs[idx]
            if ((!tab.initialized || tab.displayedCards.size < MIN_VISIBLE_VIDEOS) && !tab.isLoading && tab.hasNext) {
                loadMore(idx)
            }
        }

        fun selectTab(idx: Int, fromPager: Boolean = false) {
            if (idx !in tabs.indices) return
            currentTabIndex = idx
            if (!fromPager && pager.currentItem != idx) {
                navigateSiteBrowserTab(pager, idx, visualPosition)
            }
            if (isPagerDragging) {
                pendingSettledTab = currentTabIndex
                return
            }
            if (!fromPager) {
                chipTapScroll = true
                chipStrip.scrollTarget(chipScroll, idx.toFloat())?.let {
                    chipScroll.centerAt(it, animate = true)
                }
            }
            pendingSettledTab = null
            settleTab(idx)
        }

        fun renderChips() {
            chipStrip.removeAllViews()
            val pluginPins = com.lagradost.cloudstream3.ui.shorts.ShortsShared.pinnedTagsFor(siteName)
            tabs.forEachIndexed { idx, tab ->
                val pinRank = if (tab.mainPageIndex != null) {
                    com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.pinRankOf(pluginPins, tab.title)
                } else 0
                val label = if (pinRank > 0) "#$pinRank ${tab.title}" else tab.title
                val pill = pillView(label, idx == currentTabIndex) {
                    selectTab(idx)
                }
                chipStrip.decorate(pill, category = true, selected = idx == currentTabIndex)
                if (tab.mainPageIndex != null) {
                    pill.setOnLongClickListener { v ->
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        com.lagradost.cloudstream3.ui.shorts.ShortsShared.togglePluginPin(siteName, tab.title)
                        renderChips()
                        true
                    }
                }
                chipStrip.addView(pill)
            }
            lateinit var sortPill: TextView
            sortPill = pillView(sortLabel(), sort != SearchSort.DEFAULT) {
                showSortMenu(sortPill) {
                    renderChips()
                    renderAllAttached(scrollToTop = true)
                }
            }
            chipStrip.decorate(sortPill, category = false, selected = sort != SearchSort.DEFAULT)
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
                    renderAllAttached(scrollToTop = true)
                }
            }
            chipStrip.decorate(lengthPill, category = false, selected = hasLength)
            chipStrip.addView(lengthPill)

            val selectedIndex = currentTabIndex
            val tabsChanged = renderedChipTabs.size != tabs.size ||
                tabs.indices.any { renderedChipTabs[it] !== tabs[it] }
            renderedChipTabs = tabs.toList()
            chipStrip.tabCount = tabs.size
            if (!isPagerDragging) visualPosition = currentTabIndex.toFloat()
            chipStrip.showPosition(visualPosition)
            if (renderedChipIndex != selectedIndex || tabsChanged) {
                val animate = renderedChipIndex != -1
                renderedChipIndex = selectedIndex
                fun revealSelected() {
                    if (selectedIndex != currentTabIndex || isPagerDragging) return
                    val x = chipStrip.scrollTarget(chipScroll, selectedIndex.toFloat()) ?: return
                    chipScroll.centerAt(x, animate = animate)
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

        refreshChips = { renderChips() }

        val pageCallback = object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                val p = SiteBrowserMotion.position(position, positionOffset, tabs.size)
                visualPosition = p.first + p.fraction
                chipStrip.showPosition(visualPosition)
                if (isPagerDragging || !chipTapScroll) {
                    chipStrip.scrollTarget(chipScroll, visualPosition)?.let { x ->
                        chipScroll.stopCentering()
                        if (chipScroll.scrollX != x) chipScroll.scrollTo(x, 0)
                    }
                }
            }

            override fun onPageSelected(position: Int) {
                selectTab(position, fromPager = true)
            }

            override fun onPageScrollStateChanged(state: Int) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                    chipTapScroll = false
                    chipScroll.stopCentering()
                }
                val wasDragging = isPagerDragging
                isPagerDragging = state != ViewPager2.SCROLL_STATE_IDLE
                updatePauseState()
                if (!isPagerDragging && (wasDragging || pendingSettledTab != null)) {
                    val settled = pendingSettledTab ?: currentTabIndex
                    pendingSettledTab = null
                    val actual = if (pager.currentItem in tabs.indices) pager.currentItem else settled
                    currentTabIndex = actual
                    visualPosition = actual.toFloat()
                    chipStrip.showPosition(visualPosition)
                    settleTab(actual)
                    // Settle follows the finger directly; only a tap glides the strip
                    if (!chipTapScroll) {
                        chipStrip.scrollTarget(chipScroll, actual.toFloat())?.let { x ->
                            chipScroll.stopCentering()
                            if (chipScroll.scrollX != x) chipScroll.scrollTo(x, 0)
                        }
                    }
                    chipTapScroll = false
                }
            }
        }
        pager.registerOnPageChangeCallback(pageCallback)

        fun clearInlineSearch() {
            queryInput.setText("")
            queryInput.clearFocus()
            val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(queryInput.windowToken, 0)
            if (hasSearchTab && tabs.size > 1) {
                tabs[0].loadJob?.cancel()
                tabs.removeAt(0)
                hasSearchTab = false
                pager.adapter?.notifyItemRemoved(0)
                val target = (currentTabIndex - 1).coerceIn(0, tabs.lastIndex)
                currentTabIndex = target
                visualPosition = target.toFloat()
                if (pager.currentItem != target) pager.setCurrentItem(target, false)
                pager.isUserInputEnabled = tabs.size > 1
                renderChips()
                settleTab(target)
            }
        }
        onClearSearch = ::clearInlineSearch

        fun submitInlineSearch() {
            val q = queryInput.text?.toString()?.trim().orEmpty()
            val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(queryInput.windowToken, 0)
            queryInput.clearFocus()
            if (q.isEmpty()) {
                clearInlineSearch()
                return
            }
            if (repo != null) {
                if (!hasSearchTab) {
                    tabs.add(0, searchTab())
                    hasSearchTab = true
                    pager.adapter?.notifyItemInserted(0)
                    currentTabIndex += 1
                }
                tabs[0].loadJob?.cancel()
                val cached = SiteSearchCache.get(siteName, q)
                tabs[0].apply {
                    customQuery = q
                    items.clear()
                    displayedCards = emptyList()
                    if (cached != null && cached.items.isNotEmpty()) {
                        items.addAll(cached.items)
                        page = cached.lastPage
                        hasNext = cached.hasNext
                        isLoading = false
                        initialized = true
                    } else {
                        page = 0
                        hasNext = true
                        isLoading = false
                        initialized = false
                    }
                }
                pendingSettledTab = null
                currentTabIndex = 0
                if (pager.currentItem != 0) pager.setCurrentItem(0, false)
                pager.isUserInputEnabled = tabs.size > 1
                if (!isPagerDragging) visualPosition = 0f
                renderChips()
                if (cached != null && cached.items.isNotEmpty()) {
                    renderTab(0, scrollToTop = true)
                } else {
                    renderTab(0, scrollToTop = true)
                    loadMore(0)
                }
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
                renderAllAttached(scrollToTop = true)
            }
        }

        colsBtn.setOnClickListener {
            showColumnsMenu(colsBtn)
        }

        settingsBtn.setOnClickListener {
            PluginSearchDialog.open(
                activity = activity,
                plugin = siteName,
                onChange = { _, _ ->
                    renderAllAttached(scrollToTop = false)
                    val activeTab = tabs.getOrNull(currentTabIndex)
                    if (activeTab != null && activeTab.displayedCards.size < MIN_VISIBLE_VIDEOS && activeTab.hasNext && !activeTab.isLoading) {
                        loadMore(currentTabIndex)
                    }
                }
            )
        }

        dialog.setOnDismissListener {
            com.lagradost.cloudstream3.ui.ScreenPicture.unregisterDialog(dialog)
            com.lagradost.cloudstream3.ui.ScreenPicture.removeRemovalListener(releaseDialogForPlayer)
            preloadJob?.cancel()
            pager.unregisterOnPageChangeCallback(pageCallback)
            chipScroll.stopCentering()
            PageAhead.isPaused = false
            hiddenForResult = false
            navController?.removeOnDestinationChangedListener(navListener)
            searchLiveData.removeObserver(searchObserver)
            HiddenVideos.version.removeObserver(hiddenObserver)
            scope.cancel()
            onDismissCallback?.invoke()
        }

        // Background-preload other category pills (first ~12 videos + their covers) so swiping is instant
        fun preloadOtherCategories() {
            val r = repo ?: return
            val otherIndices = SiteBrowserLoading.preloadOrder(currentTabIndex, tabs.size).filter {
                tabs[it].mainPageIndex != null && !tabs[it].initialized
            }
            if (otherIndices.isEmpty()) return
            val gate = kotlinx.coroutines.sync.Semaphore(2)
            for (tabIdx in otherIndices) {
                val tab = tabs[tabIdx]
                scope.launch {
                    awaitReturnFromOtherTab()
                    gate.acquire()
                    try {
                        awaitReturnFromOtherTab()
                        val mpIdx = tab.mainPageIndex ?: return@launch
                        if (tab.initialized || tab.isLoading) return@launch
                        tab.isLoading = true
                        var unchangedPages = 0
                        var fetched = 0
                        while (tab.hasNext &&
                            (fetched < 8 || tabs.indexOf(tab) == currentTabIndex + 1)
                        ) {
                            awaitReturnFromOtherTab()
                            if (filterOffMain(tab.items).size >= MIN_VISIBLE_VIDEOS) break
                            fetched++
                            val nextPage = tab.page + 1
                            val res = withContext(Dispatchers.IO) { r.getMainPage(nextPage, mpIdx) }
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
                                unchangedPages = if (added == 0) unchangedPages + 1 else 0
                                tab.hasNext = pages.any { it.hasNext } &&
                                    unchangedPages < SiteBrowserLoading.MAX_UNCHANGED_PAGES
                            } else {
                                tab.hasNext = false
                            }
                        }
                        tab.initialized = true
                        awaitReturnFromOtherTab()
                        val index = tabs.indexOf(tab)
                        if (index >= 0) {
                            val filteredPreload = filterOffMain(tab.items)
                            renderTab(index, preFiltered = filteredPreload)
                            prepareBatchCoversBeforeDisplay(index, filteredPreload)
                        }
                    } finally {
                        tab.isLoading = false
                        val index = tabs.indexOf(tab)
                        if (index >= 0) renderTab(index)
                        gate.release()
                    }
                }
            }
        }

        var adjacentJob: Job? = null
        var warmedAdjacent: TabState? = null

        /** Loads a neighbour category up to 12 filtered videos and decodes their covers asynchronously. */
        suspend fun warmNeighborTab(index: Int) {
            val tab = tabs.getOrNull(index) ?: return
            if (tab.mainPageIndex == null || isPagerDragging) return
            val filteredBefore = filterOffMain(tab.items)
            if (!tab.isLoading && tab.hasNext &&
                (!tab.initialized || filteredBefore.size < MIN_VISIBLE_VIDEOS)
            ) {
                loadMore(index)
            }
            tab.loadJob?.join()
            val latestIndex = tabs.indexOf(tab)
            if (latestIndex < 0 || !dialog.isShowing) return
            val filtered = filterOffMain(tab.items)
            renderTab(latestIndex, triggerPreload = false, preFiltered = filtered)
            val coverSize = boundCoverSize(latestIndex)
            filtered.take(MIN_VISIBLE_VIDEOS).forEach { card ->
                Covers.of(card, coverSize)?.let { Covers.prepare(activity, it) }
            }
        }

        if (currentTabIndex != 0) {
            pager.setCurrentItem(currentTabIndex, false)
        }
        renderChips()
        val initialTab = tabs[currentTabIndex]
        // Render cached items on the very first frame and start decoding their covers at once
        if (initialTab.displayedCards.isEmpty() && initialTab.items.isNotEmpty()) {
            initialTab.displayedCards = applyFilterAndSort(initialTab.items)
        }
        run {
            val size = boundCoverSize(currentTabIndex)
            initialTab.displayedCards.take(MIN_VISIBLE_VIDEOS * 2).forEach { card ->
                Covers.of(card, size)?.let { Covers.prepare(activity, it) }
            }
        }
        submitDisplayList(currentTabIndex, initialTab.displayedCards, scrollToTop = false, triggerPreload = true)
        scope.launch {
            val initialVisible = filterOffMain(initialTab.items)
            if (initialVisible.isNotEmpty()) {
                renderTab(currentTabIndex, preFiltered = initialVisible)
            }
            if (!initialTab.initialized || (initialVisible.size < MIN_VISIBLE_VIDEOS && initialTab.hasNext)) {
                loadMore(currentTabIndex)
            }
        }
        warmNextCategory = warm@{
            if (!dialog.isShowing || repo == null || isPagerDragging) return@warm
            val neighbors = SiteBrowserLoading.neighborTabs(currentTabIndex, tabs.size)
                .filter { tabs[it].mainPageIndex != null }
            val next = neighbors.firstOrNull()?.let { tabs[it] } ?: return@warm
            if (warmedAdjacent === next && adjacentJob?.isActive == true) return@warm
            adjacentJob?.cancel()
            warmedAdjacent = next
            adjacentJob = scope.launch {
                // Immediately preload right categories i+1 (and i+2) in parallel on IO to >=12 post-filter videos
                // so swiping right ALWAYS lands on already-loaded cards without waiting for tab i or SCROLL_STATE_IDLE.
                val rightNext = currentTabIndex + 1
                val rightNext2 = currentTabIndex + 2
                if (rightNext in tabs.indices && tabs[rightNext].mainPageIndex != null) {
                    launch { warmNeighborTab(rightNext) }
                }
                if (rightNext2 in tabs.indices && tabs[rightNext2].mainPageIndex != null) {
                    launch { warmNeighborTab(rightNext2) }
                }
                if (isPagerDragging) return@launch
                // Warm previous, next and the one after next so every swipe lands on bound cards
                for (neighborIndex in neighbors.drop(1)) {
                    launch { warmNeighborTab(neighborIndex) }
                }
                val index = tabs.indexOf(next)
                if (index < 0 || index !in SiteBrowserLoading.neighborTabs(currentTabIndex, tabs.size)) return@launch
                if (next.page == 0 && (!next.initialized || next.items.isEmpty())) {
                    val key = api?.mainPage?.getOrNull(next.mainPageIndex ?: -1)?.data
                    val activeFilters = currentActiveFilters()
                    val cached = withContext(Dispatchers.IO) {
                        SitePreviewCache.preferredCached(
                            SitePreviewCache.getFreshForCategory(siteName, key),
                            SitePreviewCache.getDiskSnapshot(activity, siteName, key),
                        ) { filterCards(it, activeFilters).size }
                    }
                    if (cached != null && cached.items.isNotEmpty() && !next.isLoading) {
                        next.items.addAll(cached.items)
                        next.page = cached.lastPage.coerceAtLeast(1)
                        next.hasNext = cached.hasNext || cached.fromDisk
                        next.initialized = true
                        val filtered = filterOffMain(next.items)
                        renderTab(index, triggerPreload = false, preFiltered = filtered)
                    }
                }
                val nextFiltered = filterOffMain(next.items)
                if (!next.isLoading && next.hasNext &&
                    (!next.initialized || nextFiltered.size < MIN_VISIBLE_VIDEOS)
                ) {
                    loadMore(index)
                }
                val coverSize = boundCoverSize(index)
                nextFiltered.take(MIN_VISIBLE_VIDEOS).forEach { card ->
                    Covers.of(card, coverSize)?.let { Covers.prepare(activity, it) }
                }
                next.loadJob?.join()
                val latestIndex = tabs.indexOf(next)
                if (latestIndex >= 0) {
                    val size = boundCoverSize(latestIndex)
                    val afterFiltered = filterOffMain(next.items)
                    afterFiltered.take(MIN_VISIBLE_VIDEOS).forEach { card ->
                        Covers.of(card, size)?.let { Covers.prepare(activity, it) }
                    }
                }
            }
        }

        dialog.show()
        fitAboveBottomBar(dialog)
        com.lagradost.cloudstream3.ui.ScreenPicture.registerDialog(dialog)
        warmNextCategory()
        root.post {
            if (dialog.isShowing) {
                warmNextCategory()
                // Other categories and their covers start right away, not after a delay
                preloadOtherCategories()
            }
        }
    }
}
