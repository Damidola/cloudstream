package com.lagradost.cloudstream3.ui.shorts

import android.app.Activity
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.ShortsSharedSettingsBinding
import com.lagradost.cloudstream3.ui.search.CommonStopWordsDialog
import com.lagradost.cloudstream3.ui.search.SearchFilterSheets
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.QualityLimit
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** The settings for all shorts plugins: stop words, genres, length, quality and vertical only */
object ShortsSharedDialog {
    fun show(activity: Activity, onChanged: () -> Unit) {
        val dialog = BottomSheetDialog(activity)
        val sheet = ShortsSharedSettingsBinding.inflate(activity.layoutInflater)
        dialog.setContentView(sheet.root)
        var changed = false
        sheet.sharedTitle.setText(R.string.shorts_shared_settings)

        sheet.sharedStopWords.setOnClickListener {
            CommonStopWordsDialog.show(activity, shorts = true)
        }

        fun genreText() {
            val all = ShortsShared.allGenres()
            val picked = all.filter { it.first in ShortsShared.genres }
            sheet.sharedGenres.text = activity.getString(R.string.shorts_genres) +
                if (picked.isEmpty()) "" else ": " + picked.joinToString(", ") { it.second }
        }
        genreText()
        sheet.sharedGenres.setOnClickListener {
            val all = ShortsShared.allGenres()
            val checked = BooleanArray(all.size) { all[it].first in ShortsShared.genres }
            androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
                .setTitle(R.string.shorts_genres)
                .setMultiChoiceItems(all.map { it.second }.toTypedArray(), checked) { _, i, v ->
                    checked[i] = v
                }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    ShortsShared.genres = all.filterIndexed { i, _ -> checked[i] }.map { it.first }
                    genreText()
                    changed = true
                }
                .show()
        }

        sheet.sharedLength.apply {
            val lengths = ShortsFilter.LENGTHS
            valueFrom = 0f
            valueTo = lengths.lastIndex.toFloat()
            stepSize = 1f
            fun bindTitle() {
                val seconds = lengths[value.toInt()]
                sheet.sharedLengthTitle.text = activity.getString(R.string.shorts_length) + ": " + when {
                    seconds == 0 -> activity.getString(R.string.search_any)
                    else -> activity.getString(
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
