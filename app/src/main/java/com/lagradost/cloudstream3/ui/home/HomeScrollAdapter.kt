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
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.memory.MemoryCache
import coil3.request.crossfade
import coil3.request.placeholder
import com.lagradost.cloudstream3.utils.ImageLoader.hasCover
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.ImageLoader.rememberCover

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
                binding.homeScrollPreview.tag = null
                binding.homeScrollPreview.setTag(com.lagradost.cloudstream3.R.id.imageView, null)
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
                val previewImg = binding.homeScrollPreview
                if (posterUrl.isNullOrBlank()) {
                    previewImg.tag = null
                    previewImg.loadImage(null as String?)
                } else if (!previewImg.hasCover(posterUrl)) {
                    val cachedHero = SingletonImageLoader.get(previewImg.context)
                        .memoryCache?.get(MemoryCache.Key(posterUrl))?.image
                    if (cachedHero != null) {
                        previewImg.setImageDrawable(cachedHero.asDrawable(previewImg.resources))
                        previewImg.rememberCover(posterUrl)
                        previewImg.tag = posterUrl
                    } else {
                        val keepDrawable = com.lagradost.cloudstream3.utils.Covers.inAnySize(previewImg.context, posterUrl)
                            ?: previewImg.drawable
                        previewImg.loadImage(posterUrl, item.posterHeaders) {
                            compactCover(previewImg)
                            memoryCacheKey(posterUrl)
                            keepDrawable?.let { placeholder(it) }
                            crossfade(false)
                            listener(onSuccess = { _, _ ->
                                previewImg.rememberCover(posterUrl)
                                previewImg.tag = posterUrl
                            })
                        }
                    }
                }
                binding.homeScrollPreviewTags.apply {
                    text = item.tags?.joinToString(" • ") ?: ""
                    isGone = item.tags.isNullOrEmpty()
                    maxLines = 2
                }
                binding.homeScrollPreviewTitle.text = item.name.html()
                binding.homeScrollPreviewQuality.isGone = true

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
