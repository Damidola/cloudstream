package com.lagradost.cloudstream3.ui.search

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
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
    diffCallback = BaseDiffCallback(itemSame = { a, b ->
        a.url == b.url && a.apiName == b.apiName
    })
) {
    companion object {
        val sharedPool = newSharedPool { setMaxRecycledViews(CONTENT, 10) }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> = ViewHolderState(
        SearchResultListBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onClearView(holder: ViewHolderState<Any>) {
        clearImage((holder.view as? SearchResultListBinding)?.imageView)
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: SearchResponse, position: Int) {
        val binding = holder.view as? SearchResultListBinding ?: return
        // Thumbnails are wide, posters are tall
        val wide = item.type == TvType.NSFW
        val width = (if (wide) 150 else 68).toPx
        val height = (if (wide) 84 else 100).toPx
        val params = binding.listImageHolder.layoutParams
        if (params.width != width || params.height != height) {
            params.width = width
            params.height = height
            binding.listImageHolder.layoutParams = params
        }

        SearchResultBuilder.bind(clickCallback, item, position, binding.root)

        // Always shown, a list without titles would be useless
        binding.imageText.isVisible = true
        val year = when (item) {
            is MovieSearchResponse -> item.year
            is TvSeriesSearchResponse -> item.year
            is AnimeSearchResponse -> item.year
            else -> null
        }
        binding.listInfo.text = listOfNotNull(
            item.apiName, year?.toString(), item.score?.toStringNull(0.1, 10, 1)?.let { "★ $it" }
        ).joinToString(" · ")
    }
}
