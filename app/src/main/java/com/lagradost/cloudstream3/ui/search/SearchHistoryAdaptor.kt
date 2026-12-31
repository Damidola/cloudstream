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
import androidx.recyclerview.widget.RecyclerView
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
const val SEARCH_HISTORY_PIN = 3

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
                // The flow layout adds the 4dp gaps between chips
                setMargins(0)
            }
            root.setBackgroundResource(R.drawable.search_background)
            root.backgroundTintList = ColorStateList.valueOf(
                root.context.colorFromAttribute(R.attr.primaryGrayBackground)
            )
            homeHistoryTitle.apply {
                (layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams)?.apply {
                    width = ViewGroup.LayoutParams.WRAP_CONTENT
                    endToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
                    endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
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
                    marginStart = 4.toPx
                    marginEnd = 4.toPx
                }
                background = null
                setPadding(4.toPx)
            }
        }
        return ViewHolderState(binding)
    }

    /** Flows chips left to right at their natural width, so no empty black columns and no
     * single word like "training" is ever squeezed into too few spans */
    fun layoutManager(context: Context): RecyclerView.LayoutManager =
        HistoryFlowLayoutManager(4.toPx)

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
            val isPinned = item.searchText in com.lagradost.cloudstream3.utils.PlusSettings.pinnedSearchHistory
            homeHistoryTitle.text = if (isPinned) "📌 ${item.searchText}" else item.searchText

            homeHistoryRemove.setOnClickListener {
                clickCallback.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_REMOVE))
            }
            homeHistoryTab.setOnClickListener {
                clickCallback.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_OPEN))
            }
            homeHistoryTab.setOnLongClickListener {
                clickCallback.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_PIN))
                true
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
