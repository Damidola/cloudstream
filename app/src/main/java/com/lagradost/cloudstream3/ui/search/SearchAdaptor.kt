package com.lagradost.cloudstream3.ui.search

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.SearchResultGridBinding
import com.lagradost.cloudstream3.databinding.SearchResultGridExpandedBinding
import com.lagradost.cloudstream3.ui.AutofitRecyclerView
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.utils.UIHelper.isBottomLayout
import kotlin.math.roundToInt

/** Click */
const val SEARCH_ACTION_LOAD = 0

/** Long press */
const val SEARCH_ACTION_SHOW_METADATA = 1
const val SEARCH_ACTION_PLAY_FILE = 2
const val SEARCH_ACTION_FOCUSED = 4

class SearchClickCallback(
    val action: Int,
    val view: View,
    val position: Int,
    val card: SearchResponse
)

class SearchAdapter(
    private val resView: AutofitRecyclerView,
    var isHorizontal: Boolean = false,
    private val clickCallback: (SearchClickCallback) -> Unit,
) : NoStateAdapter<SearchResponse>(
    diffCallback = BaseDiffCallback<SearchResponse>(
        itemSame = { a, b -> SearchCardDiff.sameItem(a, b) },
        contentSame = { a, b -> SearchCardDiff.sameContent(a, b) }
    )
) {
    companion object {
        val sharedPool =
            newSharedPool { setMaxRecycledViews(CONTENT, 30) }

        private fun ratioOf(isHorizontal: Boolean) = if (isHorizontal) 1.8 else 0.68

        /** The size of the covers in a list that is not laid out yet */
        fun coverSizeIn(listWidth: Int, columns: Int, isHorizontal: Boolean): Pair<Int, Int> {
            val width = listWidth / columns.coerceAtLeast(1)
            return width to (width / ratioOf(isHorizontal)).roundToInt()
        }
    }

    var hasNext: Boolean = false

    private val coverRatio get() = ratioOf(isHorizontal)

    var instantCover: Boolean = true

    private val effectiveItemWidth: Int
        get() = resView.itemWidth.takeIf { it > 0 }
            ?: ((resView.resources.displayMetrics.widthPixels - 8) / resView.spanCount.coerceAtLeast(1))

    private val coverHeight: Int get() = (effectiveItemWidth / coverRatio).roundToInt()

    val coverSize: Pair<Int, Int> get() = effectiveItemWidth to coverHeight

    fun coverSizeIn(listWidth: Int) = coverSizeIn(listWidth, resView.spanCount, isHorizontal)

    init {
        resView.itemAnimator = null
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val inflater = LayoutInflater.from(parent.context)

        val layout =
            if (parent.context.isBottomLayout()) SearchResultGridExpandedBinding.inflate(
                inflater,
                parent,
                false
            ) else SearchResultGridBinding.inflate(
                inflater,
                parent,
                false
            )
        return ViewHolderState(layout)
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        clearImage(
            when (val binding = holder.view) {
                is SearchResultGridExpandedBinding -> binding.imageView
                is SearchResultGridBinding -> binding.imageView
                else -> null
            }
        )
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: SearchResponse, position: Int) {
        val imageView = when (val binding = holder.view) {
            is SearchResultGridExpandedBinding -> binding.imageView
            is SearchResultGridBinding -> binding.imageView
            else -> null
        }

        if (imageView != null) {
            val params = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                coverHeight
            )
            if (imageView.layoutParams.width != params.width || imageView.layoutParams.height != params.height) {
                imageView.layoutParams = params
            }
        }
        SearchResultBuilder.bind(
            clickCallback, item, position, holder.view.root, coverSize = coverSize,
            instantCover = instantCover
        )
    }
}