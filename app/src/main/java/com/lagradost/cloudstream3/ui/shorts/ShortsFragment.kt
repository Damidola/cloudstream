package com.lagradost.cloudstream3.ui.shorts

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
import com.lagradost.cloudstream3.ui.search.SourcesDialog
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.QualityLimit
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import kotlin.math.abs

/** Short videos of all sites, swipe up for the next one */
open class ShortsFragment : BaseFragment<FragmentShortsBinding>(
    BindingCreator.Inflate(FragmentShortsBinding::inflate)
) {
    companion object {
        /** The app itself opens the tab, then nothing plays before it is touched */
        var isReopened = false
    }

    private val feedModel: ShortsViewModel by activityViewModels()
    protected open val viewModel: ShortsViewModel get() = feedModel
    private var adapter: ShortsAdapter? = null

    private val progress = object : Runnable {
        override fun run() {
            adapter?.updateProgress()
            binding?.root?.postDelayed(this, 250)
        }
    }

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        /** Otherwise the page was changed by us */
        private var isTouched = false

        override fun onPageScrollStateChanged(state: Int) {
            if (state == ViewPager2.SCROLL_STATE_DRAGGING) isTouched = true
            if (state == ViewPager2.SCROLL_STATE_IDLE) isTouched = false
        }

        override fun onPageScrolled(position: Int, offset: Float, offsetPixels: Int) {
            val moved = abs(position + offset - (adapter?.current ?: return))
            adapter?.onMoved(moved)
            binding?.shortsPlay?.alpha = (1 - moved * FADE_SPEED).coerceAtLeast(0f)
        }

        override fun onPageSelected(position: Int) {
            viewModel.onPageChanged(position)
            adapter?.current = position
            // Whoever swipes on wants to see the next one, without touching the button first
            if (isTouched && adapter?.isWaiting == true) play()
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
            onHide = if (viewModel.playlist == null) ({ hide(it) }) else null,
            onPlay = { play() },
            onError = { position -> onVideoError(position) }
        )
        this.adapter = adapter
        binding.shortsPager.offscreenPageLimit = 1
        binding.shortsPager.adapter = adapter
        // Changes would blink
        (binding.shortsPager.getChildAt(0) as? RecyclerView)?.itemAnimator = null
        binding.shortsPager.registerOnPageChangeCallback(pageCallback)

        binding.shortsSettings.setOnClickListener { openSettings() }

        viewModel.isOpen = true
        val isFeed = viewModel.playlist == null
        if (isReopened && isFeed) viewModel.preload() else viewModel.start()
        if (isFeed) isReopened = false
        adapter.isWaiting = !viewModel.isWanted
        binding.shortsPlay.setOnClickListener { play() }
        observe(viewModel.cover) { cover ->
            binding.shortsCover.scaleType = if (cover?.isVertical == false)
                ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            binding.shortsCover.setImageBitmap(cover?.image)
        }
        var isRestored = false
        observe(viewModel.items) { items ->
            // Some of them are gone, so the current one has another place now
            if (items.size < adapter.itemCount) isRestored = false
            adapter.submit(items)
            // Also when the tab was opened again
            if (!isRestored && items.isNotEmpty()) {
                isRestored = true
                val position = viewModel.position.coerceIn(items.indices)
                binding.shortsPager.setCurrentItem(position, false)
                adapter.current = position
            }
            updateStatus()
        }
        observe(viewModel.status) { updateStatus() }
    }

    /** A second touch would open the page twice */
    private var isLeaving = false

    private fun openPage(video: ShortVideo) {
        if (isLeaving || !isResumed) return
        isLeaving = true
        // The picture stays until the page is there, and is there again on the way back
        adapter?.freeze()
        // The bar at the bottom goes away, and the picture must not grow with it
        binding?.root?.let { root ->
            for (view in listOf(root.findViewById<View>(R.id.shorts_pager), root)) {
                val height = view.height
                if (height > 0) view.layoutParams = view.layoutParams.apply { this.height = height }
            }
        }
        loadSearchResult(video.card)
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
        binding.shortsPlay.isVisible = !viewModel.isWanted && !isNothing
        binding.shortsCover.isVisible = isEmpty
        binding.shortsSettings.isVisible = isEmpty && viewModel.playlist == null
        binding.shortsLoading.isVisible = isEmpty && viewModel.isWanted && !status.isDone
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

        val sites = PlusSettings.shortsSites
        val categories = PlusSettings.shortsCategories
        fun countOf(list: List<*>) = if (list.isEmpty()) "" else " · ${list.size}"
        sheet.shortsSites.text = getString(R.string.sources) + countOf(sites)
        sheet.shortsSites.setOnClickListener {
            dialog.dismissSafe()
            pickSites()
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
                    seconds < 60 -> getString(R.string.shorts_seconds, seconds)
                    else -> getString(R.string.search_length_up_to, seconds / 60)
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
        viewModel.countVertical()
        SourcesDialog(
            activity, old, TvType.entries.toList(), { _, _ -> }, isSortable = false,
            note = { viewModel.verticalText(it) }, noteChanges = viewModel.counted,
            score = { VerticalCounter.estimate(it).toLong() }
        ) { selected, _ ->
            viewModel.stopCounting()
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
        if (isLeaving) binding?.root?.let { root ->
            for (view in listOf(root.findViewById<View>(R.id.shorts_pager), root)) view.layoutParams =
                view.layoutParams.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
        }
        isLeaving = false
        viewModel.isOpen = true
        // Whoever comes back starts it by hand
        if (viewModel.wasLeft) adapter?.stop()
        adapter?.isResumed = true
        binding?.root?.post(progress)
    }

    override fun onPause() {
        super.onPause()
        viewModel.isOpen = false
        if (viewModel.isWanted) viewModel.wasLeft = true
        adapter?.remember()?.let { viewModel.saveLast(it) }
        viewModel.saveWatched()
        adapter?.isResumed = false
        binding?.root?.removeCallbacks(progress)
    }

    override fun onDestroyView() {
        binding?.shortsPager?.unregisterOnPageChangeCallback(pageCallback)
        adapter?.leave()
        binding?.shortsPager?.adapter = null
        adapter = null
        super.onDestroyView()
    }
}
