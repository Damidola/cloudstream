package com.lagradost.cloudstream3.ui.shorts

import android.app.Activity
import androidx.core.view.isVisible
import androidx.core.view.WindowCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.ShortsSharedSettingsBinding
import com.lagradost.cloudstream3.ui.fullScreenDialog
import com.lagradost.cloudstream3.ui.search.CommonGoodTagsDialog
import com.lagradost.cloudstream3.ui.search.CommonStopWordsDialog
import com.lagradost.cloudstream3.ui.search.SearchFilterSheets
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.QualityLimit
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** Unified global default settings for all feed/shorts plugins:
 * stop words, global genres/tags with long-press pinning (#1, #2...), custom good tags,
 * length, quality, default feed priority, double-tap seek, and vertical only */
object ShortsSharedDialog {
    fun show(activity: Activity, onChanged: () -> Unit) {
        ShortsShared.prewarmGlobalTags()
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
            if (!ShortsShared.hasGlobalTagCache()) {
                ShortsShared.whenGlobalTagsReady(activity) { genreText() }
                return
            }
            val common = ShortsShared.commonGenresAndTags()
            val pinnedNorm = ShortsShared.pinnedGenres.map { ShortsShared.normalizeTagKey(it) }.filter { it.isNotEmpty() }
            val incNorm = ShortsShared.genres.map { ShortsShared.normalizeTagKey(it) }.toSet() + pinnedNorm
            val blkNorm = (PlusSettings.sharedShortsBlockedTags + com.lagradost.cloudstream3.ui.StopWords.shorts.added)
                .map { ShortsShared.normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet()
            val labelByNorm = common.toMap()
            val pinnedLabels = pinnedNorm.mapIndexedNotNull { idx, norm ->
                labelByNorm[norm]?.let { "#${idx + 1} $it" }
            }
            val otherPicked = common.filter { it.first in incNorm && it.first !in pinnedNorm }.map { it.second }
            val picked = pinnedLabels + otherPicked
            val blocked = common.filter { it.first in blkNorm }.map { it.second }
            sheet.sharedGenresValue.text = when {
                picked.isEmpty() && blocked.isEmpty() -> activity.getString(R.string.action_default)
                blocked.isEmpty() -> picked.joinToString(", ")
                picked.isEmpty() -> "✕ " + blocked.joinToString(", ")
                else -> picked.joinToString(", ") + " · ✕ " + blocked.joinToString(", ")
            }
        }
        sheet.sharedGenres.isVisible = true
        genreText()
        var genreDialogPending = false
        sheet.sharedGenres.setOnClickListener listener@{
            if (!ShortsShared.hasGlobalTagCache()) {
                if (!genreDialogPending) {
                    genreDialogPending = true
                    ShortsShared.whenGlobalTagsReady(activity) {
                        genreDialogPending = false
                        if (dialog.isShowing) sheet.sharedGenres.performClick()
                    }
                }
                return@listener
            }
            val common = ShortsShared.commonGenresAndTags().toMutableList()
            if (common.isEmpty()) return@listener
            val pinnedNorm = ShortsShared.pinnedGenres.map { ShortsShared.normalizeTagKey(it) }.filter { it.isNotEmpty() }
            val incNorm = (ShortsShared.genres + ShortsShared.customGlobalTags)
                .map { ShortsShared.normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet() + pinnedNorm
            val blkNorm = (PlusSettings.sharedShortsBlockedTags + com.lagradost.cloudstream3.ui.StopWords.shorts.added)
                .map { ShortsShared.normalizeTagKey(it) }.filter { it.isNotEmpty() }.toSet()
            val labels = common.map { it.second }.toMutableList()
            val states = common.map { (norm, _) ->
                when {
                    norm in blkNorm -> 2
                    norm in incNorm -> 1
                    else -> 0
                }
            }.toMutableList()
            val pinnedOrder = pinnedNorm.mapNotNull { norm ->
                common.indexOfFirst { it.first == norm }.takeIf { it >= 0 && states[it] == 1 }
            }.toMutableList()
            com.lagradost.cloudstream3.ui.home.showGenreChipsTriState(
                activity = activity,
                title = activity.getString(R.string.shorts_genres),
                genres = labels,
                states = states,
                onAddCustom = { raw ->
                    val clean = raw.trim().removePrefix("#").trim()
                    val norm = ShortsShared.normalizeTagKey(clean)
                    if (clean.length < 2 || norm.isEmpty()) {
                        null
                    } else {
                        val existingCustom = ShortsShared.customGlobalTags.toMutableList()
                        if (existingCustom.none { ShortsShared.normalizeTagKey(it) == norm }) {
                            existingCustom.add(clean)
                            ShortsShared.customGlobalTags = existingCustom
                        }
                        val existingPair = common.firstOrNull { it.first == norm }
                        if (existingPair != null) {
                            existingPair.second
                        } else {
                            common.add(norm to clean)
                            clean
                        }
                    }
                },
                neutralScore = { ShortsShared.affinityScore(it) },
                pinnedOrder = pinnedOrder,
                badge = run {
                    // How many plugins really share each global tag
                    val counts = ShortsShared.globalTagPluginCounts(common)
                    val byLabel = HashMap<String, Int>()
                    for ((norm, label) in common) byLabel[label] = counts[norm] ?: 0
                    ({ idx ->
                        val n = byLabel[labels.getOrNull(idx)] ?: 0
                        if (n > 0) "· $n" else ""
                    })
                },
            ) {
                val newPinned = pinnedOrder.mapNotNull { idx ->
                    if (states.getOrNull(idx) == 1) common.getOrNull(idx)?.first else null
                }
                val newInc = (newPinned + common.filterIndexed { i, _ -> states.getOrNull(i) == 1 }.map { it.first }).toSet()
                val newBlk = common.filterIndexed { i, _ -> states.getOrNull(i) == 2 }.map { it.first }.toSet()
                val unblockedCommon = blkNorm - newBlk
                if (unblockedCommon.isNotEmpty()) {
                    val sharedSw = com.lagradost.cloudstream3.ui.StopWords.shorts
                    val remaining = sharedSw.added.filterNot { ShortsShared.normalizeTagKey(it) in unblockedCommon }
                    if (remaining.size != sharedSw.added.size) {
                        com.lagradost.cloudstream3.ui.StopWords.shorts = sharedSw.copy(added = remaining)
                    }
                }
                ShortsShared.applyCommonTagStates(newInc, newBlk, common.map { it.first }.toSet(), newPinned)
                genreText()
                changed = true
            }
        }

        fun goodTagsText() {
            val tags = ShortsShared.customGlobalTags
            val pinned = ShortsShared.pinnedGenres
            sheet.sharedGoodTagsValue.text = if (tags.isEmpty()) activity.getString(R.string.none)
            else "(" + tags.size + ") " + tags.joinToString(", ") { t ->
                val rank = ShortsTagEngine.pinRankOf(pinned, t)
                if (rank > 0) "#$rank $t" else t
            }
        }
        goodTagsText()
        sheet.sharedGoodTags.setOnClickListener {
            CommonGoodTagsDialog.show(activity) {
                goodTagsText()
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

        val seekSteps = listOf(1, 2, 3, 5, 10, 15, 20, 30)
        sheet.sharedSeek.apply {
            valueFrom = 0f
            valueTo = seekSteps.lastIndex.toFloat()
            stepSize = 1f
            fun bindSeekTitle() {
                val sec = seekSteps[value.toInt().coerceIn(seekSteps.indices)]
                sheet.sharedSeekTitle.text = activity.getString(R.string.shorts_double_tap_seek) + ": ±" +
                    SearchFilterSheets.timeName(activity, sec)
            }
            val savedSec = PlusSettings.shortsDoubleTapSeekSeconds
            value = seekSteps.indexOfLast { it <= savedSec }.coerceAtLeast(0).toFloat()
            bindSeekTitle()
            addOnChangeListener { _, _, isTouched ->
                bindSeekTitle()
                if (!isTouched) return@addOnChangeListener
                PlusSettings.shortsDoubleTapSeekSeconds =
                    seekSteps[value.toInt().coerceIn(seekSteps.indices)]
            }
        }

        sheet.sharedWeight.apply {
            valueFrom = 1f
            valueTo = 10f
            stepSize = 1f
            fun bindWeightTitle() {
                val w = value.toInt().coerceIn(1, 10)
                sheet.sharedWeightTitle.text = activity.getString(R.string.feed_priority) + ": " + w + "/10"
            }
            value = PlusSettings.sharedFeedWeight.toFloat()
            bindWeightTitle()
            addOnChangeListener { _, v, isTouched ->
                bindWeightTitle()
                if (!isTouched) return@addOnChangeListener
                PlusSettings.sharedFeedWeight = v.toInt().coerceIn(1, 10)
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
        sheet.sharedStrictTagBlocking.isChecked = PlusSettings.strictTagBlocking
        sheet.sharedStrictTagBlocking.setOnCheckedChangeListener { _, isChecked ->
            PlusSettings.strictTagBlocking = isChecked
            changed = true
        }
        dialog.setOnDismissListener { if (changed) onChanged() }
        dialog.show()
    }
}
