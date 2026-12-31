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

    private fun detachQualityListener(view: View) {
        @Suppress("UNCHECKED_CAST")
        (view.getTag(com.lagradost.cloudstream3.R.id.home_scroll_preview_quality) as? Pair<((String, Int) -> Unit), View.OnAttachStateChangeListener>)?.let { (listener, attachListener) ->
            com.lagradost.cloudstream3.ui.clips.PageLinks.removeQualityListener(listener)
            view.removeOnAttachStateChangeListener(attachListener)
            view.setTag(com.lagradost.cloudstream3.R.id.home_scroll_preview_quality, null)
        }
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
                detachQualityListener(binding.homeScrollPreviewQuality)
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
                val qView = binding.homeScrollPreviewQuality
                detachQualityListener(qView)
                val bestP = com.lagradost.cloudstream3.ui.clips.PageLinks.bestQuality(item.url)
                val qText = if (bestP != null && bestP > 0) "${bestP}p" else null
                qView.apply {
                    text = qText.orEmpty()
                    isGone = qText.isNullOrBlank()
                }
                if (qText.isNullOrBlank()) {
                    val targetUrl = item.url
                    val listener: (String, Int) -> Unit = { url, quality ->
                        if (url == targetUrl && quality > 0) {
                            qView.post {
                                if (qView.getTag(com.lagradost.cloudstream3.R.id.home_scroll_preview_quality) != null) {
                                    qView.text = "${quality}p"
                                    qView.isGone = false
                                    detachQualityListener(qView)
                                }
                            }
                        }
                    }
                    val attachListener = object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) = Unit
                        override fun onViewDetachedFromWindow(v: View) {
                            detachQualityListener(v)
                        }
                    }
                    qView.setTag(com.lagradost.cloudstream3.R.id.home_scroll_preview_quality, listener to attachListener)
                    com.lagradost.cloudstream3.ui.clips.PageLinks.addQualityListener(listener)
                    qView.addOnAttachStateChangeListener(attachListener)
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
