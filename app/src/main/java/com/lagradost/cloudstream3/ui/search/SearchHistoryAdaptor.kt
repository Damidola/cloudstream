package com.lagradost.cloudstream3.ui.search

import android.content.Context
import android.content.res.ColorStateList
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.setMargins
import androidx.core.view.setPadding
import androidx.recyclerview.widget.GridLayoutManager
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.SearchHistoryFooterBinding
import com.lagradost.cloudstream3.databinding.SearchHistoryItemBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlin.math.ceil
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SearchHistoryItem(
    @JsonProperty("searchedAt") @SerialName("searchedAt") val searchedAt: Long,
    @JsonProperty("searchText") @SerialName("searchText") val searchText: String,
    @JsonProperty("type") @SerialName("type") val type: List<TvType>,
    @JsonProperty("key") @SerialName("key") val key: String,
)

data class SearchHistoryCallback(
    val item: SearchHistoryItem?,
    val clickAction: Int,
)

const val SEARCH_HISTORY_OPEN = 0
const val SEARCH_HISTORY_REMOVE = 1
const val SEARCH_HISTORY_CLEAR = 2

class SearchHistoryAdaptor(
    /** Several next to each other, only as wide as their text */
    private val isCompact: Boolean = false,
    private val clickCallback: (SearchHistoryCallback) -> Unit,
) : NoStateAdapter<SearchHistoryItem>(diffCallback = BaseDiffCallback(itemSame = { a,b ->
    a.searchedAt == b.searchedAt && a.searchText == b.searchText
})) {
    
    // Add footer for all layouts
    override val footers = 1
    
    override fun submitList(list: Collection<SearchHistoryItem>?, commitCallback: Runnable?) {
        super.submitList(list, commitCallback)
        // Notify footer to rebind when list changes to update visibility
        if (footers > 0) {
            notifyItemChanged(itemCount - 1)
        }
    }
    
    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val binding =
            SearchHistoryItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        if (isCompact) binding.apply {
            (root.layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                setMargins(CHIP_MARGIN.toPx)
            }
            root.setBackgroundResource(R.drawable.search_background)
            root.backgroundTintList = ColorStateList.valueOf(
                root.context.colorFromAttribute(R.attr.primaryGrayBackground)
            )
            homeHistoryTitle.apply {
                (layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams)?.apply {
                    width = ViewGroup.LayoutParams.WRAP_CONTENT
                    constrainedWidth = true
                    horizontalBias = 0f
                    horizontalChainStyle = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.CHAIN_PACKED
                }
                textSize = CHIP_TEXT
                setPadding(CHIP_PADDING.toPx, 5.toPx, 2.toPx, 5.toPx)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            homeHistoryRemove.apply {
                (layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams)?.apply {
                    width = CHIP_ICON.toPx
                    height = CHIP_ICON.toPx
                    startToEnd = R.id.home_history_title
                    endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                    marginStart = 2.toPx
                    marginEnd = 4.toPx
                }
                background = null
                setPadding(4.toPx)
            }
        }
        return ViewHolderState(binding)
    }

    /** Packs words into tight edge-to-edge rows with zero empty black space while never truncating a word */
    fun layoutManager(context: Context): GridLayoutManager {
        val width = (context.resources.displayMetrics.widthPixels - 12.toPx).coerceAtLeast(1)
        val paint = TextPaint().apply {
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, CHIP_TEXT, context.resources.displayMetrics
            )
        }
        val other = (CHIP_PADDING + CHIP_ICON + 2 * CHIP_MARGIN + 4).toPx

        fun computeRowSpans(items: List<SearchHistoryItem>): IntArray {
            if (items.isEmpty()) return IntArray(0)
            val raw = IntArray(items.size) { i ->
                val text = items[i].searchText
                val firstWord = text.trim().substringBefore(' ')
                val needed = maxOf(paint.measureText(text), paint.measureText(firstWord)) + other
                val minFirst = paint.measureText(firstWord) + other
                val minCols = ceil(minFirst * CHIP_COLUMNS / width).toInt().coerceIn(1, CHIP_COLUMNS)
                ceil(needed * CHIP_COLUMNS / width).toInt().coerceIn(minCols, CHIP_COLUMNS)
            }
            // Keep exact measured widths — never stretch chips to create artificial gaps between word and X
            return raw
        }

        var cachedList: List<SearchHistoryItem>? = null
        var cachedSpans = IntArray(0)
        return GridLayoutManager(context, CHIP_COLUMNS).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    val list = immutableCurrentList
                    if (position !in list.indices) return CHIP_COLUMNS
                    if (list !== cachedList) {
                        cachedList = list
                        cachedSpans = computeRowSpans(list)
                    }
                    return cachedSpans.getOrNull(position) ?: CHIP_COLUMNS
                }
            }
        }
    }

    private companion object {
        const val CHIP_COLUMNS = 100
        const val CHIP_TEXT = 13f
        const val CHIP_PADDING = 8
        const val CHIP_ICON = 24
        const val CHIP_MARGIN = 2
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: SearchHistoryItem,
        position: Int
    ) {
        val binding = holder.view as? SearchHistoryItemBinding ?: return
        binding.apply {
            homeHistoryTitle.text = item.searchText

            homeHistoryRemove.setOnClickListener {
                clickCallback.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_REMOVE))
            }
            homeHistoryTab.setOnClickListener {
                clickCallback.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_OPEN))
            }
        }
    }
    
    override fun onCreateFooter(parent: ViewGroup): ViewHolderState<Any> {
        return ViewHolderState(
            SearchHistoryFooterBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
    }
    
    override fun onBindFooter(holder: ViewHolderState<Any>) {
        val binding = holder.view as? SearchHistoryFooterBinding ?: return
        // Hide footer when list is empty
        binding.searchClearCallHistory.apply {
            isGone = immutableCurrentList.isEmpty()
            if (isLayout(TV or EMULATOR)) {
                isFocusable = true
                isFocusableInTouchMode = true
            }
            setOnClickListener {
                clickCallback.invoke(SearchHistoryCallback(null, SEARCH_HISTORY_CLEAR))
            }
        }
    }
}
