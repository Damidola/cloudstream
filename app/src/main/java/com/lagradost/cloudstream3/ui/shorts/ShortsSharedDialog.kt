package com.lagradost.cloudstream3.ui.shorts

import android.app.Activity
import androidx.core.view.isVisible
import androidx.core.view.WindowCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.ShortsSharedSettingsBinding
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.fullScreenDialog
import com.lagradost.cloudstream3.ui.search.CommonStopWordsDialog
import com.lagradost.cloudstream3.ui.search.SearchFilterSheets
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.QualityLimit
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** The settings for all shorts plugins: stop words, genres, length, quality and vertical only */
object ShortsSharedDialog {
    fun show(activity: Activity, onChanged: () -> Unit) {
        val sheet = ShortsSharedSettingsBinding.inflate(activity.layoutInflater)
        val dialog = fullScreenDialog(activity, sheet.root)
        dialog.window?.let { WindowCompat.setDecorFitsSystemWindows(it, false) }
        var changed = false
        sheet.sharedTitle.setText(R.string.shorts_shared_settings)
        sheet.sharedBack.setOnClickListener { dialog.dismissSafe() }

        fun stopWordsText() {
            val words = CommonStopWordsDialog.currentWords(shorts = true)
            sheet.sharedStopWordsValue.text = if (words.isEmpty()) activity.getString(R.string.none)
            else "(" + words.size + ") " + words.joinToString(", ")
        }
        stopWordsText()
        sheet.sharedStopWords.setOnClickListener {
            CommonStopWordsDialog.show(activity, shorts = true, onClosed = { stopWordsText() })
        }

        fun genreText() {
            val all = ShortsShared.allGenres()
            val picked = all.filter { it.first in ShortsShared.genres }
            sheet.sharedGenresValue.text = if (picked.isNotEmpty()) picked.joinToString(", ") { it.second }
            else {
                val defaults = apis.withLock { apis.toList() }
                    .filter { PluginExtras.isShortsSource(it) }
                    .mapNotNull { PluginExtras.shortsGenres(it).firstOrNull()?.second }.distinct()
                activity.getString(R.string.action_default) +
                    if (defaults.isEmpty()) "" else ": " + defaults.joinToString(", ")
            }
        }
        // Each Shorts plugin has its own site-specific tags/categories; hide shared genres here
        sheet.sharedGenres.isVisible = false
        genreText()
        sheet.sharedGenres.setOnClickListener {
            val all = ShortsShared.allGenres()
            val checked = BooleanArray(all.size) { all[it].first in ShortsShared.genres }
            com.lagradost.cloudstream3.ui.home.showGenreChips(
                activity, activity.getString(R.string.shorts_genres),
                all.map { it.second }, checked
            ) {
                ShortsShared.genres = all.filterIndexed { i, _ -> checked[i] }.map { it.first }
                genreText()
                changed = true
            }
        }

        sheet.sharedLength.apply {
            val steps = ShortsFilter.RANGE_LENGTHS
            valueFrom = 0f
            valueTo = steps.lastIndex.toFloat()
            stepSize = 1f
            fun minAt(idx: Int): Int? = steps[idx].takeIf { idx > 0 && idx < steps.lastIndex }
            fun maxAt(idx: Int): Int? = steps[idx].takeIf { idx > 0 && idx < steps.lastIndex }
            fun bindTitle() {
                val lo = values.first().toInt().coerceIn(steps.indices)
                val hi = values.last().toInt().coerceIn(lo, steps.lastIndex)
                sheet.sharedLengthTitle.text = activity.getString(R.string.shorts_length) + ": " +
                    SearchFilterSheets.lengthName(activity, minAt(lo), maxAt(hi))
            }
            val curMin = PlusSettings.shortsMinSeconds
            val curMax = PlusSettings.shortsSeconds
            val loIdx = if (curMin <= 0) 0 else steps.dropLast(1).indexOfLast { it <= curMin }.coerceIn(0, steps.lastIndex - 1)
            val hiIdx = if (curMax <= 0) steps.lastIndex else steps.dropLast(1).indexOfLast { it in 1..curMax }.coerceIn(loIdx.coerceAtLeast(1), steps.lastIndex)
            setValues(loIdx.toFloat(), hiIdx.toFloat())
            setMinSeparationValue(1f)
            bindTitle()
            addOnChangeListener { _, _, isTouched ->
                bindTitle()
                if (!isTouched) return@addOnChangeListener
                val lo = values.first().toInt().coerceIn(steps.indices)
                val hi = values.last().toInt().coerceIn(lo, steps.lastIndex)
                PlusSettings.shortsMinSeconds = minAt(lo) ?: 0
                PlusSettings.shortsSeconds = maxAt(hi) ?: 0
                changed = true
            }
        }

        val qualities = ShortsFilter.QUALITIES.filter { PlusSettings.above1080 || it <= QualityLimit.LIMIT }
        sheet.sharedQuality.apply {
            valueFrom = 0f
            valueTo = qualities.lastIndex.toFloat()
            stepSize = 1f
            fun indexOf(quality: Int) = qualities.indexOfLast { it <= quality }.coerceAtLeast(0).toFloat()
            setValues(
                minOf(indexOf(PlusSettings.shortsMinQuality), indexOf(PlusSettings.shortsMaxQuality)),
                indexOf(PlusSettings.shortsMaxQuality)
            )
            fun min() = values.first().toInt()
            fun max() = qualities[values.last().toInt()]
            fun bindTitle() {
                sheet.sharedQualityTitle.text = activity.getString(R.string.shorts_quality) + ": " +
                    if (min() == 0) "≤ " + max() + "p" else qualities[min()].toString() + "p – " + max() + "p"
            }
            bindTitle()
            addOnChangeListener { _, _, isTouched ->
                bindTitle()
                if (!isTouched) return@addOnChangeListener
                PlusSettings.shortsMinQuality = if (min() == 0) 0 else qualities[min()]
                PlusSettings.shortsMaxQuality = max()
                changed = true
            }
        }

        sheet.sharedVertical.isChecked = PlusSettings.shortsVertical
        sheet.sharedMixed.isVisible = PlusSettings.shortsVertical
        sheet.sharedVertical.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.shortsVertical = isChecked
            sheet.sharedMixed.isVisible = isChecked
            changed = true
        }
        sheet.sharedMixed.isChecked = PlusSettings.shortsMixed
        sheet.sharedMixed.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.shortsMixed = isChecked
        }
        dialog.setOnDismissListener { if (changed) onChanged() }
        dialog.show()
    }
}
