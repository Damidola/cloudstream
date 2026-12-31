package com.lagradost.cloudstream3.ui.search

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.SearchResultListBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.utils.UIHelper.toPx

/** Like [SearchAdapter] but with a small picture and the entire title next to it */
class SearchListAdapter(
    private val clickCallback: (SearchClickCallback) -> Unit,
) : NoStateAdapter<SearchResponse>(
    diffCallback = BaseDiffCallback<SearchResponse>(
        itemSame = { a, b -> SearchCardDiff.sameItem(a, b) },
        contentSame = { a, b -> SearchCardDiff.sameContent(a, b) }
    )
) {
    companion object {
        val sharedPool = newSharedPool { setMaxRecycledViews(CONTENT, 10) }

        /** Thumbnails are wide, posters are tall */
        fun coverSize(item: SearchResponse): Pair<Int, Int> =
            if (item.type == TvType.NSFW) 150.toPx to 84.toPx else 68.toPx to 100.toPx
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> = ViewHolderState(
        SearchResultListBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onClearView(holder: ViewHolderState<Any>) {
        clearImage((holder.view as? SearchResultListBinding)?.imageView)
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: SearchResponse, position: Int) {
        val binding = holder.view as? SearchResultListBinding ?: return
        val (width, height) = coverSize(item)
        val params = binding.listImageHolder.layoutParams
        if (params.width != width || params.height != height) {
            params.width = width
            params.height = height
            binding.listImageHolder.layoutParams = params
        }

        SearchResultBuilder.bind(
            clickCallback, item, position, binding.root, coverSize = width to height,
            instantCover = true
        )

        // Always shown, a list without titles would be useless
        binding.imageText.isVisible = true
        binding.listInfo.text = listOfNotNull(
            siteTitle(item.apiName), item.score?.toStringNull(0.1, 10, 1)?.let { "★ $it" }
        ).joinToString(" · ")
    }
}
