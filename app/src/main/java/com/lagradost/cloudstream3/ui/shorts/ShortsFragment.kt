package com.lagradost.cloudstream3.ui.shorts

import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.chip.Chip
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentShortsBinding
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.search.SourcesDialog
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard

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
            viewModel.position = position
            adapter?.current = position
        }
    }

    override fun fixLayout(view: View) {
        binding?.shortsTop?.let { fixSystemBarsPadding(it, padBottom = false) }
    }

    override fun onBindingCreated(binding: FragmentShortsBinding) {
        val adapter = ShortsAdapter(
            onOpen = { loadSearchResult(it.card) },
            onSave = { (activity as? MainActivity)?.loadPopup(it.card) },
            onError = { position ->
                val pager = this.binding?.shortsPager
                if (pager != null && position == pager.currentItem &&
                    position + 1 < (pager.adapter?.itemCount ?: 0)
                ) pager.setCurrentItem(position + 1, true)
            }
        )
        this.adapter = adapter
        binding.shortsPager.offscreenPageLimit = 1
        binding.shortsPager.adapter = adapter
        binding.shortsPager.registerOnPageChangeCallback(pageCallback)

        binding.shortsQuery.setText(PlusSettings.shortsQuery)
        binding.shortsQuery.setOnEditorActionListener { field, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            PlusSettings.shortsQuery = field.text.toString().trim()
            field.clearFocus()
            hideKeyboard(field)
            viewModel.restart()
            true
        }
        bindOptions()

        viewModel.isOpen = true
        viewModel.startIfNeeded()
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
        binding.shortsStatus.isVisible = isEmpty
        binding.shortsLoading.isVisible = isEmpty && !status.isDone
        binding.shortsStatus.text =
            if (status.isDone) getString(R.string.shorts_nothing)
            else getString(R.string.shorts_searching, status.checked)
    }

    private fun addChip(text: String, isActive: Boolean, onClick: () -> Unit) {
        val group = binding?.shortsOptions ?: return
        val chip: Chip =
            SearchFilterChipBinding.inflate(LayoutInflater.from(group.context), group, false).root
        chip.text = text
        chip.isChecked = isActive
        chip.setOnClickListener { onClick() }
        group.addView(chip)
    }

    private fun bindOptions() {
        binding?.shortsOptions?.removeAllViews()
        for (minutes in listOf(1, 5, 0)) {
            val name = if (minutes == 0) getString(R.string.search_any)
            else getString(R.string.search_length_up_to, minutes)
            addChip(name, PlusSettings.shortsMinutes == minutes) {
                PlusSettings.shortsMinutes = minutes
                onOptionsChanged()
            }
        }
        addChip(getString(R.string.shorts_vertical), PlusSettings.shortsVertical) {
            PlusSettings.shortsVertical = !PlusSettings.shortsVertical
            onOptionsChanged()
        }
        val sites = PlusSettings.shortsSites
        val count = if (sites.isEmpty()) "" else " (${sites.size})"
        addChip(getString(R.string.sources) + count, sites.isNotEmpty()) { pickSites() }
    }

    private fun onOptionsChanged() {
        bindOptions()
        viewModel.restart()
    }

    private fun pickSites() {
        val activity = activity ?: return
        val old = PlusSettings.shortsSites.toSet()
        SourcesDialog(activity, old, TvType.entries.toList(), { _, _ -> }) { selected, _ ->
            if (selected == old) return@SourcesDialog
            PlusSettings.shortsSites = selected.toList()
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
