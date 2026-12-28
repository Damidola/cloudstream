package com.lagradost.cloudstream3.ui.shorts

import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentShortsBinding
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.databinding.ShortsSettingsBinding
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.home.CustomHomeDialog
import com.lagradost.cloudstream3.ui.search.SourcesDialog
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.QualityLimit
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** Short videos of all sites, swipe up for the next one */
class ShortsFragment : BaseFragment<FragmentShortsBinding>(
    BindingCreator.Inflate(FragmentShortsBinding::inflate)
) {
    companion object {
        /** The app itself opens the tab, then nothing plays before it is touched */
        var isReopened = false
    }

    private val viewModel: ShortsViewModel by activityViewModels()
    private var adapter: ShortsAdapter? = null

    private val progress = object : Runnable {
        override fun run() {
            adapter?.updateProgress()
            binding?.root?.postDelayed(this, 250)
        }
    }

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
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
            onSave = { (activity as? MainActivity)?.loadPopup(it.card) },
            onSettings = { openSettings() },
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
        if (isReopened) viewModel.preload() else viewModel.start()
        isReopened = false
        adapter.isWaiting = !viewModel.isWanted
        binding.shortsPlay.setOnClickListener { play() }
        observe(viewModel.cover) { cover ->
            binding.shortsCover.scaleType = if (cover?.isVertical == false)
                ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            binding.shortsCover.setImageBitmap(cover?.image)
        }
        var isRestored = false
        observe(viewModel.items) { items ->
            adapter.submit(items)
            // The tab was opened again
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
        loadSearchResult(video.card)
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
        binding.shortsSettings.isVisible = isEmpty
        binding.shortsLoading.isVisible = isEmpty && viewModel.isWanted && !status.isDone
        binding.shortsStatus.isVisible = isNothing
        if (isNothing) binding.shortsStatus.setText(R.string.shorts_nothing)
    }

    private fun openSettings() {
        val activity = activity ?: return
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

        fun bindLengths() {
            sheet.shortsLengths.removeAllViews()
            for (minutes in listOf(1, 5, 0)) {
                val chip: Chip = SearchFilterChipBinding.inflate(
                    LayoutInflater.from(activity), sheet.shortsLengths, false
                ).root
                chip.text = if (minutes == 0) getString(R.string.search_any)
                else getString(R.string.search_length_up_to, minutes)
                chip.isChecked = PlusSettings.shortsMinutes == minutes
                chip.setOnClickListener {
                    if (PlusSettings.shortsMinutes != minutes) isChanged = true
                    PlusSettings.shortsMinutes = minutes
                    bindLengths()
                }
                sheet.shortsLengths.addView(chip)
            }
        }
        bindLengths()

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
        sheet.shortsVertical.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.shortsVertical = isChecked
            isChanged = true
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
    }

    private fun pickSites() {
        val activity = activity ?: return
        val old = PlusSettings.shortsSites.toSet()
        SourcesDialog(
            activity, old, TvType.entries.toList(), { _, _ -> }, isSortable = false,
            note = { site ->
                VerticalCounter.of(site)
                    ?.let { getString(R.string.shorts_vertical_count, it.vertical, it.checked) }
            }
        ) { selected, _ ->
            if (selected == old) return@SourcesDialog
            PlusSettings.shortsSites = selected.toList()
            PlusSettings.shortsCategories = emptyList()
            // May be closed because the page itself was closed
            if (binding != null) onOptionsChanged()
        }.show()
    }

    override fun onResume() {
        super.onResume()
        isLeaving = false
        viewModel.isOpen = true
        adapter?.isResumed = true
        binding?.root?.post(progress)
    }

    override fun onPause() {
        super.onPause()
        viewModel.isOpen = false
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
