package com.lagradost.cloudstream3.ui.library

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
import android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
import android.view.animation.AlphaAnimation
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.widget.SearchView
import androidx.core.view.allViews
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.fasterxml.jackson.annotation.JsonProperty
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.APIHolder.allProviders
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.openBrowser
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.FragmentLibraryBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.syncproviders.SyncIdName
import com.lagradost.cloudstream3.ui.AutofitRecyclerView
import com.lagradost.cloudstream3.ui.CardMenu
import com.lagradost.cloudstream3.ui.TouchPoint
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.ui.shorts.LikedShortsFragment
import com.lagradost.cloudstream3.utils.ShownCovers
import com.lagradost.cloudstream3.utils.UiText
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_LOAD
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_SHOW_METADATA
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.loadResult
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.downloader.AutoDownload
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.AppContextUtils.reduceDragSensitivity
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

const val LIBRARY_FOLDER = "library_folder"

enum class LibraryOpenerType(@StringRes val stringRes: Int) {
    Default(R.string.action_default),
    Provider(R.string.none),
    Browser(R.string.browser),
    Search(R.string.search),
    None(R.string.none),
}

/** Used to store how the user wants to open said poster */
@Serializable
data class LibraryOpener(
    @JsonProperty("openType") @SerialName("openType") val openType: LibraryOpenerType,
    @JsonProperty("providerData") @SerialName("providerData") val providerData: ProviderLibraryData?,
)

@Serializable
data class ProviderLibraryData(
    @JsonProperty("apiName") @SerialName("apiName") val apiName: String,
)

/** So many names fit next to each other */
private const val MAX_FIXED_TABS = 4

/** The tab opens with everything on it, but never later than this */

