package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isGone
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.clips.CardClips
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
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.KeptPictures
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.placeholder
import com.lagradost.cloudstream3.utils.ImageLoader.hasCover
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.ImageLoader.rememberCover

/** Neutral dark gray behind the hero until any picture is available (never plain black) */
private const val HERO_PLACEHOLDER_COLOR = 0xFF2E2E36.toInt()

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
                CardClips.stopIf(binding.homeScrollPreview)
                binding.homeScrollPreview.setOnClickListener(null)
                detachQualityListener(binding.homeScrollPreviewQuality)
                Covers.arrived(binding.homeScrollPreview)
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
                if (previewImg.tag != posterUrl) CardClips.stopIf(previewImg)
                previewImg.setOnTouchListener { _, ev ->
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                        val sr = object : SearchResponse {
                            override val name: String = item.name
                            override val url: String = item.url
                            override val apiName: String = item.apiName
                            override var type: TvType? = item.type
                            override var posterUrl: String? = posterUrl
                            override var posterHeaders: Map<String, String>? = item.posterHeaders
                            override var id: Int? = null
                            override var quality: SearchQuality? = null
                            override var score: com.lagradost.cloudstream3.Score? = item.score
                        }
                        com.lagradost.cloudstream3.ui.player.WarmPlayerHandoff.preStartOnTouchDown(sr)
                    }
                    false
                }
                previewImg.setOnClickListener {
                    val sr = object : SearchResponse {
                        override val name: String = item.name
                        override val url: String = item.url
                        override val apiName: String = item.apiName
                        override var type: TvType? = item.type
                        override var posterUrl: String? = posterUrl
                        override var posterHeaders: Map<String, String>? = item.posterHeaders
                        override var id: Int? = null
                        override var quality: SearchQuality? = null
                        override var score: com.lagradost.cloudstream3.Score? = item.score
                    }
                    if (!com.lagradost.cloudstream3.ui.search.SearchHelper.playOnTap(sr, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.HOME))
                        CardClips.togglePlayOnce(previewImg, sr)
                }
                if (posterUrl.isNullOrBlank()) {
                    Covers.arrived(previewImg)
                    previewImg.tag = null
                    previewImg.loadImage(null as String?)
                    if (position == 0) HomeStart.isHeroReady = true
                } else if (previewImg.hasCover(posterUrl) &&
                    com.lagradost.cloudstream3.utils.ThumbValidity.displayed(previewImg)
                ) {
                    Covers.arrived(previewImg)
                    if (position == 0) HomeStart.isHeroReady = true
                } else {
                    val cachedHero = SingletonImageLoader.get(previewImg.context)
                        .memoryCache?.get(MemoryCache.Key(posterUrl))?.image
                    val localHeroBmp = if (cachedHero == null) {
                        com.lagradost.cloudstream3.utils.HomeThumbCache.getBitmap(posterUrl)
                    } else null
                    if (cachedHero != null) {
                        val d = cachedHero.asDrawable(previewImg.resources)
                        previewImg.setImageDrawable(d)
                        previewImg.rememberCover(posterUrl)
                        previewImg.tag = posterUrl
                        Covers.arrived(previewImg)
                        if (position == 0) HomeStart.isHeroReady = true
                        com.lagradost.cloudstream3.utils.HomeThumbCache.saveDrawable(previewImg.context, posterUrl, d, isHero = true)
                    } else if (localHeroBmp != null) {
                        previewImg.setImageBitmap(localHeroBmp)
                        if (position == 0) {
                            com.lagradost.cloudstream3.utils.HomeThumbCache.saveDrawable(
                                previewImg.context, posterUrl, previewImg.drawable, isHero = true
                            )
                        }
                        previewImg.rememberCover(posterUrl)
                        previewImg.tag = posterUrl
                        Covers.arrived(previewImg)
                        if (position == 0) HomeStart.isHeroReady = true
                    } else {
                        val sameCover = previewImg.drawable?.takeIf {
                            com.lagradost.cloudstream3.utils.ThumbValidity.displayed(previewImg) &&
                                (previewImg.getTag(com.lagradost.cloudstream3.R.id.imageView) == posterUrl)
                        }
                        // The hero that is already on screen (or the one shown last time) stays visible
                        // until the new random hero is decoded, so the banner never goes black.
                        val shownHero = if (position == 0) previewImg.drawable?.takeIf {
                            com.lagradost.cloudstream3.utils.ThumbValidity.displayed(previewImg)
                        } else null
                        val lastHero = if (position == 0 && shownHero == null) {
                            com.lagradost.cloudstream3.utils.HomeThumbCache.lastHeroBitmap(previewImg.context)?.let {
                                android.graphics.drawable.BitmapDrawable(previewImg.resources, it)
                            }
                        } else null
                        val keepDrawable = sameCover
                            ?: Covers.inAnySize(previewImg.context, posterUrl)
                            ?: com.lagradost.cloudstream3.utils.LibraryThumbCache.getFromRam(posterUrl)?.let {
                                android.graphics.drawable.BitmapDrawable(previewImg.resources, it)
                            }
                            ?: shownHero
                            ?: lastHero
                            ?: if (position == 0) android.graphics.drawable.ColorDrawable(HERO_PLACEHOLDER_COLOR) else null
                        if (keepDrawable != null && previewImg.drawable !== keepDrawable) {
                            previewImg.setImageDrawable(keepDrawable)
                        }
                        if (position == 0) Covers.expect(previewImg, posterUrl)
                        val keptFile = KeptPictures.fileOf(posterUrl)?.takeIf { it.exists() }
                        val requestBuilder: ImageRequest.Builder.() -> Unit = {
                            compactCover(previewImg)
                            memoryCacheKey(posterUrl)
                            keepDrawable?.let { placeholder(it) }
                            crossfade(false)
                            listener(
                                onSuccess = { _, result ->
                                    previewImg.rememberCover(posterUrl)
                                    previewImg.tag = posterUrl
                                    Covers.arrived(previewImg)
                                    if (position == 0) HomeStart.isHeroReady = true
                                    com.lagradost.cloudstream3.utils.HomeThumbCache.saveDrawable(
                                        previewImg.context,
                                        posterUrl,
                                        result.image.asDrawable(previewImg.resources),
                                        isHero = true
                                    )
                                },
                                onError = { _, _ ->
                                    Covers.arrived(previewImg)
                                    if (position == 0) HomeStart.isHeroReady = true
                                }
                            )
                        }
                        if (keptFile != null) previewImg.loadImage(keptFile, requestBuilder)
                        else previewImg.loadImage(posterUrl, item.posterHeaders, requestBuilder)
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
