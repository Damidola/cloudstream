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
        private const val SKELETON_VIEW_TYPE = 1

        val sharedPool =
            newSharedPool {
                setMaxRecycledViews(CONTENT, 40)
                setMaxRecycledViews(CONTENT or SKELETON_VIEW_TYPE, 20)
            }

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

    /** Plugin site grids draw no gray placeholder behind a cover that is still loading. */
    var grayCoverPlaceholder: Boolean = true

    private val effectiveItemWidth: Int
        get() = resView.itemWidth.takeIf { it > 0 }
            ?: ((resView.resources.displayMetrics.widthPixels - 8) / resView.spanCount.coerceAtLeast(1))

    private val coverHeight: Int get() = (effectiveItemWidth / coverRatio).roundToInt()

    val coverSize: Pair<Int, Int> get() = effectiveItemWidth to coverHeight

    fun coverSizeIn(listWidth: Int) = coverSizeIn(listWidth, resView.spanCount, isHorizontal)

    init {
        resView.itemAnimator = null
    }

    override fun customContentViewType(item: SearchResponse): Int =
        if (SiteSkeletonCard.isSkeleton(item)) SKELETON_VIEW_TYPE else 0

    override fun onCreateCustomContent(parent: ViewGroup, viewType: Int): ViewHolderState<Any> {
        if (viewType == SKELETON_VIEW_TYPE) {
            val density = parent.resources.displayMetrics.density
            val pad = (4f * density).roundToInt()
            val radius = 10f * density
            val container = FrameLayout(parent.context).apply {
                setPadding(pad, pad, pad, pad)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val strokePx = (1f * density).roundToInt().coerceAtLeast(1)
            val minH = (140f * density).roundToInt()
            val block = View(parent.context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = radius
                    setColor(SiteSkeletonCard.SKELETON_COLOR)
                    setStroke(strokePx, SiteSkeletonCard.SKELETON_STROKE_COLOR)
                }
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    coverHeight.coerceAtLeast(minH)
                )
            }
            container.addView(block)
            return ViewHolderState(androidx.viewbinding.ViewBinding { container })
        }
        return onCreateContent(parent)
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
        val imageView = when (layout) {
            is SearchResultGridExpandedBinding -> layout.imageView
            is SearchResultGridBinding -> layout.imageView
            else -> null
        }
        if (grayCoverPlaceholder) imageView?.setBackgroundColor(SiteSkeletonCard.SKELETON_COLOR)
        else imageView?.background = null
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
        if (SiteSkeletonCard.isSkeleton(item)) {
            val container = holder.view.root as? FrameLayout
            val block = container?.getChildAt(0)
            val density = holder.view.root.resources.displayMetrics.density
            val safeHeight = coverHeight.coerceAtLeast((140f * density).roundToInt())
            if (block != null && block.layoutParams.height != safeHeight) {
                block.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    safeHeight
                )
            }
            return
        }
        val imageView = when (val binding = holder.view) {
            is SearchResultGridExpandedBinding -> binding.imageView
            is SearchResultGridBinding -> binding.imageView
            else -> null
        }

        if (imageView != null) {
            val height = coverHeight
            val current = imageView.layoutParams
            if (current.width != ViewGroup.LayoutParams.MATCH_PARENT || current.height != height) {
                imageView.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    height
                )
            }
        }
        SearchResultBuilder.bind(
            clickCallback, item, position, holder.view.root, coverSize = coverSize,
            instantCover = instantCover
        )
    }
}