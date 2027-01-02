package com.lagradost.cloudstream3.ui.shorts
import com.lagradost.cloudstream3.ui.StopWords

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentShortsBinding
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.search.SearchFilterSheets
import com.lagradost.cloudstream3.ui.search.SourcesDialog
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.QualityLimit
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** The card has appeared by then, the feed can keep its picture and players */
private const val CARD_CLEANUP_MS = 200L
private const val CARD_CLEANUP_FALLBACK_MS = 1_000L

/** What was on screen before stays until the first video is known, but never longer */

/** Short videos of all sites, swipe up for the next one */
open class ShortsFragment : BaseFragment<FragmentShortsBinding>(
    BindingCreator.Inflate(FragmentShortsBinding::inflate)
) {
    private val feedModel: ShortsViewModel by activityViewModels()
    protected open val viewModel: ShortsViewModel get() = feedModel
    private var adapter: ShortsAdapter? = null

    private var preloadedCardUrl: String? = null
    private var watchedFirst: ShortVideo? = null
    private var watchedFirstSince = 0L

    /** A video that shows no picture for 4 seconds is marked as bad and skipped, so a saved
     * video that does not play never stays on screen. */
    private fun checkFirstFrameDeadline() {
        val feed = adapter ?: return
        val pager = binding?.shortsPager ?: return
        val video = feed.videoAt(pager.currentItem) ?: return
        val now = android.os.SystemClock.uptimeMillis()
        if (watchedFirst !== video) {
            watchedFirst = video
            watchedFirstSince = now
            return
        }
        if (feed.isWaiting) {
            // Nothing is asked to play before the tap, so a missing frame is not a broken video
            return
        }
        if (feed.currentRendered() || now - watchedFirstSince < 4_000L) return
        watchedFirstSince = now
        if (viewModel.playlist != null) return
        ShortsBadItems.mark(video.card)
        android.util.Log.d("ShortsPerf", "no frame in 4s site=" + video.card.apiName + " count=" + feed.itemCount)
        val next = pager.currentItem + 1
        if (next < feed.itemCount) pager.setCurrentItem(next, true)
        viewModel.dropUnplayable(video)
    }
    private var emptySinceMs = 0L
    private var emptyWatchdogShown = false
    private val emptyWatchdog = object : Runnable {
        override fun run() {
            val root = binding?.root ?: return
            val empty = viewModel.playlist == null && viewModel.items.value.isNullOrEmpty()
            val now = android.os.SystemClock.uptimeMillis()
            if (!empty) {
                emptySinceMs = 0L
                if (emptyWatchdogShown) {
                    emptyWatchdogShown = false
                    ShortsDiagnostics.log("watchdog cleared, items=" + (viewModel.items.value?.size ?: 0))
                }
            } else {
                if (emptySinceMs == 0L) emptySinceMs = now
                val waited = now - emptySinceMs
                if (waited >= 12_000L && !emptyWatchdogShown) {
                    emptyWatchdogShown = true
                    ShortsDiagnostics.log(
                        "watchdog empty for " + waited + "ms statusDone=" + (viewModel.status.value?.isDone == true) +
                            " wanted=" + viewModel.isWanted
                    )
                }
            }
            updateStatus()
            root.postDelayed(this, 1_000L)
        }
    }
    private var feedGaveUp = false
    private val giveUpWaiting = Runnable {
        feedGaveUp = true
        val items = viewModel.items.value
        if (!items.isNullOrEmpty() && adapter?.itemCount == 0) {
            android.util.Log.d("ShortsPerf", "stop holding back, feed size=" + items.size)
            adapter?.submit(items)
            updateStatus()
        }
    }
    private var isShortsFullscreen = false
    private var savedCutoutMode: Int? = null
    private var normalBottomOnScreen: Int = 0
    private var fullscreenLayoutListener: View.OnLayoutChangeListener? = null

    private fun setShortsFullscreen(enabled: Boolean) {
        if (isShortsFullscreen == enabled) return
        isShortsFullscreen = enabled
        val rootView = view
        if (enabled && rootView != null) {
            val loc = IntArray(2)
            rootView.getLocationOnScreen(loc)
            normalBottomOnScreen = loc[1] + rootView.height
        }
        val initialBottomInset = if (enabled) (activity as? MainActivity)?.navBarHeight() ?: 0 else 0
        adapter?.overlayBottomInset = initialBottomInset
        adapter?.isFullscreen = enabled
        binding?.shortsFirst?.shortButtons?.let { it.setPaddingRelative(it.paddingStart, it.paddingTop, it.paddingEnd, initialBottomInset) }
        (activity as? MainActivity)?.setShortsFullscreen(enabled)
        activity?.window?.let { win ->
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                val attrs = win.attributes
                if (enabled) {
                    if (savedCutoutMode == null) savedCutoutMode = attrs.layoutInDisplayCutoutMode
                    attrs.layoutInDisplayCutoutMode =
                        android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                } else {
                    savedCutoutMode?.let { attrs.layoutInDisplayCutoutMode = it }
                    savedCutoutMode = null
                }
                win.attributes = attrs
            }
            val controller = androidx.core.view.WindowCompat.getInsetsController(win, win.decorView)
            if (enabled) {
                controller.systemBarsBehavior =
                    androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
        rootView?.let { rv ->
            fullscreenLayoutListener?.let { rv.removeOnLayoutChangeListener(it) }
            fullscreenLayoutListener = null
            if (enabled) {
                // Prevent fixSystemBarsPadding's inset listener from restoring top padding while fullscreen
                androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rv, null)
                rv.setPadding(rv.paddingLeft, 0, rv.paddingRight, 0)
                if (normalBottomOnScreen > 0) {
                    val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                        if (!isShortsFullscreen) return@OnLayoutChangeListener
                        val loc = IntArray(2)
                        v.getLocationOnScreen(loc)
                        val delta = (loc[1] + v.height - normalBottomOnScreen).coerceAtLeast(0)
                        if (delta > 0 && adapter?.overlayBottomInset != delta) {
                            adapter?.overlayBottomInset = delta
                            binding?.shortsFirst?.shortButtons?.let { it.setPaddingRelative(it.paddingStart, it.paddingTop, it.paddingEnd, delta) }
                        }
                    }
                    fullscreenLayoutListener = listener
                    rv.addOnLayoutChangeListener(listener)
                }
            } else {
                fixLayout(rv)
                androidx.core.view.ViewCompat.requestApplyInsets(rv)
            }
        }
        if (enabled) {
            com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.run {
                activity?.attachBackPressedCallback("ShortsFullscreen") {
                    setShortsFullscreen(false)
                }
            }
        } else {
            com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.run {
                activity?.detachBackPressedCallback("ShortsFullscreen")
            }
        }
    }

    private val progress = object : Runnable {
        override fun run() {
            adapter?.updateProgress()
            checkFirstFrameDeadline()
            // The real length is known now: a video outside the length limits is taken out
            if (viewModel.enforceKnownDurations()) {
                val pager = binding?.shortsPager
                val items = viewModel.items.value
                if (pager != null && !items.isNullOrEmpty()) {
                    val index = viewModel.position.coerceIn(items.indices)
                    if (pager.currentItem != index) pager.setCurrentItem(index, false)
                    adapter?.current = index
                }
            }
            // Updates that waited for the end of a swipe are never left waiting
            binding?.shortsPager?.let { pager ->
                if (pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) {
                    adapter?.isMoving = false
                    showWaiting?.invoke()
                }
                val count = adapter?.itemCount ?: 0
                if (count > 0 && pager.currentItem >= count - 2) viewModel.ensureAhead(pager.currentItem)
            }
            val cur = adapter?.currentVideo()
            if (cur != null && cur.positionMs >= 2_000L && cur.card.url != preloadedCardUrl) {
                preloadedCardUrl = cur.card.url
                ShortsShared.recordTagAffinity(cur.pageTags, +2)
                val appCtx = context?.applicationContext
                if (appCtx != null) {
                    viewLifecycleOwner.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        com.lagradost.cloudstream3.ui.result.PageAhead.load(appCtx, cur.card)
                        com.lagradost.cloudstream3.ui.result.PageAhead.loadLinks(cur.card)
                    }
                }
            }
            binding?.root?.postDelayed(this, 250)
        }
    }

    /** More was found while a page moved. Adding it would let the page stutter. */
    private var showWaiting: (() -> Unit)? = null

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrollStateChanged(state: Int) {
            if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                val pager = binding?.shortsPager
                android.util.Log.d(
                    "ShortsPerf",
                    "swipe drag pager=" + pager?.currentItem + " adapter=" + adapter?.current +
                        " count=" + adapter?.itemCount + " feed=" + viewModel.items.value?.size +
                        " modelPos=" + viewModel.position + " input=" + pager?.isUserInputEnabled
                )
                if (pager != null && !pager.isUserInputEnabled) pager.isUserInputEnabled = true
            }
            adapter?.isMoving = state != ViewPager2.SCROLL_STATE_IDLE
            if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                val cur = adapter?.current ?: viewModel.position
                val count = adapter?.itemCount ?: 0
                if (ShortsFeedFlow.nearEnd(cur, count)) viewModel.ensureAhead(cur)
            }
            if (state == ViewPager2.SCROLL_STATE_IDLE) binding?.shortsPager?.post { showWaiting?.invoke() }
        }

        override fun onPageSelected(position: Int) {
            android.util.Log.d(
                "ShortsPerf",
                "page selected " + position + " count=" + adapter?.itemCount +
                    " feed=" + viewModel.items.value?.size
            )
            if (adapter != null && adapter?.current != position) adapter?.currentVideo()
            viewModel.onPageChanged(position)
            adapter?.current = position
            // Near the bottom: wake the search so the next videos are there in time
            viewModel.ensureAhead(position)
        }
    }

    /** Keep the phone's top status bar visible and un-overlapped */
    override fun fixLayout(view: View) {
        com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding(
            view,
            padTop = true,
            padBottom = false,
            padLeft = false
        )
    }

    private fun onVideoError(position: Int) {
        if (position != binding?.shortsPager?.currentItem) return
        val video = viewModel.items.value?.getOrNull(position) ?: return
        if (viewModel.playlist == null) ShortsBadItems.mark(video.card)
        viewModel.renew(video) {
            val pager = binding?.shortsPager
            if (pager != null && position == pager.currentItem &&
                position + 1 < (pager.adapter?.itemCount ?: 0)
            ) pager.setCurrentItem(position + 1, true)
        }
    }

    override fun onBindingCreated(binding: FragmentShortsBinding) {
        if (viewModel.playlist == null && PlusSettings.shortsCategories.isNotEmpty())
            PlusSettings.shortsCategories = emptyList()
        val adapter = ShortsAdapter(
            viewModel.players,
            onOpen = { openPage(it) },
            onSites = if (viewModel.playlist == null) ({ pickSites() }) else null,
            onPlay = { play() },
            onError = { position -> onVideoError(position) }
        )
        adapter.onFullscreenToggle = { setShortsFullscreen(!isShortsFullscreen) }
        if (viewModel.playlist != null) {
            adapter.onBack = { dispatchBackPressed() }
        }
        adapter.deferFirstFrame = false
        this.adapter = adapter
        binding.shortsPager.offscreenPageLimit = 1
        binding.shortsPager.isUserInputEnabled = true
        binding.shortsPager.adapter = adapter
        // Changes would blink
        (binding.shortsPager.getChildAt(0) as? RecyclerView)?.itemAnimator = null
        binding.shortsPager.registerOnPageChangeCallback(pageCallback)

        binding.shortsLoading.isVisible = false
        binding.shortsRetry.setOnClickListener {
            emptyWatchdogShown = false
            emptySinceMs = 0L
            ShortsDiagnostics.log("user tapped retry")
            viewModel.retry()
            updateStatus()
        }
        binding.shortsCopyLog.setOnClickListener {
            context?.let { ShortsDiagnostics.copyToClipboard(it) }
        }
        binding.shortsShareLog.setOnClickListener {
            context?.let { ShortsDiagnostics.shareLogFile(it) }
        }
        binding.shortsFirst.apply {
            shortVideo.isVisible = false
            shortSites.isVisible = viewModel.playlist == null
            shortSites.setOnClickListener { pickSites() }
            shortSites.setOnLongClickListener {
                val ctx = context ?: return@setOnLongClickListener false
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle("Диагностика Shorts")
                    .setItems(arrayOf("Скопировать лог", "Поделиться (.txt)")) { _, which ->
                        if (which == 0) ShortsDiagnostics.copyToClipboard(ctx)
                        else ShortsDiagnostics.shareLogFile(ctx)
                    }
                    .show()
                true
            }
            val isPlaylist = viewModel.playlist != null
            shortBackTop.isVisible = isPlaylist
            shortBack.isVisible = isPlaylist
            shortBackTop.setOnClickListener { dispatchBackPressed() }
            shortBack.setOnClickListener { dispatchBackPressed() }
            showSound(viewModel.players.isMuted)
            shortFullscreen.setImageResource(
                if (isShortsFullscreen) R.drawable.baseline_fullscreen_exit_24
                else R.drawable.baseline_fullscreen_24
            )
        }
        showCover(viewModel.cover.value)

        prepare(adapter)
        val isFeed = viewModel.playlist == null
        // Everything that is not a button, there is no sign for it in the middle of the picture
        binding.shortsFirst.root.setOnClickListener { play() }
        // The tab opens with the video on it
        // The tab is drawn at once. Waiting for its covers held the previous tab on screen.
        observe(viewModel.cover) { showCover(it) }
        var isRestored = false
        fun show(items0: List<ShortVideo>) {
            val all = items0
            showWaiting = null
            // Not before there are a few to swipe to, unless the search has given up
            val items = all
            val pager = binding.shortsPager
            // The video on screen, so that it stays there if others before it are gone
            val shown = if (isRestored) adapter.videoAt(pager.currentItem) else null
            adapter.submit(items)
            if (shown != null && viewModel.wasStopped(shown)) {
                val index = if (items.isEmpty()) 0 else viewModel.position.coerceIn(items.indices)
                if (items.isNotEmpty()) pager.setCurrentItem(index, false)
                adapter.current = index
                pager.post {
                    if (this@ShortsFragment.adapter === adapter) adapter.current = index
                }
            } else if (shown != null) {
                val index = items.indexOfFirst { it === shown }
                if (index >= 0 && index != pager.currentItem) {
                    pager.setCurrentItem(index, false)
                    adapter.current = index
                }
                // It is gone and the feed begins again from the start
                if (index < 0 && items.isNotEmpty() && viewModel.position == 0 &&
                    pager.currentItem != 0
                ) {
                    pager.setCurrentItem(0, false)
                    adapter.current = 0
                }
            }
            // Also when the tab was opened again
            if (!isRestored && items.isNotEmpty()) {
                isRestored = true
                val position = viewModel.position.coerceIn(items.indices)
                binding.shortsPager.setCurrentItem(position, false)
                adapter.current = position
            }
            updateStatus()
        }
        observe(viewModel.items) { items ->
            val wasStopped = adapter.videoAt(binding.shortsPager.currentItem)
                ?.let { viewModel.wasStopped(it) } == true
            if (!wasStopped && adapter.isMoving &&
                binding.shortsPager.scrollState != ViewPager2.SCROLL_STATE_IDLE &&
                adapter.current < adapter.itemCount - 2 &&
                binding.shortsPager.currentItem < adapter.itemCount - 2
            ) showWaiting = { show(items) } else show(items)
        }
        observe(viewModel.status) {
            val items = viewModel.items.value
            if (it.isDone && !items.isNullOrEmpty() && adapter?.itemCount == 0) adapter?.submit(items)
            updateStatus()
        }
    }

    private fun prepare(adapter: ShortsAdapter) {
        viewModel.isOpen = true
        // After the start of the app nothing plays before the button was touched
        if (viewModel.playlist == null) {
            viewModel.preload()
            viewModel.applyHistory()
        } else viewModel.start()
        adapter.isWaiting = !viewModel.isWanted
        binding?.root?.postDelayed(giveUpWaiting, 8_000L)
        binding?.root?.removeCallbacks(emptyWatchdog)
        binding?.root?.post(emptyWatchdog)
        ShortsDiagnostics.log("shorts screen prepared items=" + (viewModel.items.value?.size ?: 0))
    }

    override val keepsView get() = true

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        if (cardExit?.isPaused == true) finishCardExit()
        return super.onCreateView(inflater, container, savedInstanceState)?.also {
            it.clearAnimation()
            it.visibility = View.VISIBLE
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            // Capture the live TextureView bitmap into shortPoster before the tab is hidden
            // so returning to TikTok shows the exact frame immediately with zero black blink.
            adapter?.freeze()
        }
    }

    override fun onShownAgain(binding: FragmentShortsBinding) {
        val current = adapter ?: return
        prepare(current)
    }

    override fun onPageClosed(binding: FragmentShortsBinding) {
        if (cardExit?.isPaused == true) finishCardExit()
        binding.shortsPager.unregisterOnPageChangeCallback(pageCallback)
        adapter?.leave()
        showWaiting = null
        binding.shortsPager.adapter = null
        adapter = null
    }

    /** The same as the page of the first video, which needs its plugin and comes a bit later */
    private fun showCover(cover: ShortCover?) = binding?.shortsFirst?.apply {
        shortSites.isVisible = viewModel.playlist == null
        for (view in listOf(shortPoster, shortInfo, shortLike, shortOpen, shortSound, shortFullscreen, shortBar))
            view.isVisible = cover != null
        showTimes(
            cover?.positionMs ?: 0, cover?.durationMs ?: 0,
            cover != null && cover.durationMs > 0
        )
        if (cover == null) return@apply shortPoster.setImageDrawable(null)
        showCard(cover.card, cover.isVertical, cover.image, hasPicture = true, applyInfo = false)
        showInfo(cover.card, cover.info)
        drawLiked(LikedVideos.isLiked(cover.card))
        showSound(viewModel.players.isMuted)
        shortFullscreen.setImageResource(
            if (isShortsFullscreen) R.drawable.baseline_fullscreen_exit_24
            else R.drawable.baseline_fullscreen_24
        )
        shortProgress.scaleX = if (cover.durationMs <= 0) 0f
        else (cover.positionMs.toFloat() / cover.durationMs).coerceIn(0f, 1f)
    }

    /** A second touch would open the page twice */
    private var isLeaving = false

    /** What the feed still has to do after a card opened above it */
    private class CardExit(val adapter: ShortsAdapter, val model: ShortsViewModel, val root: View) {
        var parent: ViewGroup? = null
        var isPaused = false
        var isDestroyed = false
    }

    private var cardExit: CardExit? = null
    private val cardHandler = Handler(Looper.getMainLooper())
    private val cardCleanup = Runnable { finishCardExit() }

    private fun openPage(video: ShortVideo) {
        if (isLeaving || !isResumed) return
        isLeaving = true
        viewModel.openedOwnCard = true
        viewModel.goesOn = adapter?.isPlaying == true
        if (video.link.quality > 0) {
            com.lagradost.cloudstream3.ui.clips.PageLinks.remember(video.card.url, video.link.quality)
        }
        // Every plugin in the feed, including those not marked as a dedicated shorts source
        val pluginInfo = com.lagradost.cloudstream3.plugins.PluginExtras.shortsInfo(video.api, video.card.url)
            ?: com.lagradost.cloudstream3.plugins.PluginExtras.shortsInfo(video.card.apiName, video.card.url)
        val info = video.info()?.merge(pluginInfo) ?: pluginInfo
        val seedTags = ShortsTitleTags.seedTags(
            com.lagradost.cloudstream3.plugins.ShortsTags.clean(
                info?.tags.orEmpty() +
                    com.lagradost.cloudstream3.ui.search.SearchMetaStore.cached(video.card)?.tags.orEmpty() +
                    ShortsTitleTags.extractHashtags(info?.description)
            ),
            video.card.name,
            video.pageName,
        )
        com.lagradost.cloudstream3.ui.result.ShortsCardSeed.put(
            url = video.card.url,
            quality = video.link.quality.takeIf { it > 0 },
            durationMs = video.durationMs.takeIf { it > 0L },
            tags = seedTags,
            frame = adapter?.cardFrame(video) ?: video.frame?.takeUnless { it.isRecycled },
        )
        val feed = adapter
        val root = binding?.root
        if (feed != null && root != null && activity is MainActivity) {
            finishCardExit()
            cardExit = CardExit(feed, viewModel, root)
            // The card opens first, everything the feed needs for coming back waits
            PlusSettings.openedFromShorts = true
            loadSearchResult(video.card)
            feed.pauseForCard()
            fixHeight(root)
            return
        }
        // The picture stays until the page is there, and is there again on the way back
        adapter?.freeze()
        root?.let { fixHeight(it) }
        PlusSettings.openedFromShorts = true
        loadSearchResult(video.card)
    }

    /** The bar at the bottom goes away, and the picture must not grow with it */
    private fun fixHeight(root: View) {
        for (view in listOf(root.findViewById<View>(R.id.shorts_pager), root)) {
            val height = view.height
            if (height > 0) view.layoutParams = view.layoutParams.apply { this.height = height }
        }
    }

    private fun scheduleCardCleanup(exit: CardExit) {
        // Keep the view until its picture was taken, the card is drawn above it
        (exit.root.parent as? ViewGroup)?.let { parent ->
            parent.startViewTransition(exit.root)
            exit.parent = parent
        }
        // If no frame is drawn, for example when the screen goes off
        cardHandler.postDelayed(cardCleanup, CARD_CLEANUP_FALLBACK_MS)
        val choreographer = Choreographer.getInstance()
        choreographer.postFrameCallback {
            choreographer.postFrameCallback {
                if (cardExit === exit) {
                    cardHandler.removeCallbacks(cardCleanup)
                    // After the card appeared
                    cardHandler.postDelayed(cardCleanup, CARD_CLEANUP_MS)
                }
            }
        }
    }

    private fun finishCardExit() {
        val exit = cardExit ?: return
        cardExit = null
        cardHandler.removeCallbacks(cardCleanup)
        try {
            if (exit.isPaused) {
                exit.adapter.freeze()
                exit.adapter.remember()?.let { exit.model.saveLast(it) }
                exit.model.saveWatched()
                exit.adapter.isResumed = false
                if (exit.isDestroyed) exit.adapter.rest()
            }
        } finally {
            exit.adapter.endCardPause()
            exit.parent?.endViewTransition(exit.root)
            exit.parent = null
        }
    }

    /** The next video takes its place at once */
    private fun hide(video: ShortVideo) {
        val main = activity as? MainActivity ?: return
        main.viewModel.setStatus(video.card, WatchType.HIDDEN, main)
        viewModel.remove(video)
        binding?.shortsPager?.apply {
            post {
                viewModel.onPageChanged(currentItem)
                this@ShortsFragment.adapter?.current = currentItem
                this@ShortsFragment.adapter?.resume()
            }
        }
    }

    private fun play() {
        if (viewModel.playlist == null && viewModel.items.value.isNullOrEmpty() &&
            (viewModel.status.value?.isDone == true || emptyWatchdogShown)
        ) {
            emptyWatchdogShown = false
            emptySinceMs = 0L
            viewModel.retry()
        } else {
            viewModel.start()
        }
        adapter?.isWaiting = false
        updateStatus()
    }

    private fun updateStatus() {
        val binding = binding ?: return
        val isEmpty = viewModel.items.value.isNullOrEmpty()
        val status = viewModel.status.value ?: return
        val isNothing = isEmpty && (status.isDone || emptyWatchdogShown)
        binding.shortsFirst.root.isVisible = isEmpty
        binding.shortsFirst.shortSites.isVisible = viewModel.playlist == null
        if (isNothing) showCover(null)
        binding.shortsLoading.isVisible = viewModel.playlist == null && isEmpty && !isNothing &&
                (viewModel.isWanted || viewModel.isCoverRead && viewModel.cover.value == null)
        binding.shortsStatus.isVisible = isNothing
        binding.shortsRetry.isVisible = isNothing && viewModel.playlist == null
        binding.shortsDiagSummary.isVisible = isNothing && viewModel.playlist == null
        binding.shortsLogActions.isVisible = isNothing && viewModel.playlist == null
        if (isNothing) {
            binding.shortsStatus.setText(
                if (viewModel.playlist == null) R.string.shorts_nothing else R.string.liked_empty
            )
            if (viewModel.playlist == null) {
                binding.shortsDiagSummary.text = ShortsDiagnostics.formatUiSummary()
            }
        }
    }

    private fun onOptionsChanged() {
        viewModel.applyOptionsChanged()
        adapter?.resume()
    }

    private var sourcesDialogOpen = false

    private fun pickSites() {
        val activity = activity ?: return
        val old = PlusSettings.shortsSites.toSet()
        val oldArchived = PlusSettings.archivedFeedSites
        val currentSite = viewModel.items.value
            ?.getOrNull(binding?.shortsPager?.currentItem ?: viewModel.position)
            ?.card?.apiName
            ?: viewModel.cover.value?.card?.apiName
        val genresChanged = booleanArrayOf(false)
        val filtersChanged = booleanArrayOf(false)
        if (sourcesDialogOpen) return
        sourcesDialogOpen = true
        val pausedAdapter = adapter
        val wasPlaying = pausedAdapter?.pauseForSources() ?: false
        try {
        SourcesDialog(
            activity, old, TvType.entries.toList(), { _, _ -> }, isSortable = false,
            score = { VerticalCounter.estimate(it).toLong() },
            topSite = currentSite, selectedFirst = true,
            onGenresChanged = { genresChanged[0] = true },
            onFeedFiltersChanged = { filtersChanged[0] = true },
        ) { selected, _ ->
          try {
            if (selected == old && PlusSettings.archivedFeedSites == oldArchived) {
                if (binding == null) return@SourcesDialog
                // Length, quality, vertical, and tag/block changes re-filter upcoming queue immediately
                if (filtersChanged[0] || genresChanged[0]) onOptionsChanged()
                return@SourcesDialog
            }
            PlusSettings.shortsSites = selected.toList()
            // May be closed because the page itself was closed
            if (binding == null) return@SourcesDialog
            if (!viewModel.isWanted) PlusSettings.shortsLast = null
            viewModel.changeSites()
          } finally {
            sourcesDialogOpen = false
            pausedAdapter?.finishSourcesPause(wasPlaying && !pendingStop)
          }
        }.show()
        } catch (t: Throwable) {
            sourcesDialogOpen = false
            pausedAdapter?.finishSourcesPause(wasPlaying && !pendingStop)
            throw t
        }
    }

    override fun onResume() {
        super.onResume()
        ShortsShared.prewarmGlobalTags()
        if (cardExit?.isPaused == true) finishCardExit()
        viewModel.openedOwnCard = false
        if (isLeaving) binding?.root?.let { root ->
            for (view in listOf(root.findViewById<View>(R.id.shorts_pager), root)) view.layoutParams =
                view.layoutParams.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
        }
        isLeaving = false
        viewModel.isOpen = true
        // Resume automatically if the user returned within 5 seconds (stays muted by default)
        val returnedQuickly = viewModel.leftAtMs > 0L &&
            (android.os.SystemClock.elapsedRealtime() - viewModel.leftAtMs) < 5_000L
        val stopOnReturn = viewModel.wasLeft && !viewModel.goesOn && !returnedQuickly
        viewModel.goesOn = false
        viewModel.players.keep()
        val current = adapter
        val root = binding?.root
        val generation = ++resumeGeneration
        pendingStop = pendingStop || stopOnReturn
        if (current != null && root != null) {
            viewModel.applyStopWords()
            viewModel.applyHistory()
            if (pendingStop) {
                pendingStop = false
                current.stop()
            }
            current.deferFirstFrame = false
            current.isResumed = true
            root.removeCallbacks(progress)
            root.post(progress)
        }
    }

    private var resumeGeneration = 0
    private var pendingStop = false

    override fun onPause() {
        resumeGeneration++
        if (isShortsFullscreen) {
            isShortsFullscreen = false
            adapter?.isFullscreen = false
        }
        super.onPause()
        adapter?.isMoving = false
        viewModel.isOpen = false
        if (viewModel.isWanted) {
            viewModel.wasLeft = true
            viewModel.leftAtMs = android.os.SystemClock.elapsedRealtime()
        }
        cardExit?.let { exit ->
            exit.isPaused = true
            exit.adapter.pauseForCard()
            binding?.root?.removeCallbacks(progress)
            scheduleCardCleanup(exit)
            return
        }
        // Capture the live TextureView frame into shortPoster before the surface is torn down in
        // background so returning to CloudStream+ never flashes black before ExoPlayer re-renders.
        adapter?.freeze()
        adapter?.remember()?.let { viewModel.saveLast(it) }
        viewModel.saveWatched()
        adapter?.isResumed = false
        binding?.root?.removeCallbacks(progress)
        binding?.root?.removeCallbacks(giveUpWaiting)
    }

    override fun onStop() {
        super.onStop()
        // Release idle/non-current ExoPlayers without destroying the current video's kept frame/poster
        adapter?.savePositions()
        viewModel.players.saveIdlePositions()
        val exit = cardExit
        if (exit == null || !exit.isPaused) {
            val current = adapter?.currentVideo()
            viewModel.players.trim(current)
            viewModel.players.releaseIdleOnly()
            viewModel.players.scheduleIdleRelease()
        }
    }

    override fun onDestroyView() {
        if (isShortsFullscreen) {
            isShortsFullscreen = false
            adapter?.isFullscreen = false
        }
        val exit = cardExit
        if (exit != null && exit.isPaused && exit.adapter === adapter) {
            exit.isDestroyed = true
        } else adapter?.rest()
        binding?.root?.removeCallbacks(emptyWatchdog)
        super.onDestroyView()
    }
}
