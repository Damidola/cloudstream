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
    private val collapseLimit: Int = 0,
    private val read: () -> StopWords.Changes,
    private val write: (StopWords.Changes) -> Unit
) {
    private val binding = PluginSettingsWordsBinding.inflate(inflater, parent, true)
    private var shown: List<String>? = null
    private var expanded = false

    init {
        binding.wordsAbout.setText(about)
        binding.wordsNew.isVisible = canAdd
        val d = binding.root.resources.displayMetrics.density
        binding.wordsChips.layoutTransition = null
        binding.wordsChips.chipSpacingHorizontal = (4 * d).toInt()
        binding.wordsChips.chipSpacingVertical = (4 * d).toInt()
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
        val collapsible = collapseLimit > 0 && all.size > collapseLimit
        val visible = if (collapsible && !expanded) all.take(collapseLimit) else all
        val old = shown
        if (old == visible && binding.wordsChips.childCount == visible.size + if (collapsible) 1 else 0) return
        shown = visible
        binding.wordsChips.removeAllViews()
        for (word in visible) {
            val chip: Chip =
                SearchFilterChipBinding.inflate(inflater, binding.wordsChips, false).root
            val d = binding.root.resources.displayMetrics.density
            chip.text = word
            chip.textSize = 13f
            chip.stateListAnimator = null
            chip.isCheckable = false
            chip.isCloseIconVisible = true
            chip.setEnsureMinTouchTargetSize(false)
            chip.chipMinHeight = 28f * d
            chip.chipStartPadding = 8f * d
            chip.chipEndPadding = 6f * d
            chip.textStartPadding = 2f * d
            chip.textEndPadding = 2f * d
            chip.closeIconSize = 15f * d
            val remove = View.OnClickListener { change(read().minus(word, own)) }
            chip.setOnClickListener(remove)
            chip.setOnCloseIconClickListener(remove)
            binding.wordsChips.addView(chip)
        }
        if (collapsible) {
            val toggle: Chip =
                SearchFilterChipBinding.inflate(inflater, binding.wordsChips, false).root
            toggle.text = if (expanded) "▲" else "+${all.size - collapseLimit}"
            toggle.isCheckable = false
            toggle.isCloseIconVisible = false
            toggle.setOnClickListener {
                expanded = !expanded
                shown = null
                show()
            }
            binding.wordsChips.addView(toggle)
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
            item.sectionIcon.setImageResource(if (shorts) R.drawable.baseline_theaters_24 else R.drawable.ic_baseline_extension_24)
            item.sectionValue.isVisible = false
            item.root.setOnClickListener { show(activity, shorts) }
        }
        row(false)
        row(true)
        dialog.show()
    }

    private fun ownWords(shorts: Boolean): List<String> = apis.withLock { apis.toList() }
            .filter { PluginExtras.isShortsSource(it) == shorts }
            .flatMap { PluginExtras.userStopWords(it)?.first.orEmpty() }.distinct().sorted()

    /** The same list that this dialog shows */
    fun currentWords(shorts: Boolean): List<String> =
        (if (shorts) StopWords.shorts else StopWords.common).of(ownWords(shorts))

    fun show(activity: Activity, shorts: Boolean = false, onClosed: () -> Unit = {}) {
        val inflater = LayoutInflater.from(activity)
        val sheet = PluginSettingsBinding.inflate(inflater)
        val dialog = fullScreenDialog(activity, sheet.root)
        sheet.screenBack.setOnClickListener { dialog.dismissSafe() }
        val title = if (shorts) R.string.stop_words_shorts else R.string.stop_words_regular
        sheet.pluginName.setText(title)
        sheet.pluginReset.isVisible = false
        val own = ownWords(shorts)
        val section = StopWordsSection(
            inflater, sheet.pluginSections, title, R.string.stop_words_all_des,
            own, read = { if (shorts) StopWords.shorts else StopWords.common }
        ) { new ->
            if (shorts) {
                StopWords.shorts = new
            } else StopWords.common = new
        }
        section.hideAbout()
        // Nothing that was typed is lost
        dialog.setOnDismissListener {
            section.add()
            onClosed()
        }
        dialog.show()
    }
}
