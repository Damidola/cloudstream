package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.view.isVisible
import androidx.palette.graphics.Palette
import androidx.preference.PreferenceManager
import coil3.request.crossfade
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.LiveSearchResponse
import coil3.asDrawable
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.isMovieType
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.clips.CardClips
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.AppContextUtils.getShortSeasonText
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.fixVisual
import com.lagradost.cloudstream3.utils.ImageLoader.hasCover
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.ImageLoader.rememberCover
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.SubtitleHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.getImageFromDrawable

object SearchResultBuilder {
    private const val COVER_AGAIN_MS = 2_000L

    private val showCache: MutableMap<String, Boolean> = mutableMapOf()
    @Volatile private var showSubKey: String? = null
    @Volatile private var showDubKey: String? = null
    @Volatile private var showTitleKey: String? = null
    @Volatile private var showEpisodeTextKey: String? = null
    @Volatile private var showHdKey: String? = null
    @Volatile private var showRatingKey: String? = null
    @Volatile private var cachedShowSub = false
    @Volatile private var cachedShowDub = false
    @Volatile private var cachedShowTitle = false
    @Volatile private var cachedShowEpisodeText = false
    @Volatile private var cachedShowHd = false
    @Volatile private var cachedShowRating = false
    @Volatile private var cachedDubTint: ColorStateList? = null
    @Volatile private var cachedTitleLines: Int? = null
    @Volatile private var cachedWatchedProgress: Boolean? = null

    private class CardViews(itemView: View) {
        val cardView: ImageView = itemView.findViewById(R.id.imageView)
        val cardText: TextView? = itemView.findViewById(R.id.imageText)
        val textIsDub: TextView? = itemView.findViewById(R.id.text_is_dub)
        val textIsSub: TextView? = itemView.findViewById(R.id.text_is_sub)
        val textFlag: TextView? = itemView.findViewById(R.id.text_flag)
        val rating: TextView? = itemView.findViewById(R.id.text_rating)
        val textDuration: TextView? = itemView.findViewById(R.id.text_duration)
        val textQuality: TextView? = itemView.findViewById(R.id.text_quality)
        val shadow: View? = itemView.findViewById(R.id.title_shadow)
        val bg: CardView = itemView.findViewById(R.id.background_card)
        val bar: ProgressBar? = itemView.findViewById(R.id.watchProgress)
        val playImg: ImageView? = itemView.findViewById(R.id.search_item_download_play)
        val episodeText: TextView? = itemView.findViewById(R.id.episode_text)
        val isCompact: Boolean = itemView.findViewById<View>(R.id.imageTextProvider) != null
        var menuButton: View? = itemView.findViewById(R.id.card_menu)
        var dubBgRes = 0
        var subBgRes = 0
        var ratingBgRes = 0
        var durationBgRes = 0
    }

    private fun viewsOf(itemView: View): CardViews {
        (itemView.getTag(R.id.card_views_tag) as? CardViews)?.let { return it }
        return CardViews(itemView).also { itemView.setTag(R.id.card_views_tag, it) }
    }

    private fun syncShowFlags() {
        cachedShowSub = showSubKey?.let { showCache[it] } ?: false
        cachedShowDub = showDubKey?.let { showCache[it] } ?: false
        cachedShowTitle = showTitleKey?.let { showCache[it] } ?: false
        cachedShowEpisodeText = showEpisodeTextKey?.let { showCache[it] } ?: false
        cachedShowHd = showHdKey?.let { showCache[it] } ?: false
        cachedShowRating = showRatingKey?.let { showCache[it] } ?: false
    }
    @Volatile private var prefListenerRegistered = false
    @Volatile private var lastCardClickMs = 0L
    @Volatile private var lastCardClickUrl: String? = null
    private val viewPosCache = java.util.concurrent.ConcurrentHashMap<Int, DataStoreHelper.PosDur>()
    @Volatile private var viewPosWarmed = false

    fun updateCachedViewPos(id: Int, pos: Long, dur: Long) {
        if (dur >= 30_000L && pos > 0L) {
            viewPosCache[id] = DataStoreHelper.PosDur(pos, dur)
        }
    }

