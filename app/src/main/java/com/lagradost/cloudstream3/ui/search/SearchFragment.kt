package com.lagradost.cloudstream3.ui.search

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
import androidx.recyclerview.widget.GridLayoutManager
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
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showMultiDialog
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
import com.lagradost.cloudstream3.utils.AppContextUtils.filterSearchResultByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.ownHide
import com.lagradost.cloudstream3.utils.AppContextUtils.ownShow
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import java.util.Locale
import java.util.Calendar

class SearchFragment : BaseFragment<FragmentSearchBinding>(
    BaseFragment.BindingCreator.Bind(FragmentSearchBinding::bind)
) {
    companion object {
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
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        )
        bottomSheetDialog?.ownShow()
        return super.onCreateView(inflater, container, savedInstanceState)
    }

    override fun onDestroyView() {
        gridAdapter = null
        listAdapter = null
        hideKeyboard()
        bottomSheetDialog?.ownHide()
        activity?.detachBackPressedCallback("SearchFragment")
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        searchViewModel.clearSuggestions()
        afterPluginsLoadedEvent += ::reloadRepos
        SearchMetaStore.loader = searchViewModel::requestMeta
    }

    override fun onStop() {
        super.onStop()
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

    fun search(query: String?) {
        if (query == null) return
        searchViewModel.clearSuggestions()
        autoLoads = 0
        // don't resume state from prev search
        (binding?.searchMasterRecycler?.adapter as? BaseAdapter<*, *>)?.clearState()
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

        return notFilteredBySelectedTypes.filter { (_, types) ->
            // There is no chip for NSFW, these are only selected by site
            types?.any { selectedSearchTypes.contains(it) || it == TvType.NSFW } == true
        }.ifEmpty { notFilteredBySelectedTypes }.map { it.first }.toSet()
    }

    // Null if defined as a variable
    // This needs to be run after view created

    private fun reloadRepos(success: Boolean = false) = main {
        searchViewModel.reloadRepos()
        context?.filterProviderByPreferredMedia()?.let { validAPIs ->
            val types = validAPIs.flatMap { api -> api.supportedTypes }.distinct() - TvType.NSFW
            binding?.tvtypesChipsScroll?.root?.isVisible = types.isNotEmpty()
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

    /** What every site has answered so far, without any filters */
    private var results: Map<String, ExpandableSearchList> = emptyMap()

    /** Only show this site, null for all */
    private var selectedProvider: String?
        get() = searchViewModel.selectedSite
        set(value) {
            searchViewModel.selectedSite = value
        }

    /** The text is set by us and not by typing */
    private var isRestoringText = false

    /** The sites answer all at once, drawing every answer would make the buttons lag */
    private var isRenderPlanned = false
    private val resultRunnable = Runnable {
        isRenderPlanned = false
        render()
    }

    private var advancedSearch = true
    private var loadingMore = false

    /** Pages loaded in a row because the filters left too little to scroll */
    private var autoLoads = 0
    private val renderRunnable = Runnable { render() }

    private var gridAdapter: SearchAdapter? = null
    private var listAdapter: SearchListAdapter? = null

    /** If the current results have thumbnails instead of posters */
    private var isWide = false

    /** How the results are displayed right now */
    private val currentView: ResultView
        get() {
            val forAll = PluginSearchSettings.viewForAll
            val provider = selectedProvider
            return when {
                provider != null -> PluginSearchSettings[provider].view ?: forAll
                else -> forAll
            }.let {
                // Rows need more than one site
                val canHaveRows = provider == null && advancedSearch
                if (it == ResultView.ROWS && !canHaveRows) ResultView.AUTO else it
            }
        }

    private val showAsGrid get() = currentView != ResultView.ROWS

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

    private fun visibleSites(): Map<String, ExpandableSearchList> =
        selectedProvider?.let { name -> results.filterKeys { it == name } } ?: results

    /** Puts the results on screen with the current filters */
    private fun render(scrollToTop: Boolean = false) {
        val binding = binding ?: return
        val ctx = context ?: return
        val filters = searchViewModel.filters
        val isSearching = !binding.mainSearch.query.isNullOrBlank()
        val isLoading = searchViewModel.isLoading
        if (!isLoading && results.isNotEmpty() && selectedProvider !in results)
            selectedProvider = null

        val order = SourceOrder.sorted(results.mapValues { it.value.list.size }, isLoading)
        val shown = order.mapNotNull { name ->
            val data = results[name] ?: return@mapNotNull null
            name to data.copy(list = ctx.filterSearchResultByFilmQuality(data.list))
        }
        val restoredPosition = searchViewModel.restoredPosition.takeIf { results.isNotEmpty() }
        if (restoredPosition != null) searchViewModel.restoredPosition = null
        val scrollTo = if (scrollToTop) 0 else restoredPosition

        fun List<SearchResponse>.isWide() = isNotEmpty() && all { it.type == TvType.NSFW }

        fun filtersOf(name: String) = filters.withDefaultsOf(PluginSearchSettings[name])

        binding.searchMasterRecycler.isVisible = isSearching && !showAsGrid
        binding.searchAutofitResults.isVisible = isSearching && showAsGrid

        val visible: Int
        if (showAsGrid) {
            val lists = shown.filter { selectedProvider == null || it.first == selectedProvider }
                .map { SearchFilterEngine.apply(it.second.list, filtersOf(it.first)) }
            // Sort again as every site is only sorted by itself
            val list = SearchFilterEngine.apply(SearchFilterEngine.interleave(lists), filters)
            visible = list.size
            if (list.isNotEmpty()) isWide = list.isWide()
            applyView()
            val onDone = Runnable {
                if (scrollTo != null) this.binding?.searchAutofitResults?.scrollToPosition(scrollTo)
            }
            if (currentView == ResultView.LIST) listAdapter?.submitList(list, onDone)
            else gridAdapter?.submitList(list, onDone)
            // Nothing to scroll so nothing would ever load the next page
            if (visible < 12 && filters.hidesItems && autoLoads < 4) {
                if (loadMore()) autoLoads++
            }
        } else {
            val rows = shown.map { (name, data) ->
                val list = SearchFilterEngine.apply(data.list, filtersOf(name))
                HomeViewModel.ExpandableHomepageList(
                    HomePageList(name, list, list.isWide()), data.currentPage, data.hasNext
                )
            }.filter { !filters.hidesItems || it.list.list.isNotEmpty() }
            visible = rows.sumOf { it.list.list.size }
            (binding.searchMasterRecycler.adapter as? ParentItemAdapter)?.submitList(rows) {
                if (scrollTo != null) this@SearchFragment.binding?.searchMasterRecycler
                    ?.scrollToPosition(scrollTo)
            }
        }
        renderFilterBar(shown, visible, isSearching)
    }

    private fun loadMoreIfAtEnd(recyclerView: RecyclerView) {
        val manager = recyclerView.layoutManager as? GridLayoutManager ?: return
        if (manager.findLastVisibleItemPosition() >= manager.itemCount - 1 - manager.spanCount * 2)
            loadMore()
    }

    /** @return if there is more to load */
    private fun loadMore(): Boolean {
        val names = visibleSites().filterValues { it.hasNext }.keys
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
        /** Displays a small button inside of the chip */
        val onSettings: (() -> Unit)? = null,
        val onClick: () -> Unit
    )

    /** Updates the chips that are already there. New ones for every answer of a site would
     * swallow the click, as the chip below the finger is replaced. */
    private fun ChipGroup.setChips(chips: List<BarChip>, isSmall: Boolean = false) {
        val old = children.associateBy { it.getTag(R.id.search_count) as? String }
        val keys = chips.map { it.key }.toSet()
        old.filterKeys { it !in keys }.values.forEach { removeView(it) }
        chips.forEachIndexed { index, data ->
            val chip = old[data.key] as? Chip
                ?: SearchFilterChipBinding.inflate(layoutInflater, this, false).root.apply {
                    setTag(R.id.search_count, data.key)
                    if (isSmall) {
                        textSize = 12f
                        chipMinHeight = 26.toPx.toFloat()
                        chipStartPadding = 4.toPx.toFloat()
                        chipEndPadding = 4.toPx.toFloat()
                        textStartPadding = 4.toPx.toFloat()
                        textEndPadding = 3.toPx.toFloat()
                        closeIconStartPadding = 0f
                        closeIconEndPadding = 2.toPx.toFloat()
                    }
                    if (data.onSettings != null) {
                        isCloseIconVisible = true
                        setCloseIconResource(R.drawable.ic_outline_settings_24)
                        closeIconTint = textColors
                        closeIconSize = (if (isSmall) 14 else 20).toPx.toFloat()
                        closeIconContentDescription = getString(R.string.plugin_search_settings)
                    }
                }
            if (getChildAt(index) !== chip) {
                (chip.parent as? ViewGroup)?.removeView(chip)
                addView(chip, index)
            }
            if (chip.text.toString() != data.label) chip.text = data.label
            chip.isChecked = data.active
            chip.setOnClickListener {
                // Clicking toggles by itself, but only render() decides what is active
                chip.isChecked = data.active
                data.onClick()
            }
            data.onSettings?.let { onSettings ->
                chip.setOnCloseIconClickListener { onSettings() }
                chip.setOnLongClickListener {
                    onSettings()
                    true
                }
            }
        }
    }

    private fun openSources() {
        val act = activity ?: return
        SourcesDialog(
            act, selectedApis.ifEmpty { DataStoreHelper.searchPreferenceProviders }.toSet(),
            selectedSearchTypes.toList(), ::onPluginSettingsChanged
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
        if ((bar.searchProviderChips.children + bar.searchOptionChips.children).any { it.isPressed }) {
            planRender()
            return
        }
        val total = found.sumOf { it.second.list.size }
        val more = if (found.any { it.second.hasNext }) "+" else ""
        val count = getString(R.string.search_found, "$total$more", found.size)
        val inView = selectedProvider?.let { name ->
            found.firstOrNull { it.first == name }?.second?.list?.size ?: 0
        } ?: total
        bar.searchCount.text =
            if (visible != inView) "$count · ${getString(R.string.search_shown, visible)}" else count
        // The chips already say the same
        bar.searchCount.isVisible = visible != inView || found.size <= 1

        val siteChips = ArrayList<BarChip>()
        // One site needs no choice
        if (found.size > 1 || selectedProvider != null) siteChips += BarChip(
            "all", getString(R.string.search_all_sites, "$total$more"), selectedProvider == null
        ) {
            selectedProvider = null
            render(scrollToTop = true)
        }
        val siteNames = found.map { it.first }
        // The selected one may not have answered yet
        val waitingFor = selectedProvider?.takeIf { it !in siteNames }
        for (name in listOfNotNull(waitingFor) + siteNames) {
            val data = results[name]
            val siteMore = if (data?.hasNext == true) "+" else ""
            siteChips += BarChip(
                "site $name", "$name · ${data?.list?.size ?: 0}$siteMore", selectedProvider == name,
                onSettings = {
                    activity?.let { PluginSearchDialog.open(it, name, ::onPluginSettingsChanged) }
                }
            ) {
                autoLoads = 0
                selectedProvider = if (selectedProvider == name) null else name
                render(scrollToTop = true)
            }
        }
        bar.searchProviderChips.setChips(siteChips, isSmall = true)

        val options = ArrayList<BarChip>()
        fun option(key: String, label: String, active: Boolean = false, onClick: () -> Unit) {
            options += BarChip(key, label, active, onClick = onClick)
        }

        if (filters != SearchFilters()) {
            option("reset", "✕ " + getString(R.string.reset_btn)) { changeFilters(SearchFilters()) }
        }
        option("view", "▦ " + getString(currentView.label)) { pickView() }
        option(
            "sort",
            getString(if (filters.sort == SearchSort.DEFAULT) R.string.search_sort else filters.sort.label),
            filters.sort != SearchSort.DEFAULT
        ) { pickSort() }

        val length = lengthRanges.firstOrNull { it.min == filters.minMinutes && it.max == filters.maxMinutes }
        option(
            "length",
            length?.takeIf { it != lengthRanges[0] }?.let { lengthName(it) }
                ?: getString(R.string.search_length),
            filters.minMinutes != null || filters.maxMinutes != null
        ) { pickLength() }

        option(
            "genres",
            getString(R.string.search_genres) +
                    if (filters.genres.isEmpty()) "" else " (${filters.genres.size})",
            filters.genres.isNotEmpty()
        ) { pickGenres() }

        // Most sites have none of these, a filter that never does anything is only in the way
        fun anyFound(has: (SearchResponse) -> Boolean) =
            found.any { (_, data) -> data.list.any(has) }

        if (filters.minYear != null || filters.maxYear != null ||
            anyFound(SearchFilterEngine::hasYear)
        ) option(
            "year",
            if (filters.minYear == null && filters.maxYear == null) getString(R.string.search_year)
            else yearName(filters.minYear, filters.maxYear),
            filters.minYear != null || filters.maxYear != null
        ) { pickYear() }

        if (filters.minRating != null || anyFound(SearchFilterEngine::hasRating)) option(
            "rating",
            filters.minRating?.let { "★ $it+" } ?: getString(R.string.search_rating),
            filters.minRating != null
        ) { pickRating() }

        if (filters.hideCam || anyFound(SearchFilterEngine::isCam)) option(
            "cam", getString(R.string.search_hide_cam), filters.hideCam
        ) {
            changeFilters(searchViewModel.filters.let { it.copy(hideCam = !it.hideCam) })
        }

        if (filters.hidesItems) {
            option("unknown", getString(R.string.search_show_unknown), filters.showUnknown) {
                changeFilters(searchViewModel.filters.let { it.copy(showUnknown = !it.showUnknown) })
            }
        }
        bar.searchOptionChips.setChips(options)
    }

    private fun planRender() {
        val root = binding?.root ?: return
        if (isRenderPlanned) return
        isRenderPlanned = true
        // Every row is compared again, so the more there are the less often
        root.postDelayed(resultRunnable, if (results.size > 10) 600 else 250)
    }

    private class Range(val min: Int?, val max: Int?)

    private fun pickView() {
        val provider = selectedProvider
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

    private val lengthRanges = listOf(
        Range(null, null), Range(null, 10), Range(10, 30), Range(30, 60),
        Range(60, 120), Range(120, null), Range(10, null), Range(20, null), Range(30, null),
    )

    private fun lengthName(range: Range): String = when {
        range.min == null && range.max == null -> getString(R.string.search_any)
        range.min == null -> getString(R.string.search_length_up_to, range.max)
        range.max == null -> getString(R.string.search_length_from, range.min)
        else -> getString(R.string.search_length_between, range.min, range.max)
    }

    private fun yearName(min: Int?, max: Int?): String = when {
        min == null && max == null -> getString(R.string.search_any)
        min == max -> min.toString()
        min == null -> "≤ $max"
        max == null -> "$min+"
        else -> "$min–$max"
    }

    private fun pick(names: List<String>, selected: Int, title: Int, onPick: (Int) -> Unit) {
        activity?.showBottomDialog(names, selected, getString(title), false, {}, onPick)
    }

    private fun pickSort() {
        val filters = searchViewModel.filters
        pick(
            SearchSort.entries.map { getString(it.label) },
            filters.sort.ordinal,
            R.string.search_sort
        ) { changeFilters(searchViewModel.filters.copy(sort = SearchSort.entries[it])) }
    }

    private fun pickLength() {
        val filters = searchViewModel.filters
        pick(
            lengthRanges.map { lengthName(it) },
            lengthRanges.indexOfFirst { it.min == filters.minMinutes && it.max == filters.maxMinutes },
            R.string.search_length
        ) {
            val range = lengthRanges[it]
            changeFilters(
                searchViewModel.filters.copy(minMinutes = range.min, maxMinutes = range.max)
            )
        }
    }

    private fun pickYear() {
        val filters = searchViewModel.filters
        val now = Calendar.getInstance().get(Calendar.YEAR)
        val ranges = listOf(
            Range(null, null), Range(now, now), Range(now - 1, now - 1), Range(now - 2, null),
            Range(now - 5, null), Range(2020, null), Range(2010, 2019), Range(2000, 2009),
            Range(1990, 1999), Range(null, 1989)
        )
        pick(
            ranges.map { yearName(it.min, it.max) },
            ranges.indexOfFirst { it.min == filters.minYear && it.max == filters.maxYear },
            R.string.search_year
        ) {
            changeFilters(
                searchViewModel.filters.copy(minYear = ranges[it].min, maxYear = ranges[it].max)
            )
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
        val sites = visibleSites()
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
        activity?.showMultiDialog(
            genres.map { it.second },
            genres.mapIndexedNotNull { index, genre -> index.takeIf { genre.first in selected } },
            getString(R.string.search_genres),
            {}
        ) { picked ->
            changeFilters(
                searchViewModel.filters.copy(genres = picked.map { genres[it].first }.toSet())
            )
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
        reloadRepos()
        binding.apply {
            val adapter =
                SearchAdapter(
                    searchAutofitResults,
                ) { callback ->
                    SearchHelper.handleSearchClickCallback(callback)
                }

            searchRoot.findViewById<TextView>(androidx.appcompat.R.id.search_src_text)?.tag =
                "tv_no_focus_tag"
            gridAdapter = adapter
            listAdapter = SearchListAdapter { callback ->
                SearchHelper.handleSearchClickCallback(callback)
            }
            applyView()
            searchLoadingBar.alpha = 0f
        }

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

        selectedApis = DataStoreHelper.searchPreferenceProviders.toMutableSet()

        binding.searchFilter.setOnClickListener { openSources() }

        val settingsManager = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }
        val isAdvancedSearch = settingsManager?.getBoolean("advanced_search", true) ?: true
        val isSearchSuggestionsEnabled = settingsManager?.getBoolean("search_suggestions_enabled", true) ?: true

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
                    // Fetch suggestions when user is typing (if enabled)
                    if (isSearchSuggestionsEnabled && !isRestoringText) {
                        searchViewModel.fetchSuggestions(newText)
                    }
                }
                binding.apply {
                    searchHistoryRecycler.isVisible = showHistory
                    searchMasterRecycler.isVisible = !showHistory && !showAsGrid
                    searchAutofitResults.isVisible = !showHistory && showAsGrid
                    if (showHistory) searchFilterBar.root.isVisible = false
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
        context?.applicationContext?.let { searchViewModel.restore(it) }
        advancedSearch = isAdvancedSearch
        observe(searchViewModel.currentSearch) { list ->
            results = list
            // Opened again, either from another page or after a restart of the app
            val query = searchViewModel.lastQuery
            if (query != null && list.isNotEmpty() && binding.mainSearch.query.isNullOrBlank()) {
                isRestoringText = true
                binding.mainSearch.setQuery(query, false)
                isRestoringText = false
                render()
            } else if (list.isEmpty() || !searchViewModel.isLoading) render()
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

        binding.searchAutofitResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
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
                SearchHelper.handleSearchClickCallback(callback)
            }, { item ->
                bottomSheetDialog = activity?.loadHomepageList(item, dismissCallback = {
                    bottomSheetDialog = null
                }, expandCallback = { name -> searchViewModel.expandAndReturn(name) })
            }, expandCallback = { name ->
                ioSafe {
                    searchViewModel.expandAndReturn(name)
                }
            }, title = { row ->
                val more = if (row.hasNext) "+" else ""
                "${row.list.name} (${row.list.list.size}$more)"
            })

        val historyAdapter = SearchHistoryAdaptor { click ->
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

                SEARCH_HISTORY_CLEAR -> {
                    // Show confirmation dialog (from footer button)
                    activity?.let { ctx ->
                        val builder: AlertDialog.Builder = AlertDialog.Builder(ctx)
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
            searchHistoryRecycler.setLinearListLayout(isHorizontal = false, nextRight = FOCUS_SELF)
            //searchHistoryRecycler.layoutManager = GridLayoutManager(context, 1)

            // Setup suggestions RecyclerView
            searchSuggestionsRecycler.adapter = suggestionAdapter
            searchSuggestionsRecycler.layoutManager = LinearLayoutManager(context)

            searchMasterRecycler.setRecycledViewPool(ParentItemAdapter.sharedPool)
            searchMasterRecycler.adapter = masterAdapter
            //searchMasterRecycler.setLinearListLayout(isHorizontal = false, nextRight = FOCUS_SELF)

            searchMasterRecycler.layoutManager = GridLayoutManager(context, 1)

            // Automatically search the specified query, this allows the app search to launch from intent
            var sq =
                arguments?.getString(SEARCH_QUERY) ?: savedInstanceState?.getString(SEARCH_QUERY)
            if (sq.isNullOrBlank()) {
                sq = MainActivity.nextSearchQuery
            }

            sq?.let { query ->
                if (query.isBlank()) return@let

                // Queries are dropped if you are submitted before layout finishes
                mainSearch.doOnLayout {
                    mainSearch.setQuery(query, true)
                }
                // Clear the query as to not make it request the same query every time the page is opened
                arguments?.remove(SEARCH_QUERY)
                savedInstanceState?.remove(SEARCH_QUERY)
                MainActivity.nextSearchQuery = null
            }
        }

        observe(searchViewModel.currentHistory) { list ->
            (binding.searchHistoryRecycler.adapter as? SearchHistoryAdaptor?)?.submitList(list)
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
