package com.lagradost.cloudstream3.ui.shorts

import android.view.LayoutInflater
import android.view.View
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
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
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding

/** Short videos of all sites, swipe up for the next one */
class ShortsFragment : BaseFragment<FragmentShortsBinding>(
    BindingCreator.Inflate(FragmentShortsBinding::inflate)
) {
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

    override fun fixLayout(view: View) {
        binding?.shortsTop?.let { fixSystemBarsPadding(it, padBottom = false) }
    }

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
            onOpen = { loadSearchResult(it.card) },
            onSave = { (activity as? MainActivity)?.loadPopup(it.card) },
            onError = { position -> onVideoError(position) }
        )
        this.adapter = adapter
        binding.shortsPager.offscreenPageLimit = 1
        binding.shortsPager.adapter = adapter
        binding.shortsPager.registerOnPageChangeCallback(pageCallback)

        binding.shortsSettings.setOnClickListener { openSettings() }

        viewModel.isOpen = true
        // Nothing is loaded after the start of the app until it is wanted
        binding.shortsPlay.setOnClickListener {
            viewModel.start()
            updateStatus()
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

    private fun updateStatus() {
        val binding = binding ?: return
        val isEmpty = viewModel.items.value.isNullOrEmpty()
        val status = viewModel.status.value ?: return
        binding.shortsPlay.isVisible = !viewModel.isStarted
        if (!viewModel.isStarted) {
            binding.shortsStatus.isVisible = false
            binding.shortsLoading.isVisible = false
            return
        }
        binding.shortsStatus.isVisible = isEmpty
        binding.shortsLoading.isVisible = isEmpty && !status.isDone
        binding.shortsStatus.text =
            if (status.isDone) getString(R.string.shorts_nothing)
            else getString(R.string.shorts_searching, status.checked)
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
        if (viewModel.isStarted) viewModel.restart()
        // What was on screen may not fit to this
        else PlusSettings.shortsLast = null
    }

    private fun pickSites() {
        val activity = activity ?: return
        val old = PlusSettings.shortsSites.toSet()
        SourcesDialog(activity, old, TvType.entries.toList(), { _, _ -> }) { selected, _ ->
            if (selected == old) return@SourcesDialog
            PlusSettings.shortsSites = selected.toList()
            PlusSettings.shortsCategories = emptyList()
            // May be closed because the page itself was closed
            if (binding != null) onOptionsChanged()
        }.show()
    }

    override fun onResume() {
        super.onResume()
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
        binding?.shortsPager?.adapter = null
        adapter?.release()
        adapter = null
        super.onDestroyView()
    }
}
