package com.lagradost.cloudstream3.ui.search

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HomeSiteItemBinding
import com.lagradost.cloudstream3.databinding.SearchGenresSheetBinding
import com.lagradost.cloudstream3.databinding.SearchLengthSheetBinding
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

object SearchFilterSheets {
    private const val GENRE_COLUMNS = 3

    private fun open(context: Context, view: View) = BottomSheetDialog(context).apply {
        setContentView(view)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        behavior.skipCollapsed = true
        show()
    }

    /** 10 s, 2 min, 1:30 min */
    fun timeName(context: Context, seconds: Int): String = when {
        seconds < 60 -> context.getString(R.string.test_seconds, seconds)
        seconds % 60 == 0 -> context.getString(R.string.search_minutes, "${seconds / 60}")
        else -> context.getString(R.string.search_minutes, SearchFilterEngine.formatClock(seconds))
    }

    fun lengthName(context: Context, min: Int?, max: Int?): String = when {
        min == null && max == null -> context.getString(R.string.search_any)
        min == null -> context.getString(
            R.string.search_length_up_to, timeName(context, max ?: 0)
        )
        max == null -> context.getString(R.string.search_length_from, timeName(context, min))
        else -> "${timeName(context, min)} – ${timeName(context, max)}"
    }

    /** Both limits are in seconds, null if there is none */
    fun pickLength(
        context: Context,
        min: Int?,
        max: Int?,
        anchor: android.view.View? = null,
        onPicked: (Int?, Int?) -> Unit
    ) {
        val binding = SearchLengthSheetBinding.inflate(LayoutInflater.from(context))
        val slider = binding.lengthSlider
        slider.valueFrom = 0f
        slider.valueTo = LengthScale.last.toFloat()
        slider.stepSize = 1f

        fun pickedMin() = LengthScale.minAt(slider.values.first().toInt())
        fun pickedMax() = LengthScale.maxAt(slider.values.last().toInt())
        fun updateTitle() {
            binding.sheetTitle.text = lengthName(context, pickedMin(), pickedMax())
        }

        slider.addOnChangeListener { _, _, _ -> updateTitle() }
        val start = LengthScale.positionOfMin(min).coerceAtMost(LengthScale.last - 1)
        val end = LengthScale.positionOfMax(max).coerceAtLeast(start + 1)
        slider.setValues(start.toFloat(), end.toFloat())
        // Nothing is exactly as long as a single number
        slider.setMinSeparationValue(1f)
        updateTitle()

        if (anchor != null && anchor.isAttachedToWindow) {
            val density = context.resources.displayMetrics.density
            val bgColor = com.lagradost.cloudstream3.utils.UIHelper.run {
                context.colorFromAttribute(R.attr.primaryBlackBackground)
            }
            val grayColor = com.lagradost.cloudstream3.utils.UIHelper.run {
                context.colorFromAttribute(R.attr.grayTextColor)
            }
            binding.root.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 12f * density
                setColor(bgColor)
                setStroke((1 * density).toInt().coerceAtLeast(1), androidx.core.graphics.ColorUtils.setAlphaComponent(grayColor, 75))
            }
            val widthPx = (context.resources.displayMetrics.widthPixels - (24 * density).toInt())
                .coerceIn((260 * density).toInt(), (340 * density).toInt())
            val popup = android.widget.PopupWindow(
                binding.root,
                widthPx,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                true
            ).apply {
                isOutsideTouchable = true
                elevation = 12f * density
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            }
            binding.sheetClear.setOnClickListener {
                slider.setValues(0f, LengthScale.last.toFloat())
            }
            binding.sheetApply.setOnClickListener {
                popup.dismiss()
                onPicked(pickedMin(), pickedMax())
            }
            popup.showAsDropDown(anchor, 0, (4 * density).toInt(), android.view.Gravity.START)
            return
        }

        val dialog = open(context, binding.root)
        binding.sheetClear.setOnClickListener {
            slider.setValues(0f, LengthScale.last.toFloat())
        }
        binding.sheetApply.setOnClickListener {
            dialog.dismissSafe()
            onPicked(pickedMin(), pickedMax())
        }
    }

    private class Holder(val item: HomeSiteItemBinding) : RecyclerView.ViewHolder(item.root)

    /** @param genres What identifies them and their name */
    fun pickGenres(
        context: Context,
        genres: List<Pair<String, String>>,
        selected: Set<String>,
        onPicked: (Set<String>) -> Unit
    ) {
        val binding = SearchGenresSheetBinding.inflate(LayoutInflater.from(context))
        val picked = selected.toMutableSet()
        fun updateTitle() {
            binding.sheetTitle.text = context.getString(R.string.search_genres) +
                    if (picked.isEmpty()) "" else " (${picked.size})"
        }

        val adapter = object : RecyclerView.Adapter<Holder>() {
            override fun getItemCount() = genres.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
                HomeSiteItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )

            override fun onBindViewHolder(holder: Holder, position: Int) {
                val (key, name) = genres[position]
                holder.item.apply {
                    siteSettings.isVisible = false
                    siteName.text = name
                    siteName.textSize = 13f
                    siteName.maxLines = 2
                    root.isActivated = key in picked
                    root.setOnClickListener {
                        if (!picked.add(key)) picked.remove(key)
                        it.isActivated = key in picked
                        updateTitle()
                    }
                }
            }
        }
        binding.genresList.layoutManager = GridLayoutManager(context, GENRE_COLUMNS)
        binding.genresList.adapter = adapter
        updateTitle()

        val dialog = open(context, binding.root)
        binding.sheetClear.setOnClickListener {
            picked.clear()
            adapter.notifyItemRangeChanged(0, genres.size)
            updateTitle()
        }
        binding.sheetApply.setOnClickListener {
            dialog.dismissSafe()
            onPicked(picked)
        }
    }
}