class LibraryFragment : BaseFragment<FragmentLibraryBinding>(
    BaseFragment.BindingCreator.Bind(FragmentLibraryBinding::bind)
) {
    companion object {
        fun newInstance() = LibraryFragment()

        /**
         * Store which page was last seen when exiting the fragment and returning
         **/
        const val VIEWPAGER_ITEM_KEY = "viewpager_item"

        private const val BACK_KEY = "LibraryFragment"
    }

    private val libraryViewModel: LibraryViewModel by activityViewModels()

    private var toggleRandomButton = false

    override fun pickLayout(): Int? =
        if (isLayout(PHONE)) R.layout.fragment_library else R.layout.fragment_library_tv

    private val selection = LibrarySelection()

    private fun setChoosing(isOn: Boolean) {
        if (selection.isOn == isOn) return
        selection.isOn = isOn
        updateSelection()
        if (isOn) activity?.attachBackPressedCallback(BACK_KEY) { setChoosing(false) }
        else activity?.detachBackPressedCallback(BACK_KEY)
    }

    private fun updateSelection() {
        val binding = binding ?: return
        val count = selection.items.size
        binding.libraryChooseBar.isVisible = selection.isOn
        binding.libraryChooseCount.text = count.toString()
        binding.libraryChooseDownload.isEnabled = count > 0
        (binding.viewpager.adapter as? ViewpagerAdapter)?.updateSelection()
    }

    private fun bindSelection(binding: FragmentLibraryBinding) {
        binding.libraryChoose.setOnClickListener { setChoosing(!selection.isOn) }
        binding.libraryChooseClose.setOnClickListener { setChoosing(false) }
        binding.libraryChooseAll.setOnClickListener {
            selection.toggleAll(currentPage()?.items.orEmpty())
            updateSelection()
        }
        binding.libraryChooseDownload.setOnClickListener {
            AutoDownload.startAll(selection.items)
            setChoosing(false)
        }
    }

    override fun onPause() {
        LibrarySortDialog.dismiss()
        LibraryColumnsDialog.dismiss()
        super.onPause()
        setChoosing(false)
        if (isLayout(PHONE)) binding?.root?.let { root ->
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                ShownCovers.remember("library", root)
            }, 400L)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        binding?.viewpager?.currentItem?.let { currentItem ->
            outState.putInt(VIEWPAGER_ITEM_KEY, currentItem)
        }
        super.onSaveInstanceState(outState)
    }

    override val keepsView get() = true

    override fun onShownAgain(binding: FragmentLibraryBinding) {
        binding.root.post {
            if (this.binding === binding && isAdded) {
                if (isLayout(PHONE)) (binding.viewpager.adapter as? ViewpagerAdapter)?.updateColumns()
                libraryViewModel.reloadPages(false)
            }
        }
    }

    /** Opens any video of the list that is open */
    private var randomClick: View.OnClickListener? = null

    /** The videos that were liked in the feed */
    private fun isLiked(page: SyncAPI.Page?) =
        (page?.title as? UiText.StringResource)?.resId == R.string.type_tiktok

    /** The Favorites folder (supports TikTok-style vertical random swiping in the regular player). */
    private fun isFavorites(page: SyncAPI.Page?): Boolean {
        val title = page?.title
        val local = libraryViewModel.currentSyncApi?.syncIdName == SyncIdName.LocalList
        if (com.lagradost.cloudstream3.ui.player.FavoritesPageMatch.matches(
                titleRes = (title as? UiText.StringResource)?.resId,
                legacyFavoritesRes = R.string.favorites_list_name,
                // On phones the local WATCHING list is displayed as "Favourite".
                phoneFavoritesRes = R.string.type_watching,
                phone = isLayout(PHONE),
                local = local,
            )
        ) return true
        if (title != null && title !is UiText.StringResource && local) {
            val ctx = context ?: return false
            val label = title.asString(ctx).trim()
            return label.equals(ctx.getString(R.string.favorites_list_name), ignoreCase = true) ||
                (isLayout(PHONE) && label.equals(ctx.getString(R.string.type_watching), ignoreCase = true))
        }
        return false
    }

    private fun startFavoritesSession(page: SyncAPI.Page?, current: SearchResponse) {
        if (isLayout(PHONE) && isFavorites(page)) {
            com.lagradost.cloudstream3.ui.player.FavoritesSwipeSession.start(
                current = current,
                pool = page?.items?.toList().orEmpty(),
            )
        } else {
            com.lagradost.cloudstream3.ui.player.FavoritesSwipeSession.clear()
        }
    }

    private fun libraryPageFor(item: SyncAPI.LibraryItem): SyncAPI.Page? {
        val pages = (libraryViewModel.pages.value as? Resource.Success)?.value.orEmpty()
        fun matches(page: SyncAPI.Page?): Boolean =
            page?.items?.any {
                it === item || (it.url == item.url && it.apiName == item.apiName)
            } == true
        val visible = binding?.viewpager?.currentItem?.let { pages.getOrNull(it) }
        val selected = currentPage()
        if (matches(visible)) return visible
        if (matches(selected)) return selected
        return pages.firstOrNull { p -> p.items.any { it === item } } ?: selected
    }

    private fun currentPage(): SyncAPI.Page? =
        (libraryViewModel.pages.value as? Resource.Success)?.value
            ?.getOrNull(libraryViewModel.currentPage.value ?: 0)

    /** The liked ones are played like the feed */
    private fun updatePlayButton(binding: FragmentLibraryBinding): Boolean {
        binding.libraryRandom.setText(R.string.home_random)
        binding.libraryRandom.setOnClickListener(randomClick)
        return false
        if (!isLayout(PHONE)) return false
        val page = currentPage()
        val isPlayed = isLiked(page) && page?.items?.isNotEmpty() == true
        binding.libraryRandom.setText(if (isPlayed) R.string.liked_play else R.string.home_random)
        if (!isPlayed) {
            binding.libraryRandom.setOnClickListener(randomClick)
            return false
        }
        binding.libraryRandom.isVisible = true
        binding.libraryRandom.setOnClickListener { button ->
            val activity = activity ?: return@setOnClickListener
            CardMenu.show(
                activity, TouchPoint.of(button), listOf(
                    CardMenu.Entry(
                        R.drawable.ic_baseline_playlist_play_24, getString(R.string.liked_in_order)
                    ) { LikedShortsFragment.open(activity, isRandom = false) },
                    CardMenu.Entry(
                        R.drawable.shuffle_24px, getString(R.string.liked_random)
                    ) { LikedShortsFragment.open(activity, isRandom = true) }
                )
            )
        }
        return true
    }

    private fun updateRandomVisibility(binding: FragmentLibraryBinding) {
        if (updatePlayButton(binding)) return
        if (!toggleRandomButton) {
            binding.libraryRandom.isGone = true
            binding.libraryRandomButtonTv.isGone = true
            return
        }
        val position = libraryViewModel.currentPage.value ?: 0
        val pages = (libraryViewModel.pages.value as? Resource.Success)?.value ?: return
        val hasItems = pages[position].items.isNotEmpty()
        val isPhone = isLayout(PHONE)

        binding.libraryRandom.isVisible = isPhone && hasItems
        binding.libraryRandomButtonTv.isVisible = !isPhone && hasItems
    }

    private var otherFoldersScheduled = false

    /** Prepare the other folders one at a time, only after the active folder has been drawn */
    private fun warmOtherFoldersAfterDraw(binding: FragmentLibraryBinding, limit: Int = 1) {
        val root = binding.root
        var scheduled = false
        lateinit var listener: android.view.ViewTreeObserver.OnDrawListener

        listener = android.view.ViewTreeObserver.OnDrawListener {
            if (!scheduled && root.isShown) {
                scheduled = true
                root.post {
                    root.viewTreeObserver.removeOnDrawListener(listener)
                    root.postDelayed({
                        if (this.binding !== binding) return@postDelayed
                        if (!root.isAttachedToWindow || !root.isShown ||
                            binding.viewpager.scrollState != androidx.viewpager2.widget.ViewPager2.SCROLL_STATE_IDLE
                        ) {
                            warmOtherFoldersAfterDraw(binding, limit)
                            return@postDelayed
                        }
                        binding.viewpager.offscreenPageLimit = limit
                        if (limit < 3) warmOtherFoldersAfterDraw(binding, limit + 1)
                    }, if (limit == 1) 250L else 150L)
                }
            }
        }
        root.viewTreeObserver.addOnDrawListener(listener)
        root.invalidate()
    }

    override fun onDestroyView() {
        otherFoldersScheduled = false
        super.onDestroyView()
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = isLandscape(),
            padLeft = !isLayout(PHONE)
        )
    }

    @SuppressLint("ResourceType", "CutPasteId")
    override fun onBindingCreated(
        binding: FragmentLibraryBinding,
        savedInstanceState: Bundle?
    ) {
        binding.librarySort.setOnClickListener(sortChangeClickListener)
        if (isLayout(PHONE)) {
            binding.sortFab.shrink()
            binding.sortFab.setOnClickListener {
                val act = activity ?: return@setOnClickListener
                LibraryUrlAdder.showDialog(act, currentPage()) {
                    libraryViewModel.reloadPages(true)
                }
            }
        } else {
            binding.sortFab.setOnClickListener(sortChangeClickListener)
        }
        binding.root.findViewById<View>(R.id.library_columns)?.setOnClickListener { anchor ->
            val currentActivity = activity ?: return@setOnClickListener
            LibraryColumnsDialog.show(currentActivity, anchor) {
                if (binding.root === this.binding?.root) {
                    (binding.viewpager.adapter as? ViewpagerAdapter)?.updateColumns()
                    val columns = anchor.context.libraryColumns()
                    if (binding.gridview.numColumns != columns) {
                        binding.gridview.numColumns = columns
                        if (binding.gridview.adapter != null) {
                            binding.gridview.adapter =
                                LoadingPosterAdapter(anchor.context, maxOf(18, columns * 6))
                        }
                    }
                }
            }
        }
        bindSelection(binding)

        binding.libraryRoot.findViewById<TextView>(androidx.appcompat.R.id.search_src_text)
            ?.apply {
                tag = "tv_no_focus_tag"
                // Expand the Appbar when search bar is focused, fixing scroll up issue
                setOnFocusChangeListener { _, _ ->
                    binding.searchBar.setExpanded(true)
                }
            }

        val searchCallback = Runnable {
            val newText = binding.mainSearch.query.toString()
            libraryViewModel.sort(ListSorting.Query, newText)
        }

        binding.mainSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                libraryViewModel.sort(ListSorting.Query, query)
                return true
            }

            // This is required to prevent the first text change
            // When this is attached it'll immediately send a onQueryTextChange("")
            // Which we do not want
            var hasInitialized = false
            override fun onQueryTextChange(newText: String?): Boolean {
                if (!hasInitialized) {
                    hasInitialized = true
                    return true
                }

                binding.mainSearch.removeCallbacks(searchCallback)

                // Delay the execution of the search operation by 1 second (adjust as needed)
                // this prevents running search when the user is typing
                binding.mainSearch.postDelayed(searchCallback, 1000)

                return true
            }
        })

        libraryViewModel.reloadPages(false)
        // The names of the lists and the covers would come a moment later
        // The tab is drawn at once. Waiting for its covers held the previous tab on screen.
        var tabs: List<UiText> = emptyList()
        var mediator: TabLayoutMediator? = null
        var isListening = false

        // Since the animation to scroll multiple items is so much its better to just hide
        // the viewpager a bit while the fastest animation is running
        fun hideViewpager(distance: Int) {
            if (isLayout(PHONE)) return
            if (distance < 3 || isLayout(PHONE)) return

            val hideAnimation = AlphaAnimation(1f, 0f).apply {
                duration = distance * 50L
                fillAfter = true
            }
            val showAnimation = AlphaAnimation(0f, 1f).apply {
                duration = distance * 50L
                startOffset = distance * 100L
                fillAfter = true
            }
            binding.viewpager.startAnimation(hideAnimation)
            binding.viewpager.startAnimation(showAnimation)
        }

        /** Only if there are other names, making them again would let all of them blink */
        fun showTabs(names: List<UiText>) {
            if (mediator != null && names == tabs) return
            tabs = names
            if (isLayout(PHONE)) {
                binding.libraryTabLayout.tabMode =
                    if (names.size > MAX_FIXED_TABS) TabLayout.MODE_SCROLLABLE else TabLayout.MODE_FIXED
                binding.libraryTabLayout.tabGravity =
                    if (names.size > MAX_FIXED_TABS) TabLayout.GRAVITY_CENTER else TabLayout.GRAVITY_FILL
            }
            mediator?.detach()
            mediator = TabLayoutMediator(
                binding.libraryTabLayout, binding.viewpager, !isLayout(PHONE)
            ) { tab, position ->
                val name = names.getOrNull(position)?.asStringNull(context)
                tab.text = name
                if (isLayout(PHONE)) {
                    tab.text = name?.replace(Regex("^[\\s✓✔☑✅]+|[✓✔☑✅][\\s]*$"), "")
                    tab.icon = null
                    tab.view.minimumHeight = 0
                    tab.view.minimumWidth = 0
                }
                tab.view.tag = "tv_no_focus_tag"
                tab.view.nextFocusDownId = R.id.search_result_root

                tab.view.setOnClickListener {
                    hideViewpager(abs(position - binding.viewpager.currentItem))
                }
                //Expand the appBar on tab focus
                tab.view.setOnFocusChangeListener { _, _ ->
                    binding.searchBar.setExpanded(true)
                }
            }.also { it.attach() }

            if (isListening) return
            isListening = true
            binding.libraryTabLayout.addOnTabSelectedListener(object :
                TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab?) =
                    libraryViewModel.switchPage(binding.libraryTabLayout.selectedTabPosition)

                override fun onTabUnselected(tab: TabLayout.Tab?) = Unit
                override fun onTabReselected(tab: TabLayout.Tab?) = Unit
            })
        }

        binding.listSelector.setOnClickListener {
            val items = libraryViewModel.availableApiNames
            val currentItem = libraryViewModel.currentApiName.value

            activity?.let { act ->
                com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                    act,
                    txt(R.string.select_library).asString(it.context),
                    items,
                    items.indexOf(currentItem),
                    it
                ) { index ->
                    val selectedItem = items.getOrNull(index) ?: return@showOptions
                    libraryViewModel.switchList(selectedItem)
                }
            }
        }

        //Load value for toggling Random button. Hide at startup
        context?.let {
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(it)
            toggleRandomButton =
                settingsManager.getBoolean(
                    getString(R.string.random_button_key),
                    false
                )
            binding.libraryRandom.visibility = View.GONE
            binding.libraryRandomButtonTv.visibility = View.GONE
        }

        /**
         * Shows a plugin selection dialogue and saves the response
         **/
        fun Activity.showPluginSelectionDialog(
            key: String,
            syncId: SyncIdName,
            apiName: String? = null,
        ) {
            val availableProviders = allProviders.filter {
                it.supportedSyncNames.contains(syncId)
            }.map { it.name } +
                // Add the api if it exists
                (APIHolder.getApiFromNameNull(apiName)?.let { listOf(it.name) }
                    ?: emptyList())

            val baseOptions = listOf(
                LibraryOpenerType.Default,
                LibraryOpenerType.None,
                LibraryOpenerType.Browser,
                LibraryOpenerType.Search
            )

            val items = baseOptions.map { txt(it.stringRes).asString(this) } +
                    availableProviders.map { siteTitle(it) }

            val savedSelection = getKey<LibraryOpener>("$currentAccount/$LIBRARY_FOLDER", key)
            val selectedIndex =
                when {
                    savedSelection == null -> 0
                    // If provider
                    savedSelection.openType == LibraryOpenerType.Provider
                            && savedSelection.providerData?.apiName != null -> {
                        availableProviders.indexOf(savedSelection.providerData.apiName)
                            .takeIf { it != -1 }
                            ?.plus(baseOptions.size) ?: 0
                    }
                    // Else base option
                    else -> baseOptions.indexOf(savedSelection.openType)
                }

            com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                this,
                txt(R.string.open_with).asString(this),
                items,
                selectedIndex,
                null
            ) {
                val savedData = if (it < baseOptions.size) {
                    LibraryOpener(
                        baseOptions[it],
                        null
                    )
                } else {
                    LibraryOpener(
                        LibraryOpenerType.Provider,
                        ProviderLibraryData(items[it])
                    )
                }

                setKey(
                    "$currentAccount/$LIBRARY_FOLDER",
                    key,
                    savedData,
                )
            }
        }

        binding.providerSelector.setOnClickListener {
            val syncName = libraryViewModel.currentSyncApi?.syncIdName ?: return@setOnClickListener
            activity?.showPluginSelectionDialog(syncName.name, syncName)
        }

        // Only the active folder is built for the first frame; other folders follow afterwards
        if (isLayout(PHONE)) {
            binding.viewpager.offscreenPageLimit =
                androidx.viewpager2.widget.ViewPager2.OFFSCREEN_PAGE_LIMIT_DEFAULT
            // Local thumbnails are already on the cards; show the active folder immediately.
            com.lagradost.cloudstream3.utils.Covers.hold(binding.root, 220L)
        }
        else binding.viewpager.setPageTransformer(LibraryScrollTransformer())

        binding.viewpager.adapter = ViewpagerAdapter(
            selection,
            { isScrollingDown: Boolean ->
                if (isScrollingDown) {
                    binding.sortFab.shrink()
                    binding.libraryRandom.shrink()
                } else {
                    if (!isLayout(PHONE)) binding.sortFab.extend()
                    binding.libraryRandom.extend()
                }
            }) callback@{ searchClickCallback ->
            // To prevent future accidents
            debugAssert({
                searchClickCallback.card !is SyncAPI.LibraryItem
            }, {
                "searchClickCallback ${searchClickCallback.card} is not a LibraryItem"
            })

            val item = searchClickCallback.card as SyncAPI.LibraryItem
            if (selection.isOn) {
                if (searchClickCallback.action == SEARCH_ACTION_LOAD ||
                    searchClickCallback.action == SEARCH_ACTION_SHOW_METADATA
                ) {
                    selection.toggle(item)
                    updateSelection()
                }
                return@callback
            }

            val syncId = item.syncId
            val syncName =
                libraryViewModel.currentSyncApi?.syncIdName ?: return@callback

            when (searchClickCallback.action) {
                SEARCH_ACTION_SHOW_METADATA -> {
                    (activity as? MainActivity)?.loadPopup(
                        searchClickCallback.card,
                        load = false
                    )
                    /*activity?.showPluginSelectionDialog(
                            syncId,
                            syncName,
                            searchClickCallback.card.apiName
                        )*/
                }

                SEARCH_ACTION_LOAD -> {
                    val activePage = if (isLayout(PHONE)) libraryPageFor(item) else currentPage()
                    if (isLayout(PHONE) && isLiked(activePage)) {
                        com.lagradost.cloudstream3.ui.player.FavoritesSwipeSession.clear()
                        LikedShortsFragment.open(
                            activity, isRandom = false, first = searchClickCallback.card.url
                        )
                    } else {
                        startFavoritesSession(activePage, searchClickCallback.card)
                        loadLibraryItem(syncName, syncId, searchClickCallback.card)
                    }
                }
            }
        }

        binding.apply {
            // Disable Android 12+ rubbery stretch overscroll on Library/Favorites pager
            viewpager.overScrollMode = View.OVER_SCROLL_NEVER
            // Changes would blink
            (viewpager.getChildAt(0) as? RecyclerView)?.apply {
                overScrollMode = View.OVER_SCROLL_NEVER
                setHasFixedSize(true)
                itemAnimator = null
            }
            if (isLayout(PHONE)) {
                viewpager.layoutAnimation = null
                (viewpager.getChildAt(0) as? RecyclerView)?.layoutTransition = null
            }
            if (!isLayout(PHONE)) viewpager.offscreenPageLimit = 2
            viewpager.isUserInputEnabled = true
            if (isLayout(PHONE)) {
                (viewpager.getChildAt(0) as? RecyclerView)?.let { inner ->
                    try {
                        val field = RecyclerView::class.java.getDeclaredField("mTouchSlop")
                        field.isAccessible = true
                        val slop = android.view.ViewConfiguration.get(inner.context).scaledTouchSlop
                        field.set(inner, (slop * 0.7f).toInt().coerceAtLeast(1))
                    } catch (_: Exception) {
                        // The system's touch slop remains usable
                    }
                }
            } else viewpager.reduceDragSensitivity()
            searchBar.setExpanded(true)
        }

        val startLoading = Runnable {
            binding.apply {
                gridview.numColumns = root.context.libraryColumns()
                gridview.adapter =
                    context?.let { LoadingPosterAdapter(it, maxOf(6 * 3, gridview.numColumns * 6)) }
                libraryLoadingOverlay.isVisible = true
                libraryLoadingShimmer.startShimmer()
                emptyListTextview.isVisible = false
            }
        }

        val stopLoading = Runnable {
            binding.apply {
                gridview.adapter = null
                libraryLoadingOverlay.isVisible = false
                libraryLoadingShimmer.stopShimmer()
            }
        }

        val handler = Handler(Looper.getMainLooper())
        var isFirst = true
        var displayed: List<Pair<UiText, List<SyncAPI.LibraryItem>>>? = null

        observe(libraryViewModel.pages) { resource ->
            when (resource) {
                is Resource.Success -> {
                    handler.removeCallbacks(startLoading)
                    val pages = resource.value
                    context?.let { appContext ->
                        val activeIndex = libraryViewModel.currentPage.value ?: 0
                        binding.root.postDelayed({
                            if (this.binding === binding) {
                                LibraryPreload.warmFavoritesAndActive(appContext, pages, activeIndex)
                            }
                        }, 250L)
                        com.lagradost.cloudstream3.utils.LibraryThumbCache.rememberPages(
                            appContext, pages.map { page -> page.items.toList() }, libraryViewModel.currentPage.value ?: 0
                        )
                    }
                    val showNotice = pages.all { it.items.isEmpty() }

                    binding.apply {
                        emptyListTextview.isVisible = showNotice
                        if (showNotice) {
                            if (libraryViewModel.availableApiNames.size > 1) {
                                emptyListTextview.setText(R.string.empty_library_logged_in_message)
                            } else {
                                emptyListTextview.setText(R.string.empty_library_no_accounts_message)
                            }
                        }

                        val snapshot = pages.map { it.title to it.items.toList() }
                        if (isLayout(PHONE) && snapshot == displayed && mediator != null) {
                            // Already on screen, nothing has to be bound again
                        } else {
                            displayed = snapshot
                            (viewpager.adapter as? ViewpagerAdapter)?.submitList(pages.map {
                                it.copy(
                                    items = CopyOnWriteArrayList(it.items)
                                )
                            }) { showTabs(pages.map { it.title }) }
                        }
                        //fix focus on the viewpager itself
                        (viewpager.getChildAt(0) as RecyclerView).apply {
                            tag = "tv_no_focus_tag"
                            //isFocusable = false
                        }

                        // Using notifyItemRangeChanged keeps the animations when sorting
                        /*viewpager.adapter?.notifyItemRangeChanged(
                            0,
                            viewpager.adapter?.itemCount ?: 0
                        )*/

                        libraryViewModel.currentPage.value?.let { page ->
                            binding.viewpager.setCurrentItem(page, false)
                            // Nothing moves while somebody looks at it
                            if (isFirst || !isLayout(PHONE)) binding.searchBar.setExpanded(true)
                            isFirst = false
                        }

                        // Set up random button click listener
                        if (toggleRandomButton) {
                            val randomClickListener = View.OnClickListener {
                                val position = libraryViewModel.currentPage.value ?: 0
                                val syncIdName = libraryViewModel.currentSyncApi?.syncIdName ?: return@OnClickListener
                                pages[position].items.randomOrNull()?.let { item ->
                                    startFavoritesSession(pages[position], item)
                                    loadLibraryItem(syncIdName, item.syncId, item)
                                }
                            }
                            randomClick = randomClickListener
                            libraryRandom.setOnClickListener(randomClickListener)
                            libraryRandomButtonTv.setOnClickListener(randomClickListener)
                        }
                        updateRandomVisibility(binding)

                        // Only stop loading after 300ms to hide the fade effect the viewpager produces when updating
                        // Without this there would be a flashing effect:
                        // loading -> show old viewpager -> black screen -> show new viewpager
                        if (isLayout(PHONE)) stopLoading.run() else handler.postDelayed(stopLoading, 300)

                        if (isLayout(PHONE) && !otherFoldersScheduled) {
                            otherFoldersScheduled = true
                            warmOtherFoldersAfterDraw(binding)
                        }

                        savedInstanceState?.getInt(VIEWPAGER_ITEM_KEY)?.let { currentPos ->
                            if (currentPos < 0) return@let
                            viewpager.setCurrentItem(currentPos, false)
                            // Using remove() sets the key to 0 instead of removing it
                            savedInstanceState.putInt(VIEWPAGER_ITEM_KEY, -1)
                        }
                    }
                }

                is Resource.Loading -> {
                    // Never flash loading shimmer over cached library pages on phone
                    if (!isLayout(PHONE)) {
                        handler.postDelayed(startLoading, 200)
                    }
                }

                is Resource.Failure -> {
                    stopLoading.run()
                    // No user indication it failed :(
                    // TODO
                }
            }
        }

        observe(libraryViewModel.currentPage) { position ->
            updateRandomVisibility(binding)
            // Only for the focus on a TV, the old page would be black while it still moves away
            if (isLayout(PHONE)) return@observe
            val all = binding.viewpager.allViews.toList()
                .filterIsInstance<AutofitRecyclerView>()

            all.forEach { view ->
                view.isVisible = view.tag == position
                view.isFocusable = view.tag == position

                if (view.tag == position)
                    view.descendantFocusability = FOCUS_AFTER_DESCENDANTS
                else
                    view.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            }
        }
    }

    private fun loadLibraryItem(
        syncName: SyncIdName,
        syncId: String,
        card: SearchResponse
    ) {
        // This basically first selects the individual opener and if that is default then
        // selects the whole list opener
        val savedListSelection =
            getKey<LibraryOpener>("$currentAccount/$LIBRARY_FOLDER", syncName.name)

        val savedSelection = getKey<LibraryOpener>(
            "$currentAccount/$LIBRARY_FOLDER",
            syncId
        ).takeIf {
            it?.openType != LibraryOpenerType.Default
        } ?: savedListSelection

        when (savedSelection?.openType) {
            null, LibraryOpenerType.Default -> {
                // Direct URL added via LibraryUrlAdder
                if (card.apiName == LibraryUrlAdder.DIRECT_LINK_API) {
                    activity?.let { LibraryUrlAdder.openDirectLink(it, card.url) }
                } else if (APIHolder.getApiFromNameNull(card.apiName) != null) {
                    // Prevents opening MAL/AniList as a provider
                    if (com.lagradost.cloudstream3.ui.search.SearchHelper.openShortsCard(card, activity)) return
                    if (com.lagradost.cloudstream3.ui.search.SearchHelper.playOnTap(card, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.LIBRARY, activity)) {
                        com.lagradost.cloudstream3.utils.PlusSettings.recordPluginOpen(card.apiName)
                        return
                    } else if (com.lagradost.cloudstream3.utils.PlusSettings.shouldPlayAtOnce(
                            com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.LIBRARY
                        ) && isLayout(PHONE)
                    ) {
                        activity?.loadSearchResult(
                            card,
                            com.lagradost.cloudstream3.ui.result.START_ACTION_PLAY
                        )
                    } else {
                        activity?.loadSearchResult(
                            card
                        )
                    }
                } else {
                    // Search when no provider can open
                    QuickSearchFragment.pushSearch(
                        activity,
                        card.name
                    )
                }
            }

            LibraryOpenerType.None -> {}
            LibraryOpenerType.Provider ->
                savedSelection.providerData?.apiName?.let { apiName ->
                    val play = com.lagradost.cloudstream3.utils.PlusSettings.shouldPlayAtOnce(
                        com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.LIBRARY
                    ) && isLayout(PHONE)
                    val selectedCard = if (card.apiName == apiName) card
                        else com.lagradost.cloudstream3.ui.search.SearchHelper.card(card.url, apiName, card.name, card.posterUrl).also {
                            it.type = card.type
                            it.posterHeaders = card.posterHeaders
                        }
                    if (com.lagradost.cloudstream3.ui.search.SearchHelper.openShortsCard(selectedCard, activity)) return@let
                    if (play && com.lagradost.cloudstream3.ui.search.SearchHelper.openDirect(selectedCard, activity)) return@let
                    activity?.loadResult(
                        card.url,
                        apiName,
                        card.name,
                        if (play) com.lagradost.cloudstream3.ui.result.START_ACTION_PLAY else 0
                    )
                }

            LibraryOpenerType.Browser ->
                openBrowser(card.url)

            LibraryOpenerType.Search -> {
                QuickSearchFragment.pushSearch(
                    activity,
                    card.name
                )
            }
        }

    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        LibrarySortDialog.dismiss()
        LibraryColumnsDialog.dismiss()
        super.onConfigurationChanged(newConfig)
        val adapter = binding?.viewpager?.adapter ?: return
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    private val sortChangeClickListener = View.OnClickListener { view ->
        if (isLayout(PHONE)) {
            LibrarySortDialog.show(
                activity ?: return@OnClickListener, view, libraryViewModel.sortingMethods,
                libraryViewModel.currentSortingMethod
            ) { libraryViewModel.sort(it) }
            return@OnClickListener
        }
        val methods = libraryViewModel.sortingMethods.map {
            txt(it.stringRes).asString(view.context)
        }

        activity?.let { act ->
            com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                act,
                txt(R.string.sort_by).asString(view.context),
                methods,
                libraryViewModel.sortingMethods.indexOf(libraryViewModel.currentSortingMethod),
                view
            ) {
                val method = libraryViewModel.sortingMethods[it]
                libraryViewModel.sort(method)
            }
        }
    }
}

class MenuSearchView(context: Context) : SearchView(context)