    fun warmViewPosCache() {
        if (viewPosWarmed) return
        viewPosWarmed = true
        try {
            val keys = com.lagradost.cloudstream3.CloudStreamApp.getKeys(
                "${DataStoreHelper.currentAccount}/${com.lagradost.cloudstream3.utils.VIDEO_POS_DUR}"
            ).orEmpty()
            for (k in keys) {
                val id = k.substringAfterLast('/').toIntOrNull() ?: continue
                val pos = com.lagradost.cloudstream3.CloudStreamApp.getKey<DataStoreHelper.PosDur>(k) ?: continue
                if (pos.duration > 0L && pos.position > 0L) {
                    viewPosCache[id] = pos
                }
            }
        } catch (_: Throwable) {
        }
    }
    private val prefListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        when (key) {
            "plus_title_lines" -> cachedTitleLines = prefs.getInt(key, PlusSettings.titleLines)
            "plus_watched_progress" -> cachedWatchedProgress = prefs.getBoolean(key, true)
            else -> if (key != null && key in showCache) {
                showCache[key] = prefs.getBoolean(key, showCache[key] ?: true)
                syncShowFlags()
            }
        }
    }

    private fun ensurePrefListener(context: Context) {
        if (prefListenerRegistered) return
        synchronized(this) {
            if (prefListenerRegistered) return
            val appCtx = context.applicationContext
            val prefs = PreferenceManager.getDefaultSharedPreferences(appCtx)
            cachedTitleLines = PlusSettings.titleLines
            cachedWatchedProgress = PlusSettings.watchedProgressCards
            prefs.registerOnSharedPreferenceChangeListener(prefListener)
            prefListenerRegistered = true
        }
    }

    internal fun titleLinesCached(context: Context): Int {
        ensurePrefListener(context)
        return cachedTitleLines ?: PlusSettings.titleLines.also { cachedTitleLines = it }
    }

    private fun watchedProgressCached(context: Context): Boolean {
        ensurePrefListener(context)
        return cachedWatchedProgress ?: PlusSettings.watchedProgressCards.also { cachedWatchedProgress = it }
    }

    fun updateCache(context: Context?) {
        if (context == null) return
        ensurePrefListener(context)
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)
        cachedTitleLines = PlusSettings.titleLines
        cachedWatchedProgress = PlusSettings.watchedProgressCards

        showSubKey = context.getString(R.string.show_sub_key)
        showDubKey = context.getString(R.string.show_dub_key)
        showTitleKey = context.getString(R.string.show_title_key)
        showEpisodeTextKey = context.getString(R.string.show_episode_text_key)
        showHdKey = context.getString(R.string.show_hd_key)
        showRatingKey = context.getString(R.string.show_rating_key)
        for (k in context.resources.getStringArray(R.array.poster_ui_options_values)) {
            showCache[k] = settingsManager.getBoolean(k, showCache[k] ?: true)
        }
        syncShowFlags()
    }

    /** Also called when the length is found after the card is already on screen */
    fun bindDuration(itemView: View, meta: SearchMeta?) {
        val views = viewsOf(itemView)
        views.textDuration?.apply {
            val seconds = meta?.durationSeconds
            val show = seconds != null
            if (isVisible != show) isVisible = show
            if (seconds != null) {
                val minutes = seconds / 60
                val label = when {
                    meta.exact -> SearchFilterEngine.formatClock(seconds)
                    minutes >= 60 ->
                        context.getString(R.string.length_hours_minutes, minutes / 60, minutes % 60)

                    else -> context.getString(R.string.length_minutes, minutes)
                }
                if (!TextUtils.equals(text, label)) text = label
            }
        }
        roundCorners(views)
    }

    /** Three points at the corner of the picture */
    private fun menuButton(itemView: View, views: CardViews): View? {
        views.menuButton?.let { return it }
        // Their pictures are too small for it
        val parent = (if (views.isCompact) views.bg else views.cardView.parent as? FrameLayout) ?: return null
        val density = itemView.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val button = ImageView(itemView.context).apply {
            id = R.id.card_menu
            setImageResource(R.drawable.ic_baseline_more_vert_24)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            setBackgroundResource(R.drawable.card_menu_background)
            contentDescription = context.getString(R.string.title_settings)
            setPadding(dp(9), dp(9), dp(9), dp(9))
        }
        // Below the length of the video, which is at the bottom in the list
        val hasLengthAbove = !views.isCompact && parent.id != R.id.list_image_holder
        parent.addView(
            button, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.TOP or Gravity.END).apply {
                if (hasLengthAbove) topMargin = dp(24)
            }
        )
        views.menuButton = button
        return button
    }

    /** Makes the rounded corners more round on the top and bottom element without redundant allocations or setBackgroundResource */
    private fun roundCorners(views: CardViews) {
        val dubVis = views.textIsDub?.isVisible == true
        val subVis = views.textIsSub?.isVisible == true
        val ratVis = views.rating?.isVisible == true
        val durVis = views.textDuration?.isVisible == true
        val total = (if (dubVis) 1 else 0) + (if (subVis) 1 else 0) +
            (if (ratVis) 1 else 0) + (if (durVis) 1 else 0)
        if (total == 0) return
        var idx = 0
        fun resFor(i: Int) = when {
            total == 1 -> R.drawable.bg_color_both
            i == 0 -> R.drawable.bg_color_top
            i == total - 1 -> R.drawable.bg_color_bottom
            else -> R.drawable.bg_color_center
        }
        if (dubVis) {
            val res = resFor(idx++)
            if (views.dubBgRes != res) {
                views.dubBgRes = res
                views.textIsDub?.setBackgroundResource(res)
            }
        }
        if (subVis) {
            val res = resFor(idx++)
            if (views.subBgRes != res) {
                views.subBgRes = res
                views.textIsSub?.setBackgroundResource(res)
            }
        }
        if (ratVis) {
            val res = resFor(idx++)
            if (views.ratingBgRes != res) {
                views.ratingBgRes = res
                views.rating?.setBackgroundResource(res)
            }
        }
        if (durVis) {
            val res = resFor(idx)
            if (views.durationBgRes != res) {
                views.durationBgRes = res
                views.textDuration?.setBackgroundResource(res)
            }
        }
    }

    @SuppressLint("StringFormatInvalid")
    fun bind(
        clickCallback: (SearchClickCallback) -> Unit,
        card: SearchResponse,
        position: Int,
        itemView: View,
        nextFocusUp: Int? = null,
        nextFocusDown: Int? = null,
        colorCallback: ((Palette) -> Unit)? = null,
        /** Width and height of the cover, with it the cover is there before the card is */
        coverSize: Pair<Int, Int>? = null,
        instantCover: Boolean = false,
        highQualityCover: Boolean = false,
        skipCoverLoad: Boolean = false,
        libraryCover: Boolean = false
    ) {
        val views = viewsOf(itemView)
        val cardView = views.cardView
        val cardText = views.cardText
        val textIsDub = views.textIsDub
        val textIsSub = views.textIsSub
        val textFlag = views.textFlag
        val rating = views.rating
        val textQuality = views.textQuality
        val shadow = views.shadow
        val bg = views.bg
        val bar = views.bar
        val playImg = views.playImg
        val episodeText = views.episodeText

        // Do logic

        if (bar?.isVisible == true) bar.isVisible = false
        if (playImg?.isVisible == true) playImg.isVisible = false
        if (textIsDub?.isVisible == true) textIsDub.isVisible = false
        if (textIsSub?.isVisible == true) textIsSub.isVisible = false
        if (textFlag?.isVisible == true) textFlag.isVisible = false
        if (rating?.isVisible == true) rating.isVisible = false
        if (episodeText?.isVisible == true) episodeText.isVisible = false

        if (showTitleKey == null) updateCache(itemView.context)
        val showSub = cachedShowSub
        val showDub = cachedShowDub
        val showTitle = cachedShowTitle
        val showEpisodeText = cachedShowEpisodeText
        val showHd = cachedShowHd
        val showRatingView = cachedShowRating
        if (card is SyncAPI.LibraryItem) {
            val ratingText = card.personalRating?.toStringNull(0.1, 10, 1)
            val showRating = !ratingText.isNullOrBlank()
            rating?.isVisible = showRating
            if (showRating) {
                rating?.text = ratingText
            }
        } else if (showRatingView) {
            val ratingText = card.score?.toStringNull(0.1, 10, 1)
            val showRating = !ratingText.isNullOrBlank()
            rating?.isVisible = showRating
            if (showRating) {
                rating?.text = ratingText
            }
        }

        shadow?.isVisible = showTitle

        when (card.quality) {
            SearchQuality.BlueRay -> R.string.quality_blueray
            SearchQuality.Cam -> R.string.quality_cam
            SearchQuality.CamRip -> R.string.quality_cam_rip
            SearchQuality.DVD -> R.string.quality_dvd
            SearchQuality.HD -> R.string.quality_hd
            SearchQuality.HQ -> R.string.quality_hq
            SearchQuality.HdCam -> R.string.quality_cam_hd
            SearchQuality.Telecine -> R.string.quality_tc
            SearchQuality.Telesync -> R.string.quality_ts
            SearchQuality.WorkPrint -> R.string.quality_workprint
            SearchQuality.SD -> R.string.quality_sd
            SearchQuality.FourK -> R.string.quality_4k
            SearchQuality.UHD -> R.string.quality_uhd
            SearchQuality.SDR -> R.string.quality_sdr
            SearchQuality.HDR -> R.string.quality_hdr
            SearchQuality.WebRip -> R.string.quality_webrip
            null -> null
        }?.let { textRes ->
            textQuality?.setText(textRes)
            textQuality?.isVisible = showHd
        } ?: run {
            textQuality?.isVisible = false
        }

        cardText?.setTitle(com.lagradost.cloudstream3.ui.search.cardTitle(card), alreadyClean = true)
        val titleLines = if (isLayout(PHONE)) titleLinesCached(itemView.context) else 0
        if (isLayout(PHONE)) cardText?.apply {
            val targetMax = titleLines.coerceAtLeast(1)
            if (maxLines != targetMax) maxLines = targetMax
            if (ellipsize != TextUtils.TruncateAt.END) ellipsize = TextUtils.TruncateAt.END
        }
        // Nothing but the title would be left of a row of the list
        val hasTitle = showTitle && (!isLayout(PHONE) || titleLines > 0 || views.isCompact)
        if (cardText != null && cardText.isVisible != hasTitle) cardText.isVisible = hasTitle
        if (shadow != null && shadow.isVisible != hasTitle) shadow.isVisible = hasTitle
        if (!cardView.isVisible) cardView.isVisible = true
        Covers.attachLibrary(cardView, card.takeIf { libraryCover })
        fun loadCover(
            url: String, headers: Map<String, String>?, isAgain: Boolean = false,
            onError: (Throwable) -> Unit
        ) {
            fun failed(error: Throwable) {
                if (libraryCover && com.lagradost.cloudstream3.utils.LibraryThumbCache.hasDrawable(cardView))
                    return
                // The connection was lost for a moment, the picture itself is fine
                if (isAgain || !isLayout(PHONE) || CoverFinder.isBroken(error)) onError(error)
                else cardView.postDelayed({
                    if (CoverFinder.isShown(cardView, card))
                        loadCover(url, headers, isAgain = true, onError)
                }, COVER_AGAIN_MS)
            }
            if (isLayout(PHONE)) {
                if (coverSize != null && coverSize.first > 0 && coverSize.second > 0) {
                    val requested = Covers.Cover(url, headers, coverSize.first, coverSize.second, highQualityCover)
                    return if (instantCover) Covers.showInstantly(cardView, requested, ::failed)
                    else Covers.show(cardView, requested, ::failed)
                }
                if (cardView.hasCover(url)) return
                Covers.reset(cardView)
            }
            cardView.loadImage(url, headers) {
                if (isLayout(PHONE)) {
                    compactCover(cardView, Squeezed.transformationFor(url))
                    crossfade(false)
                } else {
                    compactCover(cardView)
                }
                error { getImageFromDrawable(itemView.context, R.drawable.default_cover) }
                listener(
                    onSuccess = { _, result ->
                        cardView.rememberCover(url)
                        if (libraryCover) {
                            val app = itemView.context.applicationContext ?: itemView.context
                            com.lagradost.cloudstream3.utils.LibraryThumbCache.saveCard(
                                app, card, url, result.image.asDrawable(app.resources)
                            )
                        }
                    },
                    onError = { _, result -> failed(result.throwable) }
                )
            }
        }

        fun findCover(error: Throwable? = null) {
            if (isLayout(PHONE)) CoverFinder.find(
                cardView, card, isBroken = error != null && CoverFinder.isBroken(error)
            ) { loadCover(it.url, it.headers) {} }
        }

        val cover = CoverFinder.attach(cardView, card)
        val skipValidCover = skipCoverLoad &&
            com.lagradost.cloudstream3.utils.LibraryThumbCache.hasDrawable(cardView)
        if (!skipValidCover) {
        val posterUrl = card.posterUrl
        fun libraryFailed(error: Throwable?) {
            if (!libraryCover) {
                if (error != null) findCover(error)
                return
            }
            com.lagradost.cloudstream3.utils.LibraryThumbCache.recover(cardView, card) {
                findCover(error)
            }
        }
        if (cover != null) loadCover(cover.url, cover.headers) { error ->
            if (libraryCover) libraryFailed(error)
        }
        else if (!posterUrl.isNullOrEmpty()) loadCover(
            posterUrl, card.posterHeaders,
            onError = { error -> if (libraryCover) libraryFailed(error) else findCover(error) }
        )
        else {
            // The same card without a poster keeps its placeholder instead of loading it again
            val placeholder = cardView.getTag(R.id.wanted_cover) == "default|" + card.apiName + "|" + card.url
            if (!placeholder || cardView.drawable == null) {
                if (isLayout(PHONE)) Covers.reset(cardView)
                cardView.loadImage(R.drawable.default_cover)
                cardView.setTag(R.id.wanted_cover, "default|" + card.apiName + "|" + card.url)
            }
            findCover()
        }
        }

        fun click(view: View?) {
            val now = android.os.SystemClock.uptimeMillis()
            if (card.url == lastCardClickUrl && now - lastCardClickMs < 250L) return
            lastCardClickMs = now
            lastCardClickUrl = card.url
            if (isLayout(PHONE)) com.lagradost.cloudstream3.ui.search.TappedPlayerCover.remember(card, itemView)
            clickCallback.invoke(
                SearchClickCallback(
                    if (card is DataStoreHelper.ResumeWatchingResult) SEARCH_ACTION_PLAY_FILE else SEARCH_ACTION_LOAD,
                    view ?: return,
                    position,
                    card
                )
            )
        }

        fun longClick(view: View?) {
            clickCallback.invoke(
                SearchClickCallback(
                    SEARCH_ACTION_SHOW_METADATA,
                    view ?: return,
                    position,
                    card
                )
            )
        }

        fun focus(view: View?, focus: Boolean) {
            if (focus) {
                clickCallback.invoke(
                    SearchClickCallback(
                        SEARCH_ACTION_FOCUSED,
                        view ?: return,
                        position,
                        card
                    )
                )
            }
        }

        bg.isFocusable = false
        bg.isFocusableInTouchMode = false
        if (!isLayout(TV)) {
            bg.setOnClickListener {
                click(it)
            }
            if (!isLayout(PHONE)) {
                bg.setOnLongClickListener {
                    longClick(it)
                    return@setOnLongClickListener true
                }
            }
        }
        //
        //
        //

        itemView.setOnClickListener {
            click(it)
        }
        if (isLayout(PHONE)) {
            val downPreStart = android.view.View.OnTouchListener { _, ev ->
                if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                    com.lagradost.cloudstream3.ui.player.WarmPlayerHandoff.preStartOnTouchDown(card)
                }
                false
            }
            bg.setOnTouchListener(downPreStart)
            itemView.setOnTouchListener(downPreStart)
        }
        if (nextFocusUp != null) {
            itemView.nextFocusUpId = nextFocusUp
        }

        if (nextFocusDown != null) {
            itemView.nextFocusDownId = nextFocusDown
        }

        /*when (nextFocusBehavior) {
            true -> itemView.nextFocusLeftId = bg.id
            false -> itemView.nextFocusRightId = bg.id
            null -> {
                bg.nextFocusRightId = -1
                bg.nextFocusLeftId = -1
            }
        }*/

        /*if (nextFocusUp != null) {
            bg.nextFocusUpId = nextFocusUp
        }

        if (nextFocusDown != null) {
            bg.nextFocusDownId = nextFocusDown
        }

        */

        if (isLayout(TV)) {
            // bg.isFocusable = true
            // bg.isFocusableInTouchMode = true
            // bg.touchscreenBlocksFocus = false
            itemView.isFocusableInTouchMode = true
            itemView.isFocusable = true
        }

        /**/

        if (!isLayout(PHONE)) {
            itemView.setOnLongClickListener {
                longClick(it)
                return@setOnLongClickListener true
            }
        }

        /*bg.setOnFocusChangeListener { view, b ->
            focus(view, b)
        }*/

        itemView.setOnFocusChangeListener { view, b ->
            focus(view, b)
        }

        when (card) {
            is LiveSearchResponse -> {
                SubtitleHelper.getFlagFromIso(card.lang)?.let { flagEmoji ->
                    textFlag?.apply {
                        isVisible = true
                        text = flagEmoji
                    }
                }
            }

            is DataStoreHelper.ResumeWatchingResult -> {
                val pos = card.watchPos?.fixVisual()
                if (pos != null) {
                    bar?.max = (pos.duration / 1000).toInt()
                    bar?.progress = (pos.position / 1000).toInt()
                    bar?.visibility = View.VISIBLE
                }
                playImg?.visibility = View.VISIBLE
                if (card.type?.isMovieType() == false && showEpisodeText) {
                    episodeText?.context?.getShortSeasonText(card.episode, card.season)?.let {text->
                        episodeText.text = text
                        episodeText.isVisible = true
                    }
                }
            }

            is AnimeSearchResponse -> {
                val dubStatus = card.dubStatus
                if (!dubStatus.isNullOrEmpty()) {
                    if (dubStatus.contains(DubStatus.Dubbed)) {
                        textIsDub?.isVisible = showDub
                    }
                    if (dubStatus.contains(DubStatus.Subbed)) {
                        textIsSub?.isVisible = showSub
                    }
                }

                val dubEpisodes = card.episodes[DubStatus.Dubbed]
                val subEpisodes = card.episodes[DubStatus.Subbed]

                textIsDub?.apply {
                    val dubText = context.getString(R.string.app_dubbed_text)
                    text = if (dubEpisodes != null && dubEpisodes > 0) {
                        context.getString(R.string.app_dub_sub_episode_text_format)
                            .format(dubText, dubEpisodes)
                    } else {
                        dubText
                    }
                }

                textIsSub?.apply {
                    val subText = context.getString(R.string.app_subbed_text)
                    text = if (subEpisodes != null && subEpisodes > 0) {
                        context.getString(R.string.app_dub_sub_episode_text_format)
                            .format(subText, subEpisodes)
                    } else {
                        subText
                    }
                }
            }
        }

        if (isLayout(PHONE)) {
            // Touching a card opens it at once, without a frame around it
            if (itemView.isFocusableInTouchMode) itemView.isFocusableInTouchMode = false
            if (itemView.foreground != null) itemView.foreground = null
            // Neither does it become white
            if (bg.foreground != null) bg.foreground = null
            if (cardView.foreground != null) cardView.foreground = null
            // Holding it only plays the clip, the menu has a button
            if (itemView.isLongClickable) {
                itemView.setOnLongClickListener(null)
                itemView.isLongClickable = false
            }
            if (bg.isLongClickable) {
                bg.setOnLongClickListener(null)
                bg.isLongClickable = false
            }
            menuButton(itemView, views)?.setOnClickListener { longClick(it) }
        }

        if (card !is DataStoreHelper.ResumeWatchingResult && bar != null) {
            if (watchedProgressCached(itemView.context)) {
                val id = card.id ?: card.url.hashCode()
                val rawPos = viewPosCache[id]
                val pos = rawPos?.fixVisual()
                if (pos != null && pos.duration > 0L && pos.position > 0L) {
                    bar.max = (pos.duration / 1000).toInt().coerceAtLeast(1)
                    bar.progress = (pos.position / 1000).toInt().coerceIn(0, bar.max)
                    bar.visibility = View.VISIBLE
                } else {
                    bar.visibility = View.GONE
                }
            } else {
                bar.visibility = View.GONE
            }
        }

        SearchMetaStore.attach(itemView, card)
        CardClips.attach(itemView, card)
        bindDuration(itemView, SearchMetaStore[card])

        if (textIsDub != null && textIsDub.isVisible) {
            val tint = cachedDubTint
                ?: ColorStateList.valueOf(textIsDub.context.colorFromAttribute(R.attr.textColor))
                    .also { cachedDubTint = it }
            if (textIsDub.backgroundTintList != tint) textIsDub.backgroundTintList = tint
        }
    }
}
