package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isGone
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.databinding.HomeScrollViewBinding
import com.lagradost.cloudstream3.databinding.HomeScrollViewTvBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindLogo
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage

class HomeScrollAdapter(
    val callback: ((View, Int, LoadResponse) -> Unit)
) : NoStateAdapter<LoadResponse>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
    a.uniqueUrl == b.uniqueUrl && a.name == b.name
})) {
    var hasMoreItems: Boolean = false

    private var attachedRecycler: androidx.recyclerview.widget.RecyclerView? = null
    private val qualityListener: (String, Int) -> Unit = { url, quality ->
        attachedRecycler?.post {
            val rv = attachedRecycler ?: return@post
            for (i in 0 until itemCount) {
                val item = getItemOrNull(i) ?: continue
                if (item.url == url) {
                    val holder = rv.findViewHolderForAdapterPosition(i) as? ViewHolderState<*>
                    val binding = holder?.view as? HomeScrollViewBinding
                    if (binding != null) {
                        val qText = if (quality > 0) "${quality}p" else ""
                        binding.homeScrollPreviewQuality.text = qText
                        binding.homeScrollPreviewQuality.isGone = qText.isBlank()
                    } else {
                        notifyItemChanged(i)
                    }
                }
            }
        }
    }

    override fun onAttachedToRecyclerView(recyclerView: androidx.recyclerview.widget.RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecycler = recyclerView
        com.lagradost.cloudstream3.ui.clips.PageLinks.addQualityListener(qualityListener)
    }

    override fun onDetachedFromRecyclerView(recyclerView: androidx.recyclerview.widget.RecyclerView) {
        com.lagradost.cloudstream3.ui.clips.PageLinks.removeQualityListener(qualityListener)
        if (attachedRecycler === recyclerView) attachedRecycler = null
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val inflater = LayoutInflater.from(parent.context)
        val binding = if (isLayout(TV or EMULATOR)) {
            HomeScrollViewTvBinding.inflate(inflater, parent, false)
        } else {
            HomeScrollViewBinding.inflate(inflater, parent, false)
        }

        return ViewHolderState(binding)
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        when (val binding = holder.view) {
            is HomeScrollViewBinding -> {
                clearImage(binding.homeScrollPreview)
            }

            is HomeScrollViewTvBinding -> {
                clearImage(binding.homeScrollPreview)
            }
        }
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: LoadResponse,
        position: Int,
    ) {
        val binding = holder.view

        val posterUrl = item.backgroundPosterUrl ?: item.posterUrl

        when (binding) {
            is HomeScrollViewBinding -> {
                binding.homeScrollPreview.loadImage(posterUrl, item.posterHeaders) { compactCover(binding.homeScrollPreview) }
                binding.homeScrollPreviewTags.apply {
                    text = item.tags?.joinToString(" • ") ?: ""
                    isGone = item.tags.isNullOrEmpty()
                    maxLines = 2
                }
                binding.homeScrollPreviewTitle.text = item.name.html()
                val bestP = com.lagradost.cloudstream3.ui.clips.PageLinks.bestQuality(item.url)
                val qText = if (bestP != null && bestP > 0) "${bestP}p" else null
                binding.homeScrollPreviewQuality.apply {
                    text = qText.orEmpty()
                    isGone = qText.isNullOrBlank()
                }

                bindLogo(
                    url = item.logoUrl,
                    headers = item.posterHeaders,
                    titleView = binding.homeScrollPreviewTitle,
                    logoView = binding.homePreviewLogo
                )
            }

            is HomeScrollViewTvBinding -> {
                binding.homeScrollPreview.isFocusable = false
                binding.homeScrollPreview.setOnClickListener { view ->
                    callback.invoke(view ?: return@setOnClickListener, position, item)
                }
                binding.homeScrollPreview.loadImage(posterUrl, item.posterHeaders) { compactCover(binding.homeScrollPreview) }
            }
        }
    }
}
