package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.content.res.ColorStateList
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.google.android.material.chip.Chip
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.PluginSettingsBinding
import com.lagradost.cloudstream3.databinding.PluginSettingsWordsBinding
import com.lagradost.cloudstream3.databinding.SearchFilterChipBinding
import com.lagradost.cloudstream3.ui.fullScreenDialog
import com.lagradost.cloudstream3.ui.shorts.ShortsShared
import com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/**
 * Manual custom priority ("good") tags input section with the exact same clean UX as StopWordsSection:
 * type comma/newline-separated tags, tap × to remove, or long-press any chip to pin (#1, #2, #3...)
 * for super-priority.
 */
class GoodTagsSection(
    private val inflater: LayoutInflater,
    parent: ViewGroup,
    @StringRes private val title: Int,
    @StringRes about: Int,
    private val readTags: () -> List<String>,
    private val writeTags: (List<String>) -> Unit,
    private val readPinned: () -> List<String>,
    private val writePinned: (List<String>) -> Unit,
    private val onChanged: () -> Unit = {},
) {
    private val binding = PluginSettingsWordsBinding.inflate(inflater, parent, true)

    init {
        binding.wordsAbout.setText(about)
        binding.wordsNew.isVisible = true
        val d = binding.root.resources.displayMetrics.density
        binding.wordsChips.layoutTransition = null
        binding.wordsChips.chipSpacingHorizontal = (4 * d).toInt()
        binding.wordsChips.chipSpacingVertical = (4 * d).toInt()
        binding.wordsReset.setOnClickListener {
            val currentNorms = readTags().map { ShortsTagEngine.normalizeKey(it) }.toSet()
            writeTags(emptyList())
            val remainingPinned = readPinned().filterNot { ShortsTagEngine.normalizeKey(it) in currentNorms }
            writePinned(remainingPinned)
            show()
            onChanged()
        }
        binding.wordsAdd.setOnClickListener { add() }
        binding.wordsInput.setOnEditorActionListener { _, _, event ->
            if (event == null || event.action == android.view.KeyEvent.ACTION_DOWN) {
                add()
            }
            true
        }
        show()
    }

    fun hideAbout() {
        binding.wordsAbout.isVisible = false
    }

    fun show() {
        val raw = readTags()
        val pinned = readPinned()
        val ordered = raw.sortedWith(
            compareBy<String> {
                val r = ShortsTagEngine.pinRankOf(pinned, it)
                if (r > 0) r else Int.MAX_VALUE
            }.thenBy { it.lowercase() }
        )
        binding.wordsTitle.text = "${binding.root.context.getString(title)} (${ordered.size})"
        binding.wordsReset.isVisible = ordered.isNotEmpty()
        binding.wordsChips.removeAllViews()
        val d = binding.root.resources.displayMetrics.density
        for (tag in ordered) {
            val chip: Chip =
                SearchFilterChipBinding.inflate(inflater, binding.wordsChips, false).root
            val rank = ShortsTagEngine.pinRankOf(pinned, tag)
            chip.text = if (rank > 0) "#$rank $tag" else tag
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
            if (rank > 0) {
                chip.chipStrokeColor = ColorStateList.valueOf(0xFFFFCA28.toInt())
                chip.chipStrokeWidth = 1.5f * d
            }
            val remove = View.OnClickListener {
                val targetNorm = ShortsTagEngine.normalizeKey(tag)
                writeTags(readTags().filterNot { ShortsTagEngine.normalizeKey(it) == targetNorm })
                val nextPinned = readPinned().filterNot { ShortsTagEngine.normalizeKey(it) == targetNorm }
                writePinned(nextPinned)
                show()
                onChanged()
            }
            chip.setOnClickListener(remove)
            chip.setOnCloseIconClickListener(remove)
            chip.setOnLongClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val key = ShortsTagEngine.normalizeKey(tag)
                val nextPinned = ShortsTagEngine.togglePin(readPinned(), key)
                writePinned(nextPinned)
                show()
                onChanged()
                true
            }
            binding.wordsChips.addView(chip)
        }
    }

    /** Takes what was typed and saves any new custom priority tags */
    fun add(refreshUi: Boolean = true) {
        val incoming = binding.wordsInput.text?.toString().orEmpty()
            .split(',', ';', '\n')
            .map { it.trim().removePrefix("#").trim() }
            .filter { it.length >= 2 }
        if (incoming.isEmpty()) return
        if (refreshUi) binding.wordsInput.text = null
        val existing = readTags().toMutableList()
        val seen = existing.map { ShortsTagEngine.normalizeKey(it) }.toMutableSet()
        var addedAny = false
        for (word in incoming) {
            val norm = ShortsTagEngine.normalizeKey(word)
            if (norm.isNotEmpty() && seen.add(norm)) {
                existing.add(word)
                addedAny = true
            }
        }
        if (addedAny) {
            writeTags(existing)
            if (refreshUi) {
                show()
                onChanged()
            }
        }
    }
}

/** Full-screen dialog for editing Global custom priority ("good") tags across all plugins */
object CommonGoodTagsDialog {
    fun show(activity: Activity, onClosed: () -> Unit = {}) {
        val inflater = LayoutInflater.from(activity)
        val sheet = PluginSettingsBinding.inflate(inflater)
        val dialog = fullScreenDialog(activity, sheet.root)
        sheet.screenBack.setOnClickListener { dialog.dismissSafe() }
        sheet.pluginName.setText(R.string.good_tags_global)
        sheet.pluginReset.isVisible = false
        val section = GoodTagsSection(
            inflater = inflater,
            parent = sheet.pluginSections,
            title = R.string.good_tags_global,
            about = R.string.good_tags_des,
            readTags = { ShortsShared.customGlobalTags },
            writeTags = { ShortsShared.customGlobalTags = it },
            readPinned = { ShortsShared.pinnedGenres },
            writePinned = { nextPinned ->
                ShortsShared.pinnedGenres = nextPinned
                val mergedInc = (nextPinned + ShortsShared.genres).distinct()
                ShortsShared.genres = mergedInc
            },
        )
        dialog.setOnDismissListener {
            section.add(refreshUi = false)
            onClosed()
        }
        dialog.show()
    }
}
