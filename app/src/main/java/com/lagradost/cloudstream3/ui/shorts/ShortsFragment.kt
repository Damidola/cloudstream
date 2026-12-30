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
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentShortsBinding
import com.lagradost.cloudstream3.databinding.ShortsSettingsBinding
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.home.CustomHomeDialog
import com.lagradost.cloudstream3.ui.search.SearchFilterSheets
import com.lagradost.cloudstream3.ui.search.SourcesDialog
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.QualityLimit
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import kotlin.math.abs

/** The card has appeared by then, the feed can keep its picture and players */
private const val CARD_CLEANUP_MS = 200L
private const val CARD_CLEANUP_FALLBACK_MS = 1_000L

/** What was on screen before stays until the first video is known, but never longer */
private const val OPEN_MS = 500L

/** Short videos of all sites, swipe up for the next one */
open class ShortsFragment : BaseFragment<FragmentShortsBinding>(
    BindingCreator.Inflate(FragmentShortsBinding::inflate)
) {
    private val feedModel: ShortsViewModel by activityViewModels()
    protected open val viewModel: ShortsViewModel get() = feedModel
    private var adapter: ShortsAdapter? = null

    private val progress = object : Runnable {
        override fun run() {
            adapter?.updateProgress()
            binding?.root?.postDelayed(this, 250)
        }
    }

    /** More was found while a page moved. Adding it would let the page stutter. */
    private var showWaiting: (() -> Unit)? = null

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrollStateChanged(state: Int) {
            adapter?.isMoving = state != ViewPager2.SCROLL_STATE_IDLE
            if (state == ViewPager2.SCROLL_STATE_IDLE) binding?.shortsPager?.post { showWaiting?.invoke() }
        }

        override fun onPageScrolled(position: Int, offset: Float, offsetPixels: Int) {
            val moved = abs(position + offset - (adapter?.current ?: return))
            adapter?.onMoved(moved)
        }

        override fun onPageSelected(position: Int) {
            viewModel.onPageChanged(position)
            adapter?.current = position
        }
    }

    /** The video fills everything */
    override fun fixLayout(view: View) = Unit

    private fun onVideoError(position: Int) {
        if (position != binding?.shortsPager?.currentItem) return
        val video = viewModel.items.value?.getOrNull(position) ?: return
        viewModel.renew(video) {
            val pager = binding?.shortsPager
            if (pager != null && position == pager.currentItem &&
                position + 1 < (pager.adapter?.itemCount ?: 0)
            ) pager.setCurrentItem(position + 1, true)
        }
    }

    override fun onBindingCreated(binding: FragmentShortsBinding) {
        val adapter = ShortsAdapter(
            viewModel.players,
            onOpen = { openPage(it) },
            onSettings = if (viewModel.playlist == null) ({ openSettings() }) else null,
            onSites = if (viewModel.playlist == null) ({ pickSites() }) else null,
            onPlay = { play() },
            onError = { position -> onVideoError(position) }
        )
        this.adapter = adapter
        binding.shortsPager.offscreenPageLimit = 1
        binding.shortsPager.adapter = adapter
        // Changes would blink
        (binding.shortsPager.getChildAt(0) as? RecyclerView)?.itemAnimator = null
        binding.shortsPager.registerOnPageChangeCallback(pageCallback)

        binding.shortsFirst.apply {
            shortVideo.isVisible = false
            shortSettings.setOnClickListener { openSettings() }
            shortSites.setOnClickListener { pickSites() }
        }

        prepare(adapter)
        val isFeed = viewModel.playlist == null
        // Everything that is not a button, there is no sign for it in the middle of the picture
        binding.shortsFirst.root.setOnClickListener { play() }
        // The tab opens with the video on it
        Covers.hold(binding.root, OPEN_MS) {
            viewModel.isCoverRead || !isFeed || !viewModel.items.value.isNullOrEmpty()
        }
        observe(viewModel.cover) { showCover(it) }
        var isRestored = false
        fun show(items: List<ShortVideo>) {
            showWaiting = null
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
                adapter.current < adapter.itemCount - 2
            ) showWaiting = { show(items) } else show(items)
        }
        observe(viewModel.status) { updateStatus() }
    }

    private fun prepare(adapter: ShortsAdapter) {
        viewModel.isOpen = true
        // After the start of the app nothing plays before the button was touched
        if (viewModel.playlist == null) {
            viewModel.preload()
            viewModel.applyHistory()
        } else viewModel.start()
        adapter.isWaiting = !viewModel.isWanted
    }

    override val keepsView get() = true

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        if (cardExit?.isPaused == true) finishCardExit()
        return super.onCreateView(inflater, container, savedInstanceState)
    }

    override fun onShownAgain(binding: FragmentShortsBinding) {
        prepare(adapter ?: return)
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
        for (view in listOf(shortPoster, shortInfo, shortLike, shortOpen, shortSound, shortBar))
            view.isVisible = cover != null
        showTimes(
            cover?.positionMs ?: 0, cover?.durationMs ?: 0,
            cover != null && cover.durationMs > 0 && PlusSettings.shortsTime
        )
        if (cover == null) return@apply shortPoster.setImageDrawable(null)
        showCard(cover.card, cover.isVertical, cover.image)
        showInfo(cover.card, cover.info)
        drawLiked(LikedVideos.isLiked(cover.card))
        showSound(viewModel.players.isMuted)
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
        val feed = adapter
        val root = binding?.root
        if (feed != null && root != null && activity is MainActivity) {
            finishCardExit()
            cardExit = CardExit(feed, viewModel, root)
            // The card opens first, everything the feed needs for coming back waits
            loadSearchResult(video.card)
            feed.pauseForCard()
            fixHeight(root)
            return
        }
        // The picture stays until the page is there, and is there again on the way back
        adapter?.freeze()
        root?.let { fixHeight(it) }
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
        viewModel.start()
        adapter?.isWaiting = false
        updateStatus()
    }

    private fun updateStatus() {
        val binding = binding ?: return
        val isEmpty = viewModel.items.value.isNullOrEmpty()
        val status = viewModel.status.value ?: return
        val isNothing = isEmpty && status.isDone
        binding.shortsFirst.root.isVisible = isEmpty
        binding.shortsFirst.shortSettings.isVisible = viewModel.playlist == null
        binding.shortsFirst.shortSites.isVisible = viewModel.playlist == null
        if (isNothing) showCover(null)
        binding.shortsLoading.isVisible = isEmpty && !status.isDone &&
                (viewModel.isWanted || viewModel.isCoverRead && viewModel.cover.value == null)
        binding.shortsStatus.isVisible = isNothing
        if (isNothing) binding.shortsStatus.setText(
            if (viewModel.playlist == null) R.string.shorts_nothing else R.string.liked_empty
        )
    }

    private fun openSettings() {
        val activity = activity ?: return
        // Nothing there is about the liked videos
        if (viewModel.playlist != null) return
        val dialog = BottomSheetDialog(activity)
        val sheet = ShortsSettingsBinding.inflate(LayoutInflater.from(activity))
        dialog.setContentView(sheet.root)
        var isChanged = false

        val categories = PlusSettings.shortsCategories
        fun countOf(list: List<*>) = if (list.isEmpty()) "" else " · ${list.size}"
        // The one behind the sheet
        val video = viewModel.items.value?.getOrNull(binding?.shortsPager?.currentItem ?: -1)
        sheet.shortsHide.isVisible = video != null
        sheet.shortsHide.setOnClickListener {
            dialog.dismissSafe()
            if (video != null) hide(video)
        }
        sheet.shortsCategories.text = getString(R.string.shorts_categories) + countOf(categories)
        sheet.shortsCategories.setOnClickListener {
            dialog.dismissSafe()
            pickCategories()
        }

        sheet.shortsLength.apply {
            val lengths = ShortsFilter.LENGTHS
            valueFrom = 0f
            valueTo = lengths.lastIndex.toFloat()
            stepSize = 1f
            fun bindTitle() {
                val seconds = lengths[value.toInt()]
                sheet.shortsLengthTitle.text = getString(R.string.shorts_length) + ": " + when {
                    seconds == 0 -> getString(R.string.search_any)
                    else -> getString(
                        R.string.search_length_up_to, SearchFilterSheets.timeName(activity, seconds)
                    )
                }
            }
            val old = PlusSettings.shortsSeconds
            value = (if (old == 0) lengths.lastIndex
            else lengths.indexOfLast { it in 1..old }.coerceAtLeast(0)).toFloat()
            bindTitle()
            addOnChangeListener { _, _, isTouched ->
                bindTitle()
                if (!isTouched) return@addOnChangeListener
                PlusSettings.shortsSeconds = lengths[value.toInt()]
                isChanged = true
            }
        }

        // Slider with the qualities, the lowest one means any
        val qualities = ShortsFilter.QUALITIES
            .filter { PlusSettings.above1080 || it <= QualityLimit.LIMIT }
        sheet.shortsQuality.apply {
            valueFrom = 0f
            valueTo = qualities.lastIndex.toFloat()
            stepSize = 1f
            fun indexOf(quality: Int) =
                qualities.indexOfLast { it <= quality }.coerceAtLeast(0).toFloat()
            setValues(
                minOf(indexOf(PlusSettings.shortsMinQuality), indexOf(PlusSettings.shortsMaxQuality)),
                indexOf(PlusSettings.shortsMaxQuality)
            )
            fun min() = values.first().toInt()
            fun max() = qualities[values.last().toInt()]
            fun bindTitle() {
                sheet.shortsQualityTitle.text = getString(R.string.shorts_quality) + ": " +
                        if (min() == 0) "≤ ${max()}p" else "${qualities[min()]}p – ${max()}p"
            }
            bindTitle()
            addOnChangeListener { _, _, isTouched ->
                bindTitle()
                if (!isTouched) return@addOnChangeListener
                PlusSettings.shortsMinQuality = if (min() == 0) 0 else qualities[min()]
                PlusSettings.shortsMaxQuality = max()
                isChanged = true
            }
        }

        sheet.shortsVertical.isChecked = PlusSettings.shortsVertical
        sheet.shortsMixed.isVisible = PlusSettings.shortsVertical
        sheet.shortsVertical.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.shortsVertical = isChecked
            sheet.shortsMixed.isVisible = isChecked
            isChanged = true
        }
        sheet.shortsMixed.isChecked = PlusSettings.shortsMixed
        sheet.shortsMixed.setOnCheckedChangeListener { _, isChecked ->
            // Is used at once, so nothing has to start again
            PlusSettings.shortsMixed = isChecked
        }
        sheet.shortsFilters.isChecked = PlusSettings.shortsFilters
        sheet.shortsFilters.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.shortsFilters = isChecked
            // Turning the filters off for all shorts also turns off those of single sources
            if (!isChecked) PlusSettings.clearShortsFilterSites()
            StopWords.changed()
            isChanged = true
        }
        sheet.shortsTime.isChecked = PlusSettings.shortsTime
        sheet.shortsTime.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.shortsTime = isChecked
        }
        sheet.shortsHistory.setOnClickListener {
            dialog.dismissSafe()
            ShortsHistoryDialog(activity, ShortsHistory) {
                viewModel.forgetWatched()
                if (this.binding != null) onOptionsChanged()
            }.show()
        }
        sheet.shortsForget.setText(R.string.shorts_forget)
        sheet.shortsForget.setOnClickListener {
            viewModel.forgetWatched()
            isChanged = true
            dialog.dismissSafe()
        }
        // Not after every single change
        dialog.setOnDismissListener { if (isChanged && this.binding != null) onOptionsChanged() }
        dialog.show()
    }

    private fun pickCategories() {
        val activity = activity ?: return
        CustomHomeDialog(
            activity, activity.filterProviderByPreferredMedia().distinctBy { it.name },
            isHome = false, initial = PlusSettings.shortsCategories
        ) { rows ->
            PlusSettings.shortsCategories = rows
            if (binding != null) onOptionsChanged()
        }.show()
    }

    private fun onOptionsChanged() {
        // What was on screen may not fit to this
        if (!viewModel.isWanted) PlusSettings.shortsLast = null
        viewModel.restart()
        adapter?.resume()
    }

    private fun pickSites() {
        val activity = activity ?: return
        val old = PlusSettings.shortsSites.toSet()
        val currentSite = viewModel.items.value
            ?.getOrNull(binding?.shortsPager?.currentItem ?: viewModel.position)
            ?.card?.apiName
            ?: viewModel.cover.value?.card?.apiName
        viewModel.countVertical()
        val genresChanged = booleanArrayOf(false)
        SourcesDialog(
            activity, old, TvType.entries.toList(), { _, _ -> }, isSortable = false,
            note = { viewModel.verticalText(it) }, noteChanges = viewModel.counted,
            score = { VerticalCounter.estimate(it).toLong() },
            topSite = currentSite, selectedFirst = true,
            onGenresChanged = { genresChanged[0] = true },
        ) { selected, _ ->
            viewModel.stopCounting()
            if (selected == old && genresChanged[0]) {
                if (binding != null) {
                    if (!viewModel.isWanted) PlusSettings.shortsLast = null
                    viewModel.changeSites()
                }
                return@SourcesDialog
            }
            if (selected == old) return@SourcesDialog
            PlusSettings.shortsSites = selected.toList()
            val hadCategories = PlusSettings.shortsCategories.isNotEmpty()
            PlusSettings.shortsCategories = emptyList()
            // May be closed because the page itself was closed
            if (binding == null) return@SourcesDialog
            if (hadCategories) onOptionsChanged() else {
                if (!viewModel.isWanted) PlusSettings.shortsLast = null
                viewModel.changeSites()
            }
        }.show()
    }

    override fun onResume() {
        super.onResume()
        if (cardExit?.isPaused == true) finishCardExit()
        viewModel.applyStopWords()
        viewModel.applyHistory()
        viewModel.openedOwnCard = false
        if (isLeaving) binding?.root?.let { root ->
            for (view in listOf(root.findViewById<View>(R.id.shorts_pager), root)) view.layoutParams =
                view.layoutParams.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
        }
        isLeaving = false
        viewModel.isOpen = true
        // Whoever comes back starts it by hand, but the page of a video is not another place
        if (viewModel.wasLeft && !viewModel.goesOn) adapter?.stop()
        viewModel.goesOn = false
        adapter?.isResumed = true
        binding?.root?.post(progress)
    }

    override fun onPause() {
        super.onPause()
        adapter?.isMoving = false
        viewModel.isOpen = false
        if (viewModel.isWanted) viewModel.wasLeft = true
        cardExit?.let { exit ->
            exit.isPaused = true
            exit.adapter.pauseForCard()
            binding?.root?.removeCallbacks(progress)
            scheduleCardCleanup(exit)
            return
        }
        adapter?.remember()?.let { viewModel.saveLast(it) }
        viewModel.saveWatched()
        adapter?.isResumed = false
        binding?.root?.removeCallbacks(progress)
    }

    override fun onDestroyView() {
        val exit = cardExit
        if (exit != null && exit.isPaused && exit.adapter === adapter) {
            exit.isDestroyed = true
        } else adapter?.rest()
        super.onDestroyView()
    }
}
