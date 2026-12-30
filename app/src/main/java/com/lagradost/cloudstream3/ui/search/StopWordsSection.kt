package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.google.android.material.chip.Chip
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.PluginSettingsBinding
import com.lagradost.cloudstream3.databinding.PluginSettingsChoiceBinding
import com.lagradost.cloudstream3.databinding.PluginSettingsWordsBinding
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.StopWords
import com.lagradost.cloudstream3.ui.fullScreenDialog
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** All words that leave out a video, a touch takes one away and more can be typed
 * @param own Those that the plugins bring
 * @param canAdd If not they can only be taken away */
class StopWordsSection(
    private val inflater: LayoutInflater,
    parent: ViewGroup,
    @StringRes private val title: Int,
    @StringRes about: Int,
    private val own: List<String>,
    canAdd: Boolean = true,
    private val read: () -> StopWords.Changes,
    private val write: (StopWords.Changes) -> Unit
) {
    private val binding = PluginSettingsWordsBinding.inflate(inflater, parent, true)
    private var shown: List<String>? = null

    init {
        binding.wordsAbout.setText(about)
        binding.wordsNew.isVisible = canAdd
        binding.wordsReset.setOnClickListener { change(StopWords.Changes()) }
        binding.wordsAdd.setOnClickListener { add() }
        binding.wordsInput.setOnEditorActionListener { _, _, _ ->
            add()
            true
        }
        show()
    }

    fun hideAbout() {
        binding.wordsAbout.isVisible = false
    }

    private fun change(new: StopWords.Changes) {
        write(new)
        show()
    }

    fun show() {
        val all = read().of(own)
        binding.wordsTitle.text = "${binding.root.context.getString(title)} (${all.size})"
        binding.wordsReset.isVisible = read() != StopWords.Changes()
        val old = shown
        if (old == all) return
        shown = all
        // Nothing moves and nothing is made again if only one word is gone
        val gone = old?.indices?.firstOrNull { old[it] != all.getOrNull(it) }
        if (gone != null && old.filterIndexed { index, _ -> index != gone } == all)
            return binding.wordsChips.removeViewAt(gone)
        binding.wordsChips.removeAllViews()
        for (word in all) {
            val chip: Chip =
                SearchFilterChipBinding.inflate(inflater, binding.wordsChips, false).root
            chip.text = word
            chip.isCheckable = false
            chip.isCloseIconVisible = true
            val remove = View.OnClickListener { change(read().minus(word, own)) }
            chip.setOnClickListener(remove)
            chip.setOnCloseIconClickListener(remove)
            binding.wordsChips.addView(chip)
        }
    }

    /** Takes what was typed */
    fun add() {
        val new = binding.wordsInput.text?.toString().orEmpty().split(',', ';', '\n')
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (new.isEmpty()) return
        binding.wordsInput.text = null
        change(read().plus(new, own))
    }
}

/** The words that count for all regular sites, or for all shorts plugins */
object CommonStopWordsDialog {
    /** The entry in the settings: choose which shared list to edit */
    fun showBoth(activity: Activity) {
        val inflater = LayoutInflater.from(activity)
        val sheet = PluginSettingsBinding.inflate(inflater)
        val dialog = fullScreenDialog(activity, sheet.root)
        sheet.screenBack.setOnClickListener { dialog.dismissSafe() }
        sheet.pluginName.setText(R.string.stop_words_lists)
        sheet.pluginReset.isVisible = false

        fun row(shorts: Boolean) {
            val item = PluginSettingsChoiceBinding.inflate(inflater, sheet.pluginSections, true)
            val title = if (shorts) R.string.stop_words_shorts else R.string.stop_words_regular
            item.sectionTitle.setText(title)
            item.sectionIcon.setImageResource(R.drawable.ic_baseline_filter_list_24)
            item.sectionValue.isVisible = false
            item.root.setOnClickListener { show(activity, shorts) }
        }
        row(false)
        row(true)
        dialog.show()
    }

    fun show(activity: Activity, shorts: Boolean = false) {
        val inflater = LayoutInflater.from(activity)
        val sheet = PluginSettingsBinding.inflate(inflater)
        val dialog = fullScreenDialog(activity, sheet.root)
        sheet.screenBack.setOnClickListener { dialog.dismissSafe() }
        val title = if (shorts) R.string.stop_words_shorts else R.string.stop_words_regular
        sheet.pluginName.setText(title)
        sheet.pluginReset.isVisible = false
        val own = apis.withLock { apis.toList() }
            .filter { PluginExtras.isShortsSource(it) == shorts }
            .flatMap { PluginExtras.userStopWords(it)?.first.orEmpty() }.distinct().sorted()
        val section = StopWordsSection(
            inflater, sheet.pluginSections, title, R.string.stop_words_all_des,
            own, read = { if (shorts) StopWords.shorts else StopWords.common }
        ) { new ->
            if (shorts) {
                val previous = StopWords.shorts
                val oldWords = previous.of(own).toSet()
                val added = new != StopWords.Changes() && new.of(own).any { it !in oldWords }
                val plus = com.lagradost.cloudstream3.utils.PlusSettings
                if (added && !plus.shortsFilters) {
                    // As when the words of one shorts source are edited
                    plus.shortsFilters = true
                    android.widget.Toast.makeText(
                        activity, R.string.stop_words_shorts_enabled, android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
                StopWords.shorts = new
            } else StopWords.common = new
        }
        section.hideAbout()
        // Nothing that was typed is lost
        dialog.setOnDismissListener { section.add() }
        dialog.show()
    }
}
