package com.lagradost.cloudstream3.ui.search

import kotlinx.coroutines.launch

import androidx.lifecycle.lifecycleScope

import android.app.Activity
import android.content.Intent
import android.content.DialogInterface
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.doOnLayout
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKeys
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentSearchBinding
import com.lagradost.cloudstream3.databinding.SearchBarChipBinding
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.giveBackViews
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.utils.ShownCovers
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.BaseAdapter
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.home.HomeFragment
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.bindChips
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.currentSpan
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.loadHomepageList
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.updateChips
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.ui.home.ParentItemAdapter
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.filterSearchResultByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.ownHide
import com.lagradost.cloudstream3.utils.AppContextUtils.ownShow
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import java.util.Locale

class SearchFragment : BaseFragment<FragmentSearchBinding>(
    BaseFragment.BindingCreator.Bind(FragmentSearchBinding::bind)
) {
    companion object {
        private const val AFTER_SCROLL_MS = 150L

        /** Rows out of sight that stay as they are */
        private const val READY_ROWS = 4

        /** Sites below the screen whose covers are loaded */
        private const val NEXT_SITES = 5

        /** The same if all videos are below each other */
        private const val NEXT_COVERS = 20

        /** The tab opens with everything on it, but never later than this */

        fun List<SearchResponse>.filterSearchResponse(): List<SearchResponse> {
            return this.filter { response ->
                if (response is AnimeSearchResponse) {
                    val status = response.dubStatus
                    (status.isNullOrEmpty()) || (status.any {
                        APIRepository.dubStatusActive.contains(it)
                    })
                } else {
                    true
                }
            }
        }

        const val SEARCH_QUERY = "search_query"

        fun newInstance(query: String): Bundle {
            return Bundle().apply {
                if (query.isNotBlank()) putString(SEARCH_QUERY, query)
            }
        }
    }

    private val searchViewModel: SearchViewModel by activityViewModels()
    private var bottomSheetDialog: BottomSheetDialog? = null

    private val speechRecognizerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val data: Intent? = result.data
                val matches = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                if (!matches.isNullOrEmpty()) {
                    val recognizedText = matches[0]
                    binding?.mainSearch?.setQuery(recognizedText, true)
                }
            }
        }

    override fun pickLayout(): Int? =
        if (isLayout(TV or EMULATOR)) R.layout.fragment_search_tv else R.layout.fragment_search

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        activity?.window?.setSoftInputMode(
            // Only a touch on the search field opens it
            if (isLayout(PHONE)) WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            else WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        )
        bottomSheetDialog?.ownShow()
        return super.onCreateView(inflater, container, savedInstanceState)
    }

    override val keepsView get() = true

    override fun onShownAgain(binding: FragmentSearchBinding) {
        binding.root.clearAnimation()
        binding.root.visibility = android.view.View.VISIBLE
        openQuery(binding, null)
        applyChangedOrder()
        // Existing search results stay exactly as they were when returning from another tab
        if (!binding.mainSearch.query.isNullOrBlank()) {
            searchReturnedWithResults = true
            return
        }
        searchReturnedWithResults = false
        // When the 35 idle site tiles are already built and order hasn't changed, do ZERO work on tab switch.
        if (idleTilesUpToDate()) return
        binding.root.post {
            if (this.binding === binding && isAdded && !idleTilesUpToDate()) reloadRepos()
        }
    }

    private var searchReturnedWithResults = false

    override fun onPageClosed(binding: FragmentSearchBinding) {
        gridAdapter = null
        listAdapter = null
        binding.searchMasterRecycler.giveBackViews()
        binding.searchAutofitResults.giveBackViews()
    }

    /** Something else in the app wants to search for this */
    private fun openQuery(binding: FragmentSearchBinding, savedInstanceState: Bundle?) {
        var query = arguments?.getString(SEARCH_QUERY) ?: savedInstanceState?.getString(SEARCH_QUERY)
        if (query.isNullOrBlank()) query = MainActivity.nextSearchQuery
        if (query.isNullOrBlank()) return
        // Queries are dropped if you are submitted before layout finishes
        binding.mainSearch.doOnLayout {
            binding.mainSearch.setQuery(query, true)
        }
        // Clear the query as to not make it request the same query every time the page is opened
        arguments?.remove(SEARCH_QUERY)
        savedInstanceState?.remove(SEARCH_QUERY)
        MainActivity.nextSearchQuery = null
    }

    override fun onDestroyView() {
        cancelPendingSiteOpen()
        SitePreviewCache.cancelBackgroundWarm()
        searchViewModel.isScrolling = false
        com.lagradost.cloudstream3.ui.result.PageAhead.isPaused = false
        if (binding?.mainSearch?.hasFocus() == true || activity?.currentFocus is android.widget.EditText) {
            hideKeyboard()
        }
        bottomSheetDialog?.ownHide()
        activity?.detachBackPressedCallback("SearchFragment")
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        val returnedWithResults = searchReturnedWithResults
        searchReturnedWithResults = false
        // Only touch focus/IME when the search field actually has focus (avoids IPC stall on tab switch).
        if (isLayout(PHONE)) binding?.apply {
            val focused = mainSearch.hasFocus() || activity?.currentFocus is android.widget.EditText
            if (focused) {
                root.isFocusableInTouchMode = true
                root.requestFocus()
                mainSearch.clearFocus()
                hideKeyboard(mainSearch)
            }
        }
        if (!returnedWithResults) {
            if (!idleTilesUpToDate()) {
                searchViewModel.clearSuggestions()
                applyChangedOrder()
                if (binding?.mainSearch?.query.isNullOrBlank() == true) refreshIdleSiteTiles()
            } else {
                applyChangedOrder()
            }
        }
        afterPluginsLoadedEvent += ::reloadRepos
        SearchMetaStore.loader = searchViewModel::requestMeta
    }

    override fun onPause() {
        if (pendingSiteOpen != null || pendingSiteName != null) cancelPendingSiteOpen()
        SitePreviewCache.cancelBackgroundWarm()
        if (binding?.searchMasterRecycler?.scrollState != RecyclerView.SCROLL_STATE_IDLE)
            binding?.searchMasterRecycler?.stopScroll()
        if (binding?.searchAutofitResults?.scrollState != RecyclerView.SCROLL_STATE_IDLE)
            binding?.searchAutofitResults?.stopScroll()
        searchViewModel.isScrolling = false
        com.lagradost.cloudstream3.ui.result.PageAhead.isPaused = false
        super.onPause()
        if (isLayout(PHONE)) binding?.root?.let { root ->
            // Collect the covers after the destination tab has been drawn
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                ShownCovers.remember("search", root)
            }, 400L)
        }
    }

    override fun onStop() {
        super.onStop()
        searchViewModel.stopMeta()
        afterPluginsLoadedEvent -= ::reloadRepos
        SearchMetaStore.loader = null
        val recycler = binding?.run {
            if (showAsGrid) searchAutofitResults else searchMasterRecycler
        }
        val position = (recycler?.layoutManager as? LinearLayoutManager)
            ?.findFirstVisibleItemPosition()?.coerceAtLeast(0) ?: 0
        context?.applicationContext?.let { searchViewModel.save(it, position) }
    }

    var selectedSearchTypes = mutableListOf<TvType>()
    var selectedApis = mutableSetOf<String>()

    private var scrollToTopOnNextRender = false
    private var userScrolledResults = false

    private fun scrollResultsToTop() {
        binding?.searchMasterRecycler?.let { rv ->
            rv.stopScroll()
            (rv.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
                ?: rv.scrollToPosition(0)
        }
        binding?.searchAutofitResults?.let { rv ->
            rv.stopScroll()
            (rv.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
                ?: rv.scrollToPosition(0)
        }
    }

    fun search(query: String?) {
        if (query == null) return
        searchViewModel.clearSuggestions()
        searchViewModel.restoredPosition = null
        scrollToTopOnNextRender = true
        userScrolledResults = false
        scrollResultsToTop()
        autoLoads = 0
        // don't resume state from prev search
        (binding?.searchMasterRecycler?.adapter as? BaseAdapter<*, *>)?.clearState()
        // The old search may still be busy with it
        loadingMore = false
        // Two full lines of every site
        searchViewModel.firstCards = maxOf(
            FIRST_CARDS, if (showAsGrid) 0 else columnsOf(isWide) * ParentItemAdapter.GRID_ROWS
        )
        searchViewModel.searchAndCancel(query = query, providersActive = activeProviders())
    }

    /** Only searches what was added after changing the plugins, everything else stays */
    private fun onSitesChanged() {
        val query = binding?.mainSearch?.query?.toString()
        if (query.isNullOrBlank()) return
        if (query == searchViewModel.lastQuery) searchViewModel.setSites(activeProviders())
        else search(query)
    }

    /**
     * Will filter all providers by preferred media and selectedSearchTypes.
     * If that results in no available providers then only filter
     * providers by preferred media
     **/
    private fun activeProviders(): Set<String> {
        val ctx = context ?: return emptySet()
        val default = enumValues<TvType>().sorted().filter { it != TvType.NSFW }
            .map { it.ordinal.toString() }.toSet()
        val preferredTypes = (PreferenceManager.getDefaultSharedPreferences(ctx)
            .getStringSet(this.getString(R.string.prefer_media_type_key), default)
            ?.ifEmpty { default } ?: default)
            .mapNotNull { it.toIntOrNull() }

        val settings = ctx.getApiSettings()

        val notFilteredBySelectedTypes = selectedApis.filter { name ->
            settings.contains(name)
        }.map { name ->
            name to getApiFromNameNull(name)?.supportedTypes
        }.filter { (_, types) ->
            types?.any { preferredTypes.contains(it.ordinal) } == true
        }

        // Everything that was selected is searched, there are no chips for the types on phones
        if (isLayout(PHONE)) return notFilteredBySelectedTypes.map { it.first }.toSet()

        return notFilteredBySelectedTypes.filter { (_, types) ->
            // There is no chip for NSFW, these are only selected by site
            types?.any { selectedSearchTypes.contains(it) || it == TvType.NSFW } == true
        }.ifEmpty { notFilteredBySelectedTypes }.map { it.first }.toSet()
    }

    // Null if defined as a variable
    // This needs to be run after view created

    private fun reloadRepos(success: Boolean = false) = main {
        searchViewModel.reloadRepos()
        refreshIdleSiteTiles()
        context?.filterProviderByPreferredMedia()?.let { validAPIs ->
            val types = validAPIs.flatMap { api -> api.supportedTypes }.distinct() - TvType.NSFW
            binding?.tvtypesChipsScroll?.root?.isVisible =
                types.isNotEmpty() && !isLayout(PHONE)
            bindChips(
                binding?.tvtypesChipsScroll?.tvtypesChips,
                selectedSearchTypes,
                types
            ) { list ->
                if (selectedSearchTypes.toSet() != list.toSet()) {
                    DataStoreHelper.searchPreferenceTags = list
                    selectedSearchTypes.clear()
                    selectedSearchTypes.addAll(list)
                    onSitesChanged()
                }
            }
        }
    }

    private var renderedSinglesLast: Boolean? = null

    /** The setting may have changed while another page was open */
    private fun applyChangedOrder() {
        val rendered = renderedSinglesLast ?: return
        if (rendered != PlusSettings.singleResultsLast && binding != null && results.isNotEmpty())
            render()
    }

    /** What every site has answered so far, without any filters */
    private var results: Map<String, ExpandableSearchList> = emptyMap()

    /** The site if only one is searched, as it may have its own view */
    private val onlySite: String? get() = selectedApis.singleOrNull()

    /** The text is set by us and not by typing */
    private var isRestoringText = false

    /** The sites answer all at once, drawing every answer would make the buttons lag */
    private var isRenderPlanned = false
    private val resultRunnable = Runnable {
        isRenderPlanned = false
        if (searchViewModel.isScrolling) isRenderMissed = true else render()
    }

    /** Something has changed while the list was moving, it is only drawn after that */
    private var isRenderMissed = false
    private var areTitlesMissed = false

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_DRAGGING) userScrolledResults = true
            val scrolling = newState != RecyclerView.SCROLL_STATE_IDLE
            searchViewModel.isScrolling = scrolling
            com.lagradost.cloudstream3.ui.result.PageAhead.isPaused = scrolling
            if (scrolling) return
            loadNextCovers(recyclerView)
            if (areTitlesMissed) binding?.root?.postDelayed(totalsRunnable, AFTER_SCROLL_MS)
            else if (isRenderMissed) planRender()
            areTitlesMissed = false
            isRenderMissed = false
        }
    }

    private var advancedSearch = true
    private var loadingMore = false

    /** Pages loaded in a row because the filters left too little to scroll */
    private var autoLoads = 0
    private val renderRunnable = Runnable { render() }
    private val totalsRunnable: Runnable = Runnable {
        if (searchViewModel.isScrolling) {
            areTitlesMissed = true
            return@Runnable
        }
        (binding?.searchMasterRecycler?.adapter as? ParentItemAdapter)?.updateTitles()
        if (results.isNotEmpty()) render()
    }

    private var gridAdapter: SearchAdapter? = null
    private var listAdapter: SearchListAdapter? = null
    private var idleSiteTilesAdapter: IdleSiteTilesAdapter? = null
    private var pendingSiteOpen: kotlinx.coroutines.Job? = null
    private var pendingSiteName: String? = null
    private var pendingSiteToken = 0

    private fun cancelPendingSiteOpen() {
        pendingSiteToken++
        pendingSiteOpen?.cancel()
        pendingSiteOpen = null
        pendingSiteName = null
        idleSiteTilesAdapter?.setWaitingSite(null)
    }

    private fun openIdleSite(siteName: String) {
        val act = activity ?: return
        if (pendingSiteName == siteName && pendingSiteOpen?.isActive == true) return
        cancelPendingSiteOpen()

        fun open() {
            if (act.isFinishing || act.isDestroyed) return
            PluginSiteBrowserDialog.openForHome(
                activity = act,
                siteName = siteName,
                returnDestinationId = R.id.navigation_search,
                onDismiss = {
                    if (binding != null && view != null && isAdded) refreshIdleSiteTiles()
                }
            )
        }

        if (!SitePreviewCache.hasCategories(siteName) ||
            SitePreviewCache.getCached(act, siteName) != null
        ) {
            open()
            return
        }

        // Keep the site tiles visible until this site's videos and covers are ready
        val ownerView = binding?.root ?: return
        val token = ++pendingSiteToken
        pendingSiteName = siteName
        idleSiteTilesAdapter?.setWaitingSite(siteName)
        pendingSiteOpen = viewLifecycleOwner.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Main) {
            try {
                val result = SitePreviewCache.awaitWarm(act, siteName, timeoutMs = 2_500L)
                if (token != pendingSiteToken || binding?.root !== ownerView) return@launch
                idleSiteTilesAdapter?.setWaitingSite(null)
                if (result != null || SitePreviewCache.getCached(act, siteName) != null) {
                    open()
                } else if (SitePreviewCache.isLoading(siteName)) {
                    // The network is still working. Show the browser and let it join the same request.
                    open()
                } else {
                    android.widget.Toast.makeText(
                        act,
                        siteName + ": " + act.getString(R.string.no_data),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                if (token == pendingSiteToken) {
                    pendingSiteOpen = null
                    pendingSiteName = null
                    idleSiteTilesAdapter?.setWaitingSite(null)
                }
            }
        }
    }

    private fun applyIdleSitesBottomPadding() {
        val grid = binding?.searchSitesGrid ?: return
        // The navigation host already ends above the bottom navigation bar
        val bottomPad = 6.toPx
        if (grid.paddingBottom != bottomPad) {
            grid.setPadding(grid.paddingLeft, grid.paddingTop, grid.paddingRight, bottomPad)
        }
    }

    private var lastIdleSiteOrder: String? = null
    private var lastIdleProviderCount: Int = -1
    private var idlePreWarmScheduledForNames: List<String>? = null

    private fun idleTilesUpToDate(): Boolean {
        val adapter = idleSiteTilesAdapter ?: return false
        if (adapter.itemCount == 0) return false
        if (lastIdleSiteOrder != PlusSettings.searchIdleSiteOrder) return false
        if (lastIdleProviderCount != com.lagradost.cloudstream3.APIHolder.apis.size) return false
        return true
    }

    private fun refreshIdleSiteTiles() {
        val adapter = idleSiteTilesAdapter ?: return
        if (adapter.isDragging) {
            adapter.refreshPending = true
            return
        }
        val names = IdleSiteOrder.sort(
            SourceOrder.byPriority(activeProviders().toList()),
            PlusSettings.searchIdleSiteOrder
        )
        val changed = adapter.currentSites != names
        lastIdleSiteOrder = PlusSettings.searchIdleSiteOrder
        lastIdleProviderCount = com.lagradost.cloudstream3.APIHolder.apis.size
        if (changed) {
            adapter.submitSites(names)
            applyIdleSitesBottomPadding()
        }
        val isIdle = binding?.mainSearch?.query.isNullOrBlank()
        if (isIdle && names.isNotEmpty() && idlePreWarmScheduledForNames != names) {
            idlePreWarmScheduledForNames = names
            binding?.root?.postDelayed({
                if (this.binding != null && isAdded && this.binding?.mainSearch?.query.isNullOrBlank()) {
                    context?.let { SitePreviewCache.preWarmTopSites(it, names) }
                }
            }, 150L)
        }
    }

    private class SquareTileContainer(
        context: android.content.Context,
        private val heightForWidth: (Int) -> Int
    ) : android.widget.FrameLayout(context) {
        fun expectedHeight(width: Int): Int = heightForWidth(width)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            if (w > 0 && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
                val h = heightForWidth(w)
                // Shrink the icon with the tile so both it and the name remain inside
                val content = getChildAt(0) as? android.widget.LinearLayout
                val icon = content?.getChildAt(0)
                val title = content?.getChildAt(1) as? android.widget.TextView
                if (content != null && icon != null && title != null) {
                    val density = resources.displayMetrics.density
                    val compact = h < 52 * density
                    val vertical = ((if (compact) 1 else 4) * density).toInt()
                    if (content.paddingTop != vertical)
                        content.setPadding(content.paddingLeft, vertical, content.paddingRight, vertical)
                    val textHeight = (if (compact) title.textSize * 1.3f else 12f * density * resources.configuration.fontScale)
                    val available = h - 2 * vertical - (if (compact) 0 else (2 * density).toInt()) - textHeight.toInt()
                    val iconSize = minOf((26 * density).toInt(), available).coerceAtLeast(1)
                    val lp = icon.layoutParams as android.widget.LinearLayout.LayoutParams
                    if (compact || lp.height != (26 * density).toInt()) {
                        val wanted = if (compact) iconSize else (26 * density).toInt()
                        if (lp.height != wanted) {
                            lp.width = wanted
                            lp.height = wanted
                            icon.layoutParams = lp
                        }
                    }
                    val tp = title.layoutParams as android.widget.LinearLayout.LayoutParams
                    val margin = if (compact) 0 else (2 * density).toInt()
                    if (tp.topMargin != margin) {
                        tp.topMargin = margin
                        title.layoutParams = tp
                    }
                }
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            } else {
                super.onMeasure(widthMeasureSpec, widthMeasureSpec)
            }
        }
    }

    /** Keeps the site name on one line, shrinking it between 10sp and 8sp as needed */
    private class SingleLineSiteTitle(context: android.content.Context) : android.widget.TextView(context) {
        private val fitPaint = android.graphics.Paint()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
            if (width > 0 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                fitPaint.set(paint)
                val label = text?.toString().orEmpty()
                var chosen = 10f
                var size = 10f
                while (size >= 8f) {
                    chosen = size
                    fitPaint.textSize = android.util.TypedValue.applyDimension(
                        android.util.TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics
                    )
                    if (fitPaint.measureText(label) <= width) break
                    size -= 0.25f
                }
                val px = android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, chosen, resources.displayMetrics
                )
                if (kotlin.math.abs(textSize - px) > 0.1f) {
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private class IdleSiteTilesAdapter(
        private val onSiteClick: (String) -> Unit
    ) : RecyclerView.Adapter<IdleSiteTilesAdapter.TileHolder>() {
        private var sites: List<String> = emptyList()
        private var grid: RecyclerView? = null
        var isDragging = false
        var refreshPending = false
        val currentSites: List<String> get() = sites.toList()

        fun moveSite(from: Int, to: Int): Boolean {
            if (from !in sites.indices || to !in sites.indices || from == to) return false
            val next = sites.toMutableList()
            next.add(to, next.removeAt(from))
            sites = next
            notifyItemMoved(from, to)
            return true
        }

        fun submitSites(next: List<String>) {
            if (sites == next) return
            sites = next
            notifyDataSetChanged()
            invalidateTileSizes()
        }

        fun attachGrid(recycler: RecyclerView) {
            grid = recycler
            recycler.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    invalidateTileSizes()
                }
            }
            val preDraw = android.view.ViewTreeObserver.OnPreDrawListener {
                fixTilesBeforeDrawing()
            }
            recycler.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: android.view.View) {
                    v.viewTreeObserver.addOnPreDrawListener(preDraw)
                }

                override fun onViewDetachedFromWindow(v: android.view.View) {
                    if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnPreDrawListener(preDraw)
                }
            })
            if (recycler.isAttachedToWindow) recycler.viewTreeObserver.addOnPreDrawListener(preDraw)
        }

        private fun tileHeight(width: Int): Int {
            val defaultHeight = (width * 0.88f).toInt().coerceAtLeast(1)
            val recycler = grid ?: return defaultHeight
            val gridHeight = if (recycler.measuredHeight > 0) recycler.measuredHeight else recycler.height
            val spans = (recycler.layoutManager as? GridLayoutManager)?.spanCount ?: 4
            val verticalMargins = layoutMargins()
            return IdleSiteTileSize.height(
                defaultHeight = defaultHeight,
                gridHeight = gridHeight,
                topPadding = recycler.paddingTop,
                bottomPadding = recycler.paddingBottom,
                verticalMargins = verticalMargins,
                minHeight = 58.toPx,
                itemCount = sites.size,
                columns = spans
            )
        }

        private fun layoutMargins(): Int = 2.toPx * 2

        private var lastCheckedW = -1
        private var lastCheckedH = -1
        private var lastCheckedCount = -1

        fun invalidateTileSizes() {
            lastCheckedW = -1
            lastCheckedH = -1
            lastCheckedCount = -1
            val recycler = grid ?: return
            for (i in 0 until recycler.childCount) {
                recycler.getChildAt(i).forceLayout()
            }
            recycler.layoutManager?.requestLayout()
            recycler.requestLayout()
        }

        private var skippedDraws = 0

        private fun fixTilesBeforeDrawing(): Boolean {
            val recycler = grid ?: return true
            if (!recycler.isShown || isDragging || recycler.height <= 0) return true
            val w = recycler.width
            val h = recycler.height
            val count = recycler.childCount
            if (w == lastCheckedW && h == lastCheckedH && count == lastCheckedCount) return true
            var mismatch = false
            for (i in 0 until recycler.childCount) {
                val child = recycler.getChildAt(i) as? SquareTileContainer ?: continue
                if (child.width > 0 && child.height != child.expectedHeight(child.width)) {
                    mismatch = true
                    break
                }
            }
            if (mismatch && skippedDraws < 2) {
                skippedDraws++
                invalidateTileSizes()
                return false
            }
            skippedDraws = 0
            if (!mismatch) {
                lastCheckedW = w
                lastCheckedH = h
                lastCheckedCount = count
            }
            return true
        }

        class TileHolder(
            val tileRoot: SquareTileContainer,
            val icon: ImageView,
            val badge: android.widget.TextView,
            val title: android.widget.TextView,
        ) : RecyclerView.ViewHolder(tileRoot) {
            var site: String? = null
            var pulse: android.animation.ObjectAnimator? = null

            fun setWaiting(waiting: Boolean) {
                if (waiting) {
                    if (pulse != null) return
                    pulse = android.animation.ObjectAnimator.ofFloat(tileRoot, android.view.View.ALPHA, 1f, 0.55f).apply {
                        duration = 450L
                        repeatMode = android.animation.ValueAnimator.REVERSE
                        repeatCount = android.animation.ValueAnimator.INFINITE
                        start()
                    }
                } else if (pulse != null) {
                    pulse?.cancel()
                    pulse = null
                    tileRoot.alpha = 1f
                }
            }
        }

        private var waitingSite: String? = null

        fun setWaitingSite(name: String?) {
            waitingSite = name
            val recycler = grid ?: return
            for (index in 0 until recycler.childCount) {
                val holder = recycler.getChildViewHolder(recycler.getChildAt(index)) as? TileHolder ?: continue
                holder.setWaiting(name != null && holder.site == name)
            }
        }

        override fun onViewAttachedToWindow(holder: TileHolder) {
            super.onViewAttachedToWindow(holder)
            holder.setWaiting(waitingSite != null && holder.site == waitingSite)
        }

        override fun onViewDetachedFromWindow(holder: TileHolder) {
            holder.setWaiting(false)
            super.onViewDetachedFromWindow(holder)
        }

        override fun getItemCount(): Int = sites.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TileHolder {
            val ctx = parent.context
            val textColor = ctx.colorFromAttribute(R.attr.textColor)
            val grayColor = ctx.colorFromAttribute(R.attr.grayTextColor)
            val surfaceColor = ctx.colorFromAttribute(R.attr.primaryGrayBackground)
            val borderColor = androidx.core.graphics.ColorUtils.setAlphaComponent(grayColor, 70)

            val tile = SquareTileContainer(ctx) { width -> tileHeight(width) }.apply {
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    val m = 3.toPx
                    val vertical = 2.toPx
                    setMargins(m, vertical, m, vertical)
                }
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10.toPx.toFloat()
                    setColor(surfaceColor)
                    setStroke(1.toPx, borderColor)
                }
                isClickable = true
                isFocusable = true
            }

            val content = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setPadding(2.toPx, 4.toPx, 2.toPx, 4.toPx)
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            val iconBox = android.widget.FrameLayout(ctx).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(26.toPx, 26.toPx)
            }

            val badge = android.widget.TextView(ctx).apply {
                gravity = android.view.Gravity.CENTER
                setTextColor(textColor)
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.BOLD)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(grayColor, 55))
                }
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            val icon = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            iconBox.addView(badge)
            iconBox.addView(icon)
            content.addView(iconBox)

            val title = SingleLineSiteTitle(ctx).apply {
                setTextColor(textColor)
                textSize = 10f
                gravity = android.view.Gravity.CENTER
                setSingleLine(true)
                maxLines = 1
                includeFontPadding = false
                setPadding(0, 0, 0, 0)
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = 2.toPx
                }
            }
            content.addView(title)
            tile.addView(content)
            return TileHolder(tile, icon, badge, title)
        }

        override fun onBindViewHolder(holder: TileHolder, position: Int) {
            val name = sites[position]
            holder.site = name
            holder.setWaiting(waitingSite != null && waitingSite == name)
            val label = siteTitle(name)
            holder.title.text = label
            holder.badge.text = label.firstOrNull()?.uppercase() ?: "?"
            val iconUrl = SiteIcons.of(name)
            if (iconUrl != null) {
                holder.icon.isVisible = true
                SiteIcons.show(holder.icon, iconUrl)
            } else {
                holder.icon.setImageDrawable(null)
                holder.icon.isVisible = false
            }
            holder.tileRoot.setOnTouchListener { v, ev ->
                if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                    SitePreviewCache.preWarmSite(v.context, name)
                }
                false
            }
            holder.tileRoot.setOnClickListener { onSiteClick(name) }
        }
    }

    /** If the current results have thumbnails instead of posters */
    private var isWide = false

    /** How the results are displayed right now */
    private val currentView: ResultView
        get() {
            val provider = onlySite
            // Search is always rows; a single site opens as a 3-column grid
            return if (provider == null && advancedSearch) ResultView.ROWS else ResultView.GRID_3
        }

    /** Every site has its own rows, only the list and a single site show everything below each other */
    private val showAsGrid
        get() = currentView != ResultView.ROWS &&
                (currentView == ResultView.LIST || onlySite != null || !advancedSearch)

    /** Cards next to each other for one site, 0 for a single row */
    private fun columnsOf(isWide: Boolean): Int {
        val perWidth = if (isLandscape()) 2 else 1
        return when (currentView) {
            ResultView.GRID_2 -> 2 * perWidth
            ResultView.GRID_3 -> 3 * perWidth
            ResultView.LARGE -> perWidth
            ResultView.AUTO -> context?.getSpanCount(isWide) ?: 0
            else -> 0
        }
    }

    /** Of the cards that are on screen next */
    private fun coverSize(): Pair<Int, Int>? = when {
        !showAsGrid -> context?.let { ParentItemAdapter.cardSize(it, columnsOf(isWide), isWide) }
        currentView == ResultView.LIST -> 150.toPx to 84.toPx
        else -> gridAdapter?.coverSize
    }

    /** Selects the adapter and columns for the current view */
    private fun applyView() {
        val ctx = context ?: return
        val recycler = binding?.searchAutofitResults ?: return
        val view = currentView
        val perWidth = if (isLandscape()) 2 else 1
        recycler.spanCount = when (view) {
            ResultView.GRID_2 -> 2 * perWidth
            ResultView.GRID_3 -> 3 * perWidth
            ResultView.LARGE, ResultView.LIST -> perWidth
            else -> ctx.getSpanCount(isWide)
        }

        val adapter = if (view == ResultView.LIST) listAdapter else gridAdapter
        if (recycler.adapter !== adapter) {
            recycler.adapter = null
            if (view == ResultView.LIST) recycler.setRecycledViewPool(SearchListAdapter.sharedPool)
            else recycler.setRecycledViewPool(SearchAdapter.sharedPool)
            recycler.adapter = adapter
        }
        // The size of the picture depends on the columns, so everything has to be drawn again
        val shape = listOf(view, isWide, recycler.spanCount)
        if (recycler.tag != shape) {
            recycler.tag = shape
            gridAdapter?.apply {
                isHorizontal = isWide || view == ResultView.LARGE
                notifyItemRangeChanged(0, itemCount)
            }
        }
    }

    /** Puts the results on screen with the current filters */
    private fun render(scrollToTop: Boolean = false) {
        val binding = binding ?: return
        val ctx = context ?: return
        binding.root.removeCallbacks(resultRunnable)
        isRenderPlanned = false
        val filters = searchViewModel.filters
        val isSearching = !binding.mainSearch.query.isNullOrBlank()
        val isLoading = searchViewModel.isLoading

        val order = SourceOrder.sorted(
            results.mapValues { (name, data) -> totalOf(name, data).rank }, isLoading
        )
        val filteredQuality = AppSettings(ctx).ui.filterQuality.get()
        val ordered = order.mapNotNull { name ->
            val data = results[name] ?: return@mapNotNull null
            val list = if (filteredQuality.isEmpty()) data.list
            else data.list.filter { !filteredQuality.contains(it.quality) }
            name to data.copy(list = list)
        }
        fun filtersOf(name: String) = filters.withDefaultsOf(PluginSearchSettings[name])

        val singlesLast = PlusSettings.singleResultsLast && SourceOrder.sort != SourceSort.FASTEST
        renderedSinglesLast = singlesLast
        val singleSites: Set<String> = if (!singlesLast || ordered.size < 2) emptySet() else {
            ordered.filter { (name, data) ->
                val siteFilters = filtersOf(name)
                // Count all filtered results, not only the cards shown while others load
                val count = if (data.list.isNotEmpty() && siteFilters.hidesItems)
                    SearchFilterEngine.apply(data.list, siteFilters).size
                else data.list.size
                count == 1
            }.mapTo(HashSet()) { it.first }
        }
        val shown = if (singleSites.isEmpty()) ordered
        else SourceOrder.withSinglesLast(ordered, true) { if (it.first in singleSites) 1 else 0 }
        val restoredPosition = searchViewModel.restoredPosition.takeIf { results.isNotEmpty() }
        if (restoredPosition != null) searchViewModel.restoredPosition = null
        val scrollTo = if (scrollToTop) 0 else restoredPosition

        fun List<SearchResponse>.isWide() = isNotEmpty() && all { it.type == TvType.NSFW }

        /** Only the first cards until all sites have answered, so that it does not lag */
        fun cardsOf(name: String, all: List<SearchResponse>): List<SearchResponse> {
            val list = SearchFilterEngine.apply(all, filtersOf(name))
            if (!searchViewModel.isShort(name)) return list
            val columns = if (showAsGrid) 0 else columnsOf(list.isWide())
            return list.take(maxOf(FIRST_CARDS, columns * ParentItemAdapter.GRID_ROWS))
        }

        if (isSearching) {
            SitePreviewCache.cancelBackgroundWarm()
            cancelPendingSiteOpen()
        }
        searchViewModel.coverSize = coverSize()
        binding.searchIdleContainer.isVisible = !isSearching
        binding.searchTopColumns.isVisible = !isSearching
        binding.searchTopLength.isVisible = isSearching
        binding.searchTopSort.isVisible = isSearching
        binding.searchMasterRecycler.isVisible = isSearching && !showAsGrid
        binding.searchAutofitResults.isVisible = isSearching && showAsGrid

        val visible: Int
        if (showAsGrid) {
            // Sort again as every site is only sorted by itself
            val list = if (singleSites.isEmpty()) {
                val lists = shown.map { cardsOf(it.first, it.second.list) }
                SearchFilterEngine.apply(SearchFilterEngine.interleave(lists), filters)
            } else {
                // Interleaving would bring the single videos back to the top
                val (single, others) = shown.partition { it.first in singleSites }
                SearchFilterEngine.apply(
                    SearchFilterEngine.interleave(others.map { cardsOf(it.first, it.second.list) }),
                    filters
                ) + SearchFilterEngine.apply(
                    single.flatMap { cardsOf(it.first, it.second.list) }, filters
                )
            }
            visible = list.size
            if (list.isNotEmpty()) isWide = list.isWide()
            applyView()
            val onDone = Runnable {
                this.binding?.searchAutofitResults?.let { list ->
                    val target = if ((scrollToTopOnNextRender || !userScrolledResults) && visible > 0) {
                        scrollToTopOnNextRender = false
                        0
                    } else scrollTo
                    if (target != null) {
                        (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(target, 0)
                            ?: list.scrollToPosition(target)
                    }
                    // What is on screen comes first
                    list.post { loadNextCovers(list) }
                }
            }
            if (currentView == ResultView.LIST) listAdapter?.submitList(list, onDone)
            else gridAdapter?.submitList(list, onDone)
            // Nothing to scroll so nothing would ever load the next page
            if (visible < 12 && filters.hidesItems && autoLoads < 4) {
                if (loadMore()) autoLoads++
            }
        } else {
            val rows = shown.map { (name, data) ->
                val list = cardsOf(name, data.list)
                HomeViewModel.ExpandableHomepageList(
                    HomePageList(name, list, list.isWide()), data.currentPage,
                    data.hasNext || searchViewModel.isShort(name) && data.list.size > list.size
                )
            }.filter { !filtersOf(it.list.name).hidesItems || it.list.list.isNotEmpty() } +
                    // Everybody can see that they were asked too
                    if (isLoading || !isSearching) emptyList()
                    else searchViewModel.sitesWithout().map { it.first }.filter { it !in results }
                        .map { name ->
                            HomeViewModel.ExpandableHomepageList(
                                HomePageList(name, emptyList()), 1, false
                            )
                        }
            visible = rows.sumOf { it.list.list.size }
            rows.filter { it.list.list.isNotEmpty() }.let { filled ->
                if (filled.isNotEmpty()) isWide = filled.all { it.list.isHorizontalImages }
            }
            (binding.searchMasterRecycler.adapter as? ParentItemAdapter)?.columns =
                columnsOf(rows.filter { it.list.list.isNotEmpty() }.let { filled ->
                    filled.isNotEmpty() && filled.all { it.list.isHorizontalImages }
                })
            val parentAdapter = binding.searchMasterRecycler.adapter as? ParentItemAdapter
            parentAdapter?.prepareAllFirstCovers(ctx, rows, 3)
            parentAdapter?.submitList(rows) {
                this@SearchFragment.binding?.searchMasterRecycler?.let { list ->
                    val target = if ((scrollToTopOnNextRender || !userScrolledResults) && visible > 0) {
                        scrollToTopOnNextRender = false
                        0
                    } else scrollTo
                    if (target != null) {
                        (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(target, 0)
                            ?: list.scrollToPosition(target)
                    }
                    list.post { loadNextCovers(list) }
                }
            }
        }
        renderFilterBar(shown, visible, isSearching)
    }

    /** The covers around the screen are already there when they are scrolled to. Called again for
     * every change, but each of them is only loaded once. */
    private fun loadNextCovers(recyclerView: RecyclerView) {
        if (!isLayout(PHONE)) return
        val adapter = recyclerView.adapter
        if (adapter is ParentItemAdapter)
            return adapter.prepareAround(recyclerView, NEXT_SITES, FIRST_CARDS)
        val list = (adapter as? BaseAdapter<*, *>)?.immutableCurrentList ?: return
        val last = (recyclerView.layoutManager as? LinearLayoutManager)
            ?.findLastVisibleItemPosition() ?: return
        // Called for every step of the scrolling
        if (last == preparedAt && list === preparedList) return
        preparedAt = last
        preparedList = list
        Covers.prepareAround(recyclerView, list, NEXT_COVERS) { card ->
            if (adapter is SearchAdapter) adapter.coverSize else SearchListAdapter.coverSize(card)
        }
    }

    private var preparedAt = -1
    private var preparedList: List<*>? = null

    private fun loadMoreIfAtEnd(recyclerView: RecyclerView) {
        val manager = recyclerView.layoutManager as? GridLayoutManager ?: return
        if (manager.findLastVisibleItemPosition() >= manager.itemCount - 1 - manager.spanCount * 2)
            loadMore()
    }

    /** @return if there is more to load */
    private fun loadMore(): Boolean {
        // What is already there comes first
        if (results.keys.toList().count { searchViewModel.openSite(it) } > 0) {
            render()
            return true
        }
        val names = results.filterValues { it.hasNext }.keys
        if (names.isEmpty() || loadingMore) return false
        loadingMore = true
        ioSafe {
            try {
                searchViewModel.expandAll(names)
            } finally {
                main {
                    loadingMore = false
                    // May need another page if the filters hid everything on this one
                    render()
                }
            }
        }
        return true
    }

    private fun changeFilters(filters: SearchFilters) {
        autoLoads = 0
        searchViewModel.setFilters(filters)
        render(scrollToTop = true)
    }

    private class BarChip(
        /** Stays the same when the label changes */
        val key: String,
        val label: String,
        val active: Boolean,
        @androidx.annotation.DrawableRes val iconRes: Int? = null,
        val onClick: (View) -> Unit
    )

    /** Updates the chips that are already there. New ones for every answer of a site would
     * swallow the click, as the chip below the finger is replaced. */
    private fun ChipGroup.setChips(chips: List<BarChip>) {
        val old = children.associateBy { it.getTag(R.id.search_count) as? String }
        val keys = chips.map { it.key }.toSet()
        old.filterKeys { it !in keys }.values.forEach { removeView(it) }
        chips.forEachIndexed { index, data ->
            val chip = old[data.key] as? Chip
                ?: SearchBarChipBinding.inflate(layoutInflater, this, false).root.apply {
                    setTag(R.id.search_count, data.key)
                }
            if (getChildAt(index) !== chip) {
                (chip.parent as? ViewGroup)?.removeView(chip)
                addView(chip, index)
            }
            if (chip.text.toString() != data.label) chip.text = data.label
            chip.isChecked = false
            chip.chipStrokeWidth = 0f
            chip.setTextColor(
                chip.context.colorFromAttribute(
                    if (data.active) R.attr.textColor else R.attr.grayTextColor
                )
            )
            chip.alpha = if (data.active) 1f else 0.72f
            if (data.iconRes != null) {
                chip.setChipIconResource(data.iconRes)
                chip.isChipIconVisible = true
                chip.chipIconSize = 15.toPx.toFloat()
                chip.chipIconTint = chip.textColors
            } else {
                chip.isChipIconVisible = false
            }
            chip.setOnClickListener {
                // Clicking toggles by itself, but only render() decides what is active
                chip.isChecked = data.active
                data.onClick(chip)
            }
        }
    }

    private fun openSources() {
        val act = activity ?: return
        SourcesDialog(
            act, selectedApis.ifEmpty { DataStoreHelper.searchPreferenceProviders }.toSet(),
            selectedSearchTypes.toList(), ::onPluginSettingsChanged,
            note = { name -> results[name]?.let { totalOf(name, it).toString() } },
            noteChanges = SearchTotals.version,
            score = { name -> results[name]?.let { totalOf(name, it).rank } ?: -1L }
        ) { selected, types ->
            DataStoreHelper.searchPreferenceProviders = selected.toList()
            DataStoreHelper.searchPreferenceTags = types
            selectedApis = selected.toMutableSet()
            selectedSearchTypes.clear()
            selectedSearchTypes.addAll(types)
            binding?.let {
                updateChips(it.tvtypesChipsScroll.tvtypesChips, selectedSearchTypes)
            }
            onSitesChanged()
            render()
        }.show()
    }

    private fun renderFilterBar(
        shown: List<Pair<String, ExpandableSearchList>>,
        visible: Int,
        isSearching: Boolean
    ) {
        val bar = binding?.searchFilterBar ?: return
        val filters = searchViewModel.filters
        val found = shown.filter { it.second.list.isNotEmpty() }
        bar.root.isVisible = isSearching && (found.isNotEmpty() || filters.hidesItems ||
                searchViewModel.lastQuery != null)
        if (!bar.root.isVisible) return
        // Do not move anything while it is touched
        if (bar.searchOptionChips.children.any { it.isPressed }) {
            planRender()
            return
        }
        val total = found.map { (name, data) -> totalOf(name, data) }
            .fold(SearchTotals.Count(0)) { sum, next -> sum + next }
        // Also those that are turned off, unless only a few were wanted
        val isEverythingLoaded = PluginManager.loadedOnlinePlugins
        val installed = searchViewModel.installedSites?.takeIf { !isEverythingLoaded }
            ?: (sitesTurnedOff().size + searchViewModel.siteCount)
        if (isEverythingLoaded) searchViewModel.installedSites = installed
        val all = searchViewModel.siteCount.let { if (it * 2 < installed) it else installed }
        val sites = if (all > found.size) "${found.size}/$all" else "${found.size}"
        val count = getString(R.string.search_found, total.copy(isGuess = false).toString(), sites)
        bar.searchCount.setOnClickListener { showSitesWithout() }
        val baseCount = if (visible != total.value) "$count · ${getString(R.string.search_shown, visible)}" else count
        val durMs = searchViewModel.lastSearchDurationMs
        bar.searchCount.text = if (!searchViewModel.isLoading && durMs > 0L) {
            "$baseCount · ${String.format(java.util.Locale.US, "%.1fs", durMs / 1000.0)}"
        } else baseCount

        // Sync top-row Sort & Length button tints
        val activeTint = context?.colorFromAttribute(R.attr.colorPrimary)
        val normalTint = context?.colorFromAttribute(R.attr.textColor)
        val hasLength = filters.minSeconds != null || filters.maxSeconds != null
        binding?.searchTopSort?.imageTintList = android.content.res.ColorStateList.valueOf(
            (if (filters.sort != SearchSort.DEFAULT) activeTint else normalTint) ?: android.graphics.Color.WHITE
        )
        binding?.searchTopLength?.imageTintList = android.content.res.ColorStateList.valueOf(
            (if (hasLength) activeTint else normalTint) ?: android.graphics.Color.WHITE
        )

        val options = ArrayList<BarChip>()
        fun option(
            key: String,
            label: String,
            active: Boolean = false,
            @androidx.annotation.DrawableRes iconRes: Int? = null,
            onClick: (View) -> Unit
        ) {
            options += BarChip(key, label, active, iconRes, onClick)
        }

        // Most sites have none of these, a filter that never does anything is only in the way
        fun anyFound(has: (SearchResponse) -> Boolean) =
            found.any { (_, data) -> data.list.any(has) }

        if (filters.minRating != null || anyFound(SearchFilterEngine::hasRating)) option(
            "rating",
            filters.minRating?.let { "⭐ $it+" } ?: ("⭐ " + getString(R.string.search_rating)),
            filters.minRating != null
        ) { pickRating() }

        if (filters.hideCam || anyFound(SearchFilterEngine::isCam)) option(
            "cam", getString(R.string.search_hide_cam), filters.hideCam
        ) {
            changeFilters(searchViewModel.filters.let { it.copy(hideCam = !it.hideCam) })
        }


        if (filters != SearchFilters()) {
            option("reset", "✕ " + getString(R.string.reset_btn)) { changeFilters(SearchFilters()) }
        }
        bar.searchOptionChips.setChips(options)
        (bar.searchOptionChips.parent as? View)?.isVisible = options.isNotEmpty()
    }

    private fun sitesTurnedOff(): List<String> {
        val searched = searchViewModel.searchedSites
        return context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false).orEmpty()
            .map { it.name }.distinct().filter { it !in searched }
    }

    private fun turnOn(name: String) {
        if (selectedApis.isEmpty()) return
        selectedApis += name
        DataStoreHelper.searchPreferenceProviders = selectedApis.toList()
        onSitesChanged()
    }

    /** Which sites have no videos and why, a touch searches there again */
    private fun showSitesWithout() {
        val activity = activity ?: return
        val sites = searchViewModel.sitesWithout()
        val off = sitesTurnedOff().sortedBy { siteTitle(it).lowercase() }
        if (sites.isEmpty() && off.isEmpty()) return
        val isLoading = searchViewModel.isLoading
        val lines = sites.map { (name, problem) ->
            siteTitle(name) + "\n" + when {
                problem == null && isLoading -> getString(R.string.search_site_waiting)
                problem == null -> getString(R.string.search_site_nothing)
                problem.isBlank() -> getString(R.string.search_site_slow)
                else -> problem.take(120)
            }
        } + off.map { siteTitle(it) + "\n" + getString(R.string.search_site_off) }
        AlertDialog.Builder(activity, R.style.AlertDialogCustom)
            .setTitle(getString(R.string.search_sites_without, lines.size))
            .setItems(lines.toTypedArray()) { _, index ->
                if (index in sites.indices)
                    searchViewModel.searchAgain(sites[index].first, isPatient = true)
                else turnOn(off[index - sites.size])
            }
            .setPositiveButton(R.string.search_sites_again) { _, _ ->
                sites.forEach { searchViewModel.searchAgain(it.first, isPatient = true) }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun totalOf(name: String, data: ExpandableSearchList) =
        SearchTotals.of(
            searchViewModel.lastQuery,
            getApiFromNameNull(name)?.mainUrl ?: KnownSites.addressOf(name), data
        )

    private fun planRender() {
        val root = binding?.root ?: return
        if (isRenderPlanned) return
        isRenderPlanned = true
        // Every row is compared again, so the more there are the less often
        root.postDelayed(resultRunnable, if (results.size > 10) 600 else 250)
    }

    /** Searches again, so the seconds of the sites can be compared */
    private fun switchFilters() {
        val isUnfiltered = !SearchFilters.isUnfiltered
        SearchFilters.isUnfiltered = isUnfiltered
        if (isUnfiltered) searchViewModel.setFilters(SearchFilters())
        val query = searchViewModel.lastQuery
        ioSafe {
            PluginExtras.useFilters(!isUnfiltered)
            activity?.runOnUiThread { if (binding != null) search(query) }
        }
    }

    private fun pickView() {
        val provider = onlySite
        val views = ResultView.entries.filter {
            it != ResultView.ROWS || (provider == null && advancedSearch)
        }
        pick(views.map { getString(it.label) }, views.indexOf(currentView), R.string.search_view) {
            if (provider == null) PluginSearchSettings.viewForAll = views[it]
            else PluginSearchSettings[provider] =
                PluginSearchSettings[provider].copy(view = views[it])
            autoLoads = 0
            render(scrollToTop = true)
        }
    }

    private fun onPluginSettingsChanged(name: String, old: PluginSearchSettings) {
        val new = PluginSearchSettings[name]
        // How it looks does not change what is found
        val isSameSearch = old.copy(
            view = new.view, randomOnHome = new.randomOnHome
        ) == new
        if (!isSameSearch) searchViewModel.searchAgain(name)
        render(scrollToTop = true)
    }

    private fun pick(names: List<String>, selected: Int, title: Int, onPick: (Int) -> Unit) {
        val act = activity ?: return
        CompactSortDialog.showOptions(act, getString(title), names, selected, null, onPick)
    }

    private fun pickSort(anchor: View? = null) {
        val act = activity ?: return
        CompactSortDialog.show(act, searchViewModel.filters.sort, anchor) { picked ->
            changeFilters(searchViewModel.filters.copy(sort = picked))
        }
    }

    private fun pickLength(anchor: View? = null) {
        val filters = searchViewModel.filters
        SearchFilterSheets.pickLength(
            activity ?: return, filters.minSeconds, filters.maxSeconds, anchor
        ) { min, max ->
            changeFilters(searchViewModel.filters.copy(minSeconds = min, maxSeconds = max))
        }
    }

    private fun pickRating() {
        val ratings = listOf(null, 5, 6, 7, 8, 9)
        pick(
            ratings.map { rating -> rating?.let { "$it+" } ?: getString(R.string.search_any) },
            ratings.indexOf(searchViewModel.filters.minRating),
            R.string.search_rating
        ) { changeFilters(searchViewModel.filters.copy(minRating = ratings[it])) }
    }

    private fun pickGenres() {
        val sites = results
        val categories = sites.keys.flatMap {
            (getApiFromNameNull(it) as? SiteFilterProvider)?.siteCategories.orEmpty()
        }
        val selected = searchViewModel.filters.genres
        val found = SearchFilterEngine.genresOf(sites.values.flatMap { it.list }, categories)
        // Keep what is selected even if no current result has it, otherwise it can't be removed
        val genres = found + (selected - found.map { it.first }.toSet()).map { it to it }
        if (genres.isEmpty()) {
            showToast(R.string.search_no_genres)
            return
        }
        SearchFilterSheets.pickGenres(activity ?: return, genres, selected) { picked ->
            changeFilters(searchViewModel.filters.copy(genres = picked))
        }
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = isLandscape(),
            padLeft = isLayout(TV or EMULATOR)
        )

        // Fix grid
        currentSpan = view.context.getSpanCount()
        applyView()
        HomeFragment.configEvent.invoke()
    }

    override fun onBindingCreated(
        binding: FragmentSearchBinding,
        savedInstanceState: Bundle?
    ) {
        // The tab is drawn at once. Waiting for its covers held the previous tab on screen.
        // Otherwise they are there for a moment, in the place of the filters
        if (isLayout(PHONE)) binding.tvtypesChipsScroll.root.isVisible = false
        reloadRepos()
        binding.apply {
            val adapter =
                SearchAdapter(
                    searchAutofitResults,
                ) { callback ->
                    SearchHelper.handleSearchClickCallback(callback, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.SEARCH)
                }

            searchRoot.findViewById<TextView>(androidx.appcompat.R.id.search_src_text)?.tag =
                "tv_no_focus_tag"
            gridAdapter = adapter
            listAdapter = SearchListAdapter { callback ->
                SearchHelper.handleSearchClickCallback(callback, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.SEARCH)
            }
            applyView()
            searchLoadingBar.alpha = 0f
        }

        // The keyboard already has this on phones
        binding.voiceSearch.isVisible = !isLayout(PHONE)
        binding.voiceSearch.setOnClickListener { searchView ->
            searchView?.context?.let { ctx ->
                try {
                    if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                        showToast(R.string.speech_recognition_unavailable)
                    } else {
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                            )
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                            putExtra(
                                RecognizerIntent.EXTRA_PROMPT,
                                ctx.getString(R.string.begin_speaking)
                            )
                        }
                        speechRecognizerLauncher.launch(intent)
                    }
                } catch (_: Throwable) {
                    // launch may throw
                    showToast(R.string.speech_recognition_unavailable)
                }
            }
        }

        val searchExitIcon =
            binding.mainSearch.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)

        val searchSrcTextView =
            binding.mainSearch.findViewById<TextView>(androidx.appcompat.R.id.search_src_text)
        var searchFieldTouchedAfterClear = false
        searchSrcTextView?.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                searchFieldTouchedAfterClear = true
            }
            false
        }
        searchExitIcon?.setOnClickListener {
            val searchView = binding.mainSearch
            searchFieldTouchedAfterClear = false
            val wasEmpty = searchView.query.isNullOrEmpty()
            searchView.setQuery("", false)
            if (wasEmpty) {
                searchViewModel.clearSearch()
                refreshIdleSiteTiles()
            }
            searchViewModel.clearSuggestions()
            binding.apply {
                searchIdleContainer.isVisible = true
                searchTopColumns.isVisible = true
                searchTopLength.isVisible = false
                searchTopSort.isVisible = false
                searchHistoryRecycler.isVisible =
                    searchViewModel.currentHistory.value?.isNotEmpty() == true
                searchMasterRecycler.isVisible = false
                searchAutofitResults.isVisible = false
                searchFilterBar.root.isVisible = false
                searchSuggestionsRecycler.isVisible = false
            }

            fun dismissSearchInput() {
                binding.root.isFocusable = true
                binding.root.isFocusableInTouchMode = true
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    binding.root.defaultFocusHighlightEnabled = false
                }
                binding.root.requestFocus()
                searchView.clearFocus()
                searchSrcTextView?.clearFocus()
                if (!binding.root.isFocused) binding.root.requestFocus()
                hideKeyboard(searchView)
            }

            dismissSearchInput()
            searchView.post {
                if (this@SearchFragment.binding === binding &&
                    !searchFieldTouchedAfterClear && searchView.query.isNullOrEmpty()
                ) {
                    dismissSearchInput()
                }
            }
        }

        selectedApis = DataStoreHelper.searchPreferenceProviders.toMutableSet()

        binding.searchFilter.setOnClickListener { openSources() }
        binding.searchTopSort.setOnClickListener { pickSort(it) }
        binding.searchTopLength.setOnClickListener { pickLength(it) }

        val settingsManager = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }
        val isAdvancedSearch = settingsManager?.getBoolean("advanced_search", true) ?: true
        val isSearchSuggestionsEnabled = settingsManager?.getBoolean("search_suggestions_enabled", false) ?: false

        selectedSearchTypes = DataStoreHelper.searchPreferenceTags.toMutableList()

        if (!isLayout(PHONE)) {
            binding.searchFilter.isFocusable = true
            binding.searchFilter.isFocusableInTouchMode = true
        }

        // Hide suggestions when search view loses focus (phone only)
        if (isLayout(PHONE)) {
            binding.mainSearch.setOnQueryTextFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    searchViewModel.clearSuggestions()
                }
            }
        }


        binding.mainSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                search(query)
                searchViewModel.clearSuggestions()

                binding.mainSearch.let {
                    hideKeyboard(it)
                }

                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                //searchViewModel.quickSearch(newText)
                val showHistory = newText.isBlank()
                if (showHistory) {
                    searchViewModel.clearSearch()
                    searchViewModel.updateHistory()
                    searchViewModel.clearSuggestions()
                } else {
                    if (newText.length == 2 && !isRestoringText)
                        searchViewModel.connect(activeProviders())
                    // Fetch suggestions when user is typing (if enabled)
                    if (isSearchSuggestionsEnabled && !isRestoringText) {
                        searchViewModel.fetchSuggestions(newText)
                    }
                }
                binding.apply {
                    searchIdleContainer.isVisible = showHistory
                    searchTopColumns.isVisible = showHistory
                    searchTopLength.isVisible = !showHistory
                    searchTopSort.isVisible = !showHistory
                    searchHistoryRecycler.isVisible = showHistory && (searchViewModel.currentHistory.value?.isNotEmpty() == true)
                    searchMasterRecycler.isVisible = !showHistory && !showAsGrid
                    searchAutofitResults.isVisible = !showHistory && showAsGrid
                    if (showHistory) {
                        searchFilterBar.root.isVisible = false
                        refreshIdleSiteTiles()
                    }
                    // Hide suggestions when showing history or showing search results
                    searchSuggestionsRecycler.isVisible =
                        !showHistory && isSearchSuggestionsEnabled && !isRestoringText
                }

                return true
            }
        })

        observe(searchViewModel.searchResponse) {
            when (it) {
                is Resource.Success -> {
                    // The results themselves are shown by render()
                    searchExitIcon?.alpha = 1f
                    binding.searchLoadingBar.alpha = 0f
                }

                is Resource.Failure -> {
                    // Toast.makeText(activity, "Server error", Toast.LENGTH_LONG).show()
                    searchExitIcon?.alpha = 1f
                    binding.searchLoadingBar.alpha = 0f
                }

                is Resource.Loading -> {
                    searchExitIcon?.alpha = 0f
                    binding.searchLoadingBar.alpha = 1f
                }
            }
        }

        isRenderPlanned = false
        searchViewModel.findMeta = true
        searchViewModel.coverSize = coverSize()
        context?.applicationContext?.let { searchViewModel.restore(it) }
        advancedSearch = isAdvancedSearch
        var isFirst = true
        observe(searchViewModel.currentSearch) { list ->
            // The page opens with everything on it, also while the sites still answer
            val isOpening = isFirst
            isFirst = false
            val wasEmpty = results.isEmpty()
            results = list
            // Opened again, either from another page or after a restart of the app
            val query = searchViewModel.lastQuery
            if (query != null && list.isNotEmpty() && binding.mainSearch.query.isNullOrBlank()) {
                isRestoringText = true
                binding.mainSearch.setQuery(query, false)
                isRestoringText = false
                render()
            } else if (isOpening || list.isEmpty() || wasEmpty || !searchViewModel.isLoading) render()
            else planRender()
        }

        // Sorting while the length of the videos are still coming in, do not move the
        // cards around more often than needed
        observe(searchViewModel.metaUpdated) {
            if (!searchViewModel.filters.dependsOnMeta &&
                results.keys.all { PluginSearchSettings[it].sort == SearchSort.DEFAULT }
            ) return@observe
            binding.root.removeCallbacks(renderRunnable)
            binding.root.postDelayed(renderRunnable, 1500)
        }

        searchViewModel.isScrolling = false
        binding.searchMasterRecycler.addOnScrollListener(scrollListener)
        binding.searchMasterRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) loadNextCovers(recyclerView)
            }
        })
        binding.searchAutofitResults.addOnScrollListener(scrollListener)
        binding.searchAutofitResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) loadNextCovers(recyclerView)
                if (dy > 0) loadMoreIfAtEnd(recyclerView)
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) loadMoreIfAtEnd(recyclerView)
            }
        })

        /*main_search.setOnQueryTextFocusChangeListener { _, b ->
            if (b) {
                // https://stackoverflow.com/questions/12022715/unable-to-show-keyboard-automatically-in-the-searchview
                showInputMethod(view.findFocus())
            }
        }*/
        //main_search.onActionViewExpanded()*/

        val masterAdapter =
            ParentItemAdapter(id = "masterAdapter".hashCode(), { callback ->
                SearchHelper.handleSearchClickCallback(callback, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.SEARCH)
            }, { row ->
                val name = row.list.name
                searchViewModel.openSite(name)
                val data = results[name]
                // There is nothing to open, so it is asked once more
                if (data == null) {
                    showToast(R.string.search_site_waiting)
                    return@ParentItemAdapter searchViewModel.searchAgain(name, isPatient = true)
                }
                activity?.let { act ->
                    PluginSiteBrowserDialog.open(
                        act,
                        name,
                        searchViewModel.lastQuery.orEmpty(),
                        data,
                        searchViewModel.filters,
                        searchViewModel.currentSearch
                    ) { n -> searchViewModel.expandAndReturn(n) }
                }
            }, icon = { SiteIcons.of(it.list.name) }, expandCallback = { name ->
                if (searchViewModel.openSite(name)) binding.root.post { render() }
                else ioSafe { searchViewModel.expandAndReturn(name) }
            }, title = { row ->
                val name = row.list.name
                val data = results[name]
                val filters = searchViewModel.filters.withDefaultsOf(PluginSearchSettings[name])
                val count = if (data == null)
                    SearchTotals.Count(row.list.list.size, hasMore = row.hasNext)
                else totalOf(name, data)
                val problem = if (data == null) searchViewModel.problemOf(name) else null
                val seconds = SiteSpeed.lastOf(name)?.let { " · $it" }.orEmpty()
                "$name ($count)$seconds" + when {
                    problem == null -> ""
                    problem.isBlank() -> " · " + getString(R.string.search_site_slow)
                    else -> " · " + getString(R.string.search_site_failed)
                }
            }, settingsCallback = { row ->
                activity?.let {
                    PluginSearchDialog.open(it, row.list.name, ::onPluginSettingsChanged)
                }
            })

        observe(HiddenVideos.version) { searchViewModel.showAgain() }
        observe(SearchTotals.version) {
            binding.root.removeCallbacks(totalsRunnable)
            binding.root.postDelayed(totalsRunnable, 500)
        }

        val historyAdapter = SearchHistoryAdaptor(PlusSettings.compactHistory) { click ->
            val searchItem = click.item
            when (click.clickAction) {
                SEARCH_HISTORY_OPEN -> {
                    if (searchItem == null) return@SearchHistoryAdaptor
                    searchViewModel.clearSearch()
                    if (searchItem.type.isNotEmpty())
                        updateChips(
                            binding.tvtypesChipsScroll.tvtypesChips,
                            searchItem.type.toMutableList()
                        )
                    binding.mainSearch.setQuery(searchItem.searchText, true)
                }

                SEARCH_HISTORY_REMOVE -> {
                    if (searchItem == null) return@SearchHistoryAdaptor
                    removeKey("$currentAccount/$SEARCH_HISTORY_KEY", searchItem.key)
                    searchViewModel.updateHistory()
                }

                SEARCH_HISTORY_PIN -> {
                    if (searchItem == null) return@SearchHistoryAdaptor
                    val nowPinned = PlusSettings.togglePinnedSearch(searchItem.searchText)
                    com.lagradost.cloudstream3.CommonActivity.showToast(
                        if (nowPinned) R.string.search_history_pinned else R.string.search_history_unpinned,
                        android.widget.Toast.LENGTH_SHORT
                    )
                    searchViewModel.updateHistory()
                }

                SEARCH_HISTORY_CLEAR -> {
                    // Show confirmation dialog (from footer button)
                    activity?.let { ctx ->
                        val builder: AlertDialog.Builder = AlertDialog.Builder(ctx, R.style.AlertDialogCustom)
                        val dialogClickListener =
                            DialogInterface.OnClickListener { _, which ->
                                when (which) {
                                    DialogInterface.BUTTON_POSITIVE -> {
                                        removeKeys("$currentAccount/$SEARCH_HISTORY_KEY")
                                        searchViewModel.updateHistory()
                                    }

                                    DialogInterface.BUTTON_NEGATIVE -> {
                                    }
                                }
                            }

                        try {
                            builder.setTitle(R.string.clear_history).setMessage(
                                ctx.getString(R.string.delete_message).format(
                                    ctx.getString(R.string.history)
                                )
                            )
                                .setPositiveButton(R.string.sort_clear, dialogClickListener)
                                .setNegativeButton(R.string.cancel, dialogClickListener)
                                .show().setDefaultFocus()
                        } catch (e: Exception) {
                            logError(e)
                        }
                    }
                }

                else -> {
                    // wth are you doing???
                }
            }
        }

        val suggestionAdapter = SearchSuggestionAdapter { callback ->
            when (callback.clickAction) {
                SEARCH_SUGGESTION_CLICK -> {
                    // Search directly
                    binding.mainSearch.setQuery(callback.suggestion, true)
                    searchViewModel.clearSuggestions()
                }
                SEARCH_SUGGESTION_FILL -> {
                    // Fill the search box without searching
                    binding.mainSearch.setQuery(callback.suggestion, false)
                }
                SEARCH_SUGGESTION_CLEAR -> {
                    // Clear suggestions (from footer button)
                    searchViewModel.clearSuggestions()
                }
            }
        }

        binding.apply {
            searchHistoryRecycler.adapter = historyAdapter
            if (PlusSettings.compactHistory) {
                searchHistoryRecycler.layoutManager = historyAdapter.layoutManager(root.context)
            } else {
                searchHistoryRecycler.setLinearListLayout(isHorizontal = false, nextRight = FOCUS_SELF)
            }
            //searchHistoryRecycler.layoutManager = GridLayoutManager(context, 1)

            // Setup idle square site tiles grid (default 4 columns, persisted in PlusSettings.searchIdleColumns)
            val idleColumns = PlusSettings.searchIdleColumns
            val siteTilesAdapter = IdleSiteTilesAdapter { siteName -> openIdleSite(siteName) }
            idleSiteTilesAdapter = siteTilesAdapter
            searchSitesGrid.itemAnimator = null
            searchSitesGrid.clipToPadding = false
            searchSitesGrid.layoutManager = GridLayoutManager(root.context, idleColumns)
            siteTilesAdapter.attachGrid(searchSitesGrid)
            searchSitesGrid.adapter = siteTilesAdapter
            fun saveSiteOrder() {
                PlusSettings.searchIdleSiteOrder = IdleSiteOrder.save(
                    siteTilesAdapter.currentSites,
                    PlusSettings.searchIdleSiteOrder
                )
                if (binding != null) {
                    SitePreviewCache.preWarmTopSites(root.context, siteTilesAdapter.currentSites)
                }
            }

            val idleGrid = searchSitesGrid
            var draggedHolder: RecyclerView.ViewHolder? = null
            ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                        ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
                0
            ) {
                override fun isLongPressDragEnabled(): Boolean = true

                override fun isItemViewSwipeEnabled(): Boolean = false

                override fun onMove(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder
                ): Boolean = siteTilesAdapter.moveSite(
                    viewHolder.bindingAdapterPosition,
                    target.bindingAdapterPosition
                )

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

                override fun onSelectedChanged(
                    viewHolder: RecyclerView.ViewHolder?,
                    actionState: Int
                ) {
                    super.onSelectedChanged(viewHolder, actionState)
                    if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                        cancelPendingSiteOpen()
                        draggedHolder = viewHolder
                        siteTilesAdapter.isDragging = true
                        idleGrid.itemAnimator = DefaultItemAnimator().apply {
                            supportsChangeAnimations = false
                            moveDuration = 150L
                        }
                        viewHolder.itemView.animate().cancel()
                        viewHolder.itemView.scaleX = 1.06f
                        viewHolder.itemView.scaleY = 1.06f
                        viewHolder.itemView.alpha = 0.9f
                    } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE &&
                        siteTilesAdapter.isDragging
                    ) {
                        // Save as soon as the tile is released, before the drop animation ends
                        saveSiteOrder()
                    }
                }

                override fun clearView(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder
                ) {
                    super.clearView(recyclerView, viewHolder)
                    viewHolder.itemView.apply {
                        scaleX = 1f
                        scaleY = 1f
                        alpha = 1f
                    }
                    saveSiteOrder()
                    if (draggedHolder === viewHolder) {
                        draggedHolder = null
                        siteTilesAdapter.isDragging = false
                        recyclerView.postDelayed({
                            if (!siteTilesAdapter.isDragging) {
                                if (siteTilesAdapter.refreshPending) {
                                    siteTilesAdapter.refreshPending = false
                                    if (this@SearchFragment.binding?.searchSitesGrid === recyclerView) {
                                        refreshIdleSiteTiles()
                                    }
                                }
                                recyclerView.itemAnimator = null
                            }
                        }, 160L)
                    }
                }
            }).attachToRecyclerView(idleGrid)

            searchSitesGrid.post { applyIdleSitesBottomPadding() }
            refreshIdleSiteTiles()

            searchTopColumns.setOnClickListener { anchor ->
                val act = activity ?: return@setOnClickListener
                val choices = (2..6).toList()
                val labels = choices.map { n ->
                    resources.getQuantityString(R.plurals.source_columns, n, n)
                }
                val current = PlusSettings.searchIdleColumns
                CompactSortDialog.showOptions(
                    act,
                    getString(R.string.source_columns_description, current),
                    labels,
                    choices.indexOf(current).coerceAtLeast(0),
                    anchor
                ) { idx ->
                    val picked = choices.getOrElse(idx) { 4 }
                    PlusSettings.searchIdleColumns = picked
                    (binding.searchSitesGrid.layoutManager as? GridLayoutManager)?.spanCount = picked
                    siteTilesAdapter.invalidateTileSizes()
                    binding.searchSitesGrid.scrollToPosition(0)
                }
            }
            val initiallySearching = !mainSearch.query.isNullOrBlank()
            searchIdleContainer.isVisible = !initiallySearching
            searchTopColumns.isVisible = !initiallySearching
            searchTopLength.isVisible = initiallySearching
            searchTopSort.isVisible = initiallySearching

            // Setup suggestions RecyclerView
            searchSuggestionsRecycler.adapter = suggestionAdapter
            searchSuggestionsRecycler.layoutManager = LinearLayoutManager(context)

            searchMasterRecycler.setRecycledViewPool(ParentItemAdapter.sharedPool)
            searchMasterRecycler.itemAnimator = null
            searchAutofitResults.itemAnimator = null
            searchMasterRecycler.adapter = masterAdapter
            if (isLayout(PHONE)) {
                searchMasterRecycler.itemAnimator = null
                // Changes would blink
                searchAutofitResults.itemAnimator = null
                searchHistoryRecycler.itemAnimator = null
                searchMasterRecycler.setHasFixedSize(true)
                searchAutofitResults.setHasFixedSize(true)
                searchAutofitResults.setItemViewCacheSize(16)
                searchAutofitResults.layoutManager?.isItemPrefetchEnabled = true
                searchAutofitResults.itemAnimator = null
                // Going back a bit does not have to fill the rows again
                searchMasterRecycler.setItemViewCacheSize(READY_ROWS.coerceAtLeast(16))
            }
            //searchMasterRecycler.setLinearListLayout(isHorizontal = false, nextRight = FOCUS_SELF)

            searchMasterRecycler.layoutManager = GridLayoutManager(context, 1).apply {
                isItemPrefetchEnabled = true
                initialPrefetchItemCount = 6
            }

            // Automatically search the specified query, this allows the app search to launch from intent
            openQuery(this, savedInstanceState)
        }

        observe(searchViewModel.currentHistory) { list ->
            (binding.searchHistoryRecycler.adapter as? SearchHistoryAdaptor?)?.submitList(list)
            binding.searchHistoryRecycler.isVisible = binding.mainSearch.query.isNullOrBlank() && list.isNotEmpty()
            // Scroll to top to show newest items (list is sorted by newest first)
            if (list.isNotEmpty()) {
                binding.searchHistoryRecycler.scrollToPosition(0)
            }
        }

        // Observe search suggestions
        observe(searchViewModel.searchSuggestions) { suggestions ->
            val hasSuggestions = suggestions.isNotEmpty()
            binding.searchSuggestionsRecycler.isVisible = hasSuggestions
            (binding.searchSuggestionsRecycler.adapter as? SearchSuggestionAdapter?)?.submitList(suggestions)

            // On non-phone layouts, redirect focus and handle back button
            if (!isLayout(PHONE)) {
                if (hasSuggestions) {
                    binding.tvtypesChipsScroll.tvtypesChips.root.nextFocusDownId = R.id.search_suggestions_recycler
                    // Attach back button callback to clear suggestions
                    activity?.attachBackPressedCallback("SearchFragment") {
                        searchViewModel.clearSuggestions()
                    }
                } else {
                    // Reset to default focus target (history)
                    binding.tvtypesChipsScroll.tvtypesChips.root.nextFocusDownId = R.id.search_history_recycler
                    // Detach back button callback when no suggestions
                    activity?.detachBackPressedCallback("SearchFragment")
                }
            }
        }

        searchViewModel.updateHistory()
    }
}

internal object IdleSiteOrder {
    private fun decode(value: String): List<String> =
        value.split("\n").filter { it.isNotEmpty() }.distinct()

    /** Saved tiles keep their order; sites not seen before follow in their default order. */
    fun sort(names: List<String>, saved: String): List<String> {
        val order = decode(saved)
        if (order.isEmpty()) return names
        val index = order.withIndex().associate { (i, name) -> name to i }
        return names.sortedBy { index[it] ?: Int.MAX_VALUE }
    }

    /** Remember hidden sites too, so enabling them again restores their previous place. */
    fun save(visible: List<String>, previous: String): String {
        val current = visible.distinct()
        val visibleSet = current.toSet()
        val iterator = current.iterator()
        val result = ArrayList<String>()
        for (name in decode(previous)) {
            if (name in visibleSet) {
                if (iterator.hasNext()) result.add(iterator.next())
            } else {
                result.add(name)
            }
        }
        while (iterator.hasNext()) result.add(iterator.next())
        return result.joinToString("\n")
    }
}
