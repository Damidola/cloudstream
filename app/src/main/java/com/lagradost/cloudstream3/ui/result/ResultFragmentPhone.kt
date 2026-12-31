package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.ui.result.ResultFragment.peekDirectPlay
import com.lagradost.cloudstream3.ui.result.ResultFragment.endDirectPlay

import com.lagradost.cloudstream3.utils.CoverMemory.compactCover

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.DecelerateInterpolator
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.ViewCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doOnTextChanged
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.lifecycleScope
import coil3.asImage
import coil3.asDrawable
import coil3.network.httpHeaders
import coil3.request.crossfade
import com.discord.panels.OverlappingPanelsLayout
import com.discord.panels.PanelState
import com.discord.panels.PanelsChildGestureRegionObserver
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.CommonActivity.requestNotificationPermission
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.FragmentResultBinding
import com.lagradost.cloudstream3.databinding.FragmentResultSwipeBinding
import com.lagradost.cloudstream3.databinding.ResultRecommendationsBinding
import com.lagradost.cloudstream3.ui.CardMenu
import com.lagradost.cloudstream3.ui.HiddenVideos
import com.lagradost.cloudstream3.ui.TouchPoint
import com.lagradost.cloudstream3.ui.clips.CardClips
import com.lagradost.cloudstream3.ui.clips.ClipStills
import com.lagradost.cloudstream3.ui.search.Squeezed
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.ui.search.setTitle
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.ResultSyncBinding
import com.lagradost.cloudstream3.databinding.TrailerCustomLayoutBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.mvvm.observeNullable
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_DOWNLOAD
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_LONG_CLICK
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup
import com.lagradost.cloudstream3.ui.player.CS3IPlayer
import com.lagradost.cloudstream3.ui.player.CSPlayerEvent
import com.lagradost.cloudstream3.ui.player.IPlayer
import com.lagradost.cloudstream3.ui.player.PlayerView
import com.lagradost.cloudstream3.ui.player.source_priority.QualityProfileDialog
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindLogo
import com.lagradost.cloudstream3.ui.result.ResultFragment.getStoredData
import com.lagradost.cloudstream3.ui.result.ResultFragment.getStoredPoster
import com.lagradost.cloudstream3.ui.result.ResultFragment.updateUIEvent
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.search.SearchHelper
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.SettingsGeneral.Companion.pickDownloadPath
import com.lagradost.cloudstream3.ui.settings.utils.getChooseFolderLauncher
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.AppContextUtils.isCastApiAvailable
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.loadCache
import com.lagradost.cloudstream3.utils.AppContextUtils.openBrowser
import com.lagradost.cloudstream3.utils.AppContextUtils.updateHasTrailers
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.BatteryOptimizationChecker.openBatteryOptimizationSettings
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Covers
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialogInstant
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showDialog
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import com.lagradost.cloudstream3.utils.UIHelper.populateChips
import com.lagradost.cloudstream3.utils.UIHelper.popupMenuNoIconsAndNoStringRes
import com.lagradost.cloudstream3.utils.UIHelper.setListViewHeightBasedOnItems
import com.lagradost.cloudstream3.utils.UIHelper.setNavigationBarColorCompat
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getBasePath
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.getImageFromDrawable
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.setTextHtml
import com.lagradost.cloudstream3.utils.txt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.roundToInt

/** The page itself comes first */
private const val CLIP_DELAY_MS = 300L

/** What was on screen before stays for this long, most pages are complete by then */
private const val OPEN_MS = 1_800L

/** Only a page that takes longer than this tells that it is loading */
private const val WAIT_MS = 1_500L

/** The page waits so long for its first related videos and the resolution, everything should
 * appear at once */
private const val MAX_WAIT_MS = 3_000L

private const val MAX_TAGS = 40

/** So many are added right after the page has opened */
private const val RECOMMENDATIONS_AFTER_OPEN = 6
/** So many are added while the user scrolls down */
private const val RECOMMENDATIONS_SCROLL = 10

/** Synchronously passes already-known Shorts metadata to the video card so tags, quality, duration & poster render on Frame 0 without blinking. */
internal object ShortsCardSeed {
    data class Data(
        val url: String,
        val quality: Int?,
        val durationMs: Long?,
        val tags: List<String>,
        val frame: android.graphics.Bitmap?,
    )

    @Volatile
    private var pending: Data? = null

    fun put(
        url: String,
        quality: Int?,
        durationMs: Long?,
        tags: List<String>,
        frame: android.graphics.Bitmap?,
    ) {
        pending = Data(url, quality, durationMs, tags, frame)
    }

    fun consume(url: String): Data? {
        val current = pending ?: return null
        if (current.url != url) return null
        pending = null
        return current
    }
}

open class ResultFragmentPhone : BaseFragment<FragmentResultSwipeBinding>(
    BindingCreator.Inflate(FragmentResultSwipeBinding::inflate)
), PlayerView.Callbacks {
    private val gestureRegionsListener =
        object : PanelsChildGestureRegionObserver.GestureRegionsListener {
            override fun onGestureRegionsUpdate(gestureRegions: List<Rect>) {
                binding?.resultOverlappingPanels?.setChildGestureRegions(gestureRegions)
            }
        }

    /** Queue of pending actions that is deferred to after a custom path is set */
    private val pendingPathActions = ConcurrentLinkedDeque<Pair<Int, ResultEpisode>>()

    /**
     * Appends all actions to a queue, and asks for a user to enter the download folder if not already set up.
     *
     * Then processes the queue in the given order, only after the user has selected a folder.
     * This is to defer the download to after a file path is set, due to perms.
     * */
    private fun requirePathForActions(list: Collection<Pair<Int, ResultEpisode>>) {
        pendingPathActions.addAll(list)
        val (_, path) = context?.getBasePath() ?: return
        if (path == null) {
            /** If we have not set any download path, then ask the user for it before we download it */
            try {
                /** Give the user some info of what we are doing and why, even if it may be missed */
                showToast(R.string.download_path_pref)
                pathPicker.launch(Uri.EMPTY)
            } catch (t: Throwable) {
                logError(t)
                /** Something went wrong, TV Device?
                 * Use the fallback behavior of just downloading it even if no path is selected,
                 * and hope it works */
                processPendingActions()
            }
        } else {
            /**
             * Otherwise dispatch everything, as we already have a valid download path
             * Even if this is "wrong", we do not care as the user has entered something
             * */
            processPendingActions()
        }
    }

    /** Clear all the items in the queue and dispatch them to the viewmodel in order */
    private fun processPendingActions() = viewModel.viewModelScope.launchSafe {
        activity?.requestNotificationPermission()
        while (!pendingPathActions.isEmpty()) {
            try {
                val (action, data) = pendingPathActions.pop()
                viewModel.handleAction(
                    EpisodeClickEvent(
                        action,
                        data
                    )
                )
            } catch (_: NoSuchElementException) {
                /** In case of a race */
            }
        }
    }

    private val pathPicker = getChooseFolderLauncher { uri, path ->
        if (uri == null) {
            /** No path selected, clear the list without acting on it, canceling */
            if (!pendingPathActions.isEmpty()) {
                /** Only show on non-empty, just in case */
                showToast(R.string.download_canceled)
                pendingPathActions.clear()
            }
        } else {
            /** Select the folder, and dispatch everything */
            pickDownloadPath(uri, path)
            processPendingActions()
        }
    }

    protected lateinit var viewModel: ResultViewModel2
    protected lateinit var syncModel: SyncViewModel

    protected var resultBinding: FragmentResultBinding? = null
    protected var recommendationBinding: ResultRecommendationsBinding? = null
    protected var syncBinding: ResultSyncBinding? = null
    private var isFromShorts: Boolean = false

    var player: IPlayer = CS3IPlayer()
    protected open var hasPipModeSupport: Boolean = false
    protected open var isFullScreenPlayer: Boolean = true
    protected open var lockRotation: Boolean = true
    protected var playerBinding: TrailerCustomLayoutBinding? = null
    protected var isShowing: Boolean = false

    protected var playerHostView: PlayerView? = null

    open fun updateUIVisibility() {}

    protected fun uiReset() {
        isShowing = false
        updateUIVisibility()
    }

    open fun showMirrorsDialogue() {}
    open fun showTracksDialogue() {}
    open fun openOnlineSubPicker(
        context: android.content.Context,
        loadResponse: LoadResponse?,
        dismissCallback: () -> Unit
    ) {}

    override fun fixLayout(view: View) =
        fitBottom(!MainActivity.isBarShown || isLandscape(), view)

    /** The bar already has the space for the buttons of the system, with it there would be an empty
     * strip above the bar
     * @param isPadded If the page is at the bottom of the screen */
    fun fitBottom(isPadded: Boolean, view: View? = this.view) {
        if (view == null) return
        if (!isPadded) view.updatePadding(bottom = 0)
        fixSystemBarsPadding(view, padBottom = isPadded)
        if (!isPadded) view.updatePadding(bottom = 0)
        ViewCompat.requestApplyInsets(view)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (PlusSettings.openedFromShorts) {
            isFromShorts = true
            PlusSettings.openedFromShorts = false
        }
        PanelsChildGestureRegionObserver.Provider.get().apply {
            resultBinding?.resultCastItems?.let { register(it) }
        }
    }

    var currentTrailers: List<Pair<ExtractorLink, String>> = emptyList()
    var currentTrailerIndex = 0

    override fun nextMirror() {
        currentTrailerIndex++
        loadTrailer()
    }

    override fun hasNextMirror(): Boolean {
        return currentTrailerIndex + 1 < currentTrailers.size
    }

    override fun playerError(exception: Throwable) {
        if (player.getIsPlaying()) { // because we don't want random toasts in player
            playerHostView?.playerError(exception)
        } else {
            nextMirror()
        }
    }

    /** Where its clip was stopped or left */
    private fun stillOf(url: String) =
        if (PlusSettings.pageClips && !isFromShorts) ClipStills.of(url) else null

    /** What is known from the card is there at once and in its place */
    private fun showCard(card: ResultFragment.StoredData) = resultBinding?.apply {
        val shortsSeed = ShortsCardSeed.consume(card.url) ?: retainedShortsSeed?.takeIf { it.url == card.url }
        if (shortsSeed != null) {
            retainedShortsSeed = shortsSeed
            isFromShorts = true
        }
        if (com.lagradost.cloudstream3.plugins.PluginExtras.isShortsSource(card.apiName)) {
            isFromShorts = true
        }
        val cleaner = com.lagradost.cloudstream3.utils.HtmlTextCleaner
        resultTitle.setTitle(
            if (cleaner.isMissingTitle(card.name))
                com.lagradost.cloudstream3.ui.history.HistoryTitles.of(card.name, card.url, card.apiName)
            else card.name
        )
        resultMetaSite.text = siteTitle(card.apiName)
        val initialQuality = com.lagradost.cloudstream3.ui.clips.PageLinks.bestQuality(card.url)
            ?: shortsSeed?.quality
        if (initialQuality != null) {
            isQualityShown = true
            val baseQ = Qualities.getStringByInt(initialQuality)
            val sizeBytes = com.lagradost.cloudstream3.ui.clips.PageLinks.knownSizeBytes(card.url)
            resultMetaQuality.text = if (sizeBytes != null) {
                "$baseQ · " + com.lagradost.cloudstream3.ui.clips.PageLinks.formatSize(sizeBytes)
            } else baseQ
            resultMetaQuality.alpha = 1f
            known += resultMetaQuality
        }
        val seedDurationSec = shortsSeed?.durationMs?.takeIf { it > 0L }?.let { (it / 1000L).toInt() }
            ?: com.lagradost.cloudstream3.ui.search.SearchMetaStore.get(card.url)?.durationSeconds
        if (seedDurationSec != null && seedDurationSec > 0) {
            resultMetaDuration.text = com.lagradost.cloudstream3.ui.search.SearchFilterEngine.formatClock(seedDurationSec)
            resultMetaDuration.isVisible = true
            resultMetaDuration.alpha = 1f
            known += resultMetaDuration
        }
        val cachedTags = (
            com.lagradost.cloudstream3.ui.search.SearchMetaStore.cached(card.apiName, card.url)
                ?: com.lagradost.cloudstream3.ui.search.SearchMetaStore.get(card.url)
            )?.tags.orEmpty()
        val seedTags = if (shortsSeed != null || isFromShorts) {
            com.lagradost.cloudstream3.ui.shorts.ShortsTitleTags.seedTags(
                shortsSeed?.tags.orEmpty() +
                    com.lagradost.cloudstream3.plugins.ShortsTags.clean(cachedTags),
                card.name,
            ).takeIf { it.isNotEmpty() }
        } else {
            com.lagradost.cloudstream3.plugins.ShortsTags.clean(cachedTags).takeIf { it.isNotEmpty() }
        }
        if (!seedTags.isNullOrEmpty()) {
            val capped = seedTags.take(MAX_TAGS)
            resultTag.layoutTransition = null
            shownTags = capped
            populateChips(resultTag, capped, isCopied = true)
            for (i in 0 until resultTag.childCount) {
                val chip = resultTag.getChildAt(i) as? com.google.android.material.chip.Chip ?: continue
                chip.textSize = 13.5f
                chip.setEnsureMinTouchTargetSize(false)
                chip.chipMinHeight = 31.toPx.toFloat()
                chip.chipStartPadding = 9.toPx.toFloat()
                chip.chipEndPadding = 9.toPx.toFloat()
                chip.textStartPadding = 2.toPx.toFloat()
                chip.textEndPadding = 2.toPx.toFloat()
            }
            resultTag.isGone = false
            resultTag.alpha = 1f
            known += resultTag
        }
        resultMetaContentRating.isGone = true
        resultDescription.isGone = true
        val poster = getStoredPoster()
        val still = shortsSeed?.frame?.takeIf { !it.isRecycled }
            ?: if (PlusSettings.pageClips && !isFromShorts) ClipStills.inMemory(card.url) else null
        if (still != null) {
            resultPosterBackground.animate().cancel()
            resultPosterBackground.clearAnimation()
            resultPosterBackground.setImageBitmap(still)
            resultPosterBackground.alpha = 1f
            resultPosterBackground.isVisible = true
        }
        else if (!poster.isNullOrBlank()) {
            val cached = Covers.inAnySize(root.context, poster)
            if (cached != null) resultPosterBackground.setImageDrawable(cached)
            else resultPosterBackground.loadImage(
                poster, headers = arguments?.getStringArray("plusPosterHeaders")?.let { flat ->
                    flat.toList().chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] }
                }
            ) {
                compactCover(resultPosterBackground, Squeezed.transformationFor(poster))
                crossfade(false)
            }
        }

        val preview =
            viewModel.showPreview(card.url, card.apiName, card.name, poster) ?: return@apply
        isPreview = true
        showTexts(preview.page)
        resultPlayMovie.isVisible = true
        resultPlayMovie.setText(R.string.play_movie_button)
        resultPlayMovie.setOnClickListener { isPlayWanted = true }
        resultResumeSeriesButton.setOnClickListener { isPlayWanted = true }
        setDownloadButtonVisible(preview.hasDownload)
        resultEpisodeLoading.isVisible = false
        resultEpisodes.isVisible = false
        resultCastItems.isGone = true
        resultEpisodesText.isGone = true
        resultPlayParent.isVisible = preview.progress == null
        resultResumeParent.isVisible = preview.progress != null
        resultResumeProgressHolder.isVisible = preview.progress != null
        preview.progress?.let { showProgress(it) }
        this@ResultFragmentPhone.binding?.resultBookmarkFab?.isVisible = true

        // The tags come with all others and the related videos
        known += listOfNotNull(
            resultMetaDuration, resultDataHolder,
            this@ResultFragmentPhone.binding?.resultBookmarkFab,
            this@ResultFragmentPhone.binding?.resultHeart
        ).filter { it.isVisible || it.id == R.id.result_heart }
    }

    /** The page is not there yet, but everything that the card has told is */
    private var isPreview = false
    private val isOnlyPreview get() = isPreview && !viewModel.hasLoaded()

    /** Somebody wanted to play it before the page was there */
    private var isPlayWanted = false

    /** These do not have to wait for the page */
    private val known = HashSet<View>()
    private var shownTags: List<String> = emptyList()
    private var retainedShortsSeed: ShortsCardSeed.Data? = null
    private var shortsPosterRequest: coil3.request.Disposable? = null
    private var shortsPosterUrl: String? = null

    /** Loads separately from the view, so the captured frame remains until a better picture is ready. */
    private fun loadShortsPosterWithoutClearing(
        view: android.widget.ImageView,
        url: String?,
        headers: Map<String, String>?,
        frame: android.graphics.Bitmap,
    ) {
        if (url.isNullOrBlank() || shortsPosterUrl == url) return
        shortsPosterRequest?.dispose()
        shortsPosterUrl = url
        val builder = coil3.request.ImageRequest.Builder(view.context)
            .data(url)
            .compactCover(view, Squeezed.transformationFor(url))
            .crossfade(false)
        if (headers != null) {
            builder.httpHeaders(com.lagradost.cloudstream3.utils.ImageLoader.headersOf(headers))
        }
        builder.listener(
            onSuccess = { _, result ->
                if (resultBinding?.resultPosterBackground === view && shortsPosterUrl == url) {
                    val image = result.image
                    val current = view.drawable
                    val currentPixels = if (current != null && current.intrinsicWidth > 0 && current.intrinsicHeight > 0)
                        current.intrinsicWidth.toLong() * current.intrinsicHeight.toLong()
                    else 0L
                    val newPixels = image.width.toLong() * image.height.toLong()
                    val sameFrame = current is android.graphics.drawable.BitmapDrawable && current.bitmap === frame
                    if (image.width > 0 && image.height > 0 &&
                        (current == null || (newPixels > currentPixels && (!sameFrame || newPixels >
                            frame.width.toLong() * frame.height.toLong())))
                    ) {
                        view.setImageDrawable(image.asDrawable(view.resources))
                        view.alpha = 1f
                        view.isVisible = true
                    }
                }
            },
            onError = { _, _ ->
                // Keep the captured frame; a later update may retry.
                if (shortsPosterUrl == url) shortsPosterUrl = null
            }
        )
        shortsPosterRequest = coil3.SingletonImageLoader.get(view.context).enqueue(builder.build())
    }

    private fun showTexts(d: ResultData) = resultBinding?.apply {
        resultVpn.setText(d.vpnText)
        resultInfo.setText(d.metaText)
        resultNoEpisodes.setText(d.noEpisodesFoundText)
        resultMetaType.setText(d.typeText)
        // The length of the card may be rounded in another way, which would look like a flash
        if (resultMetaDuration !in known) resultMetaDuration.setText(d.durationText)
        resultMetaRating.setText(d.ratingText)
        resultMetaStatus.setText(d.onGoingText)
        resultMetaContentRating.setText(d.contentRatingText)
        resultCastText.setText(d.actorsText)
        resultNextAiring.setText(d.nextAiringEpisode)
        resultNextAiringTime.setText(d.nextAiringDate)
        // Tags already known from the card are shown at once, so they do not pop in later
        val shortsTags = retainedShortsSeed?.tags.orEmpty()
        val tags = if (shortsTags.isNotEmpty()) {
            if (isOnlyPreview) {
                // Keep the first layout stable until the full page arrives.
                shortsTags.take(MAX_TAGS)
            } else {
                com.lagradost.cloudstream3.ui.shorts.ShortsTitleTags.deduplicate(shortsTags + d.tags)
                    .take(MAX_TAGS)
            }
        } else d.tags.take(MAX_TAGS)
        resultTag.layoutTransition = null
        if (tags.isEmpty()) {
            if (isOnlyPreview && shownTags.isNotEmpty()) {
                resultTag.isGone = false
                resultTag.alpha = 1f
                known += resultTag
            } else {
                if (shownTags.isNotEmpty() || resultTag.childCount > 0) {
                    shownTags = emptyList()
                    resultTag.removeAllViews()
                }
                resultTag.isGone = true
            }
        } else {
            val sameTags = tags.size == shownTags.size &&
                tags.zip(shownTags).all { (a, b) -> a.equals(b, ignoreCase = true) }
            if (!sameTags || resultTag.childCount != tags.size) {
                shownTags = tags
                populateChips(resultTag, tags, isCopied = true)
                for (i in 0 until resultTag.childCount) {
                    val chip = resultTag.getChildAt(i) as? com.google.android.material.chip.Chip ?: continue
                    chip.textSize = 13.5f
                    chip.setEnsureMinTouchTargetSize(false)
                    chip.chipMinHeight = 31.toPx.toFloat()
                    chip.chipStartPadding = 9.toPx.toFloat()
                    chip.chipEndPadding = 9.toPx.toFloat()
                    chip.textStartPadding = 2.toPx.toFloat()
                    chip.textEndPadding = 2.toPx.toFloat()
                }
            }
            known += resultTag
            if (resultTag.alpha != 1f) resultTag.alpha = 1f
            resultTag.isGone = false
        }
    }

    private fun showProgress(progress: ResumeProgress) = resultBinding?.apply {
        resultNextSeriesButton.isVisible = false
        resultResumeSeriesTitle.isVisible = false
        resultResumeSeriesProgressText.isVisible = true
        resultResumeSeriesProgressText.setText(progress.progressLeft)
        resultResumeSeriesProgress.isVisible = true
        resultResumeSeriesProgress.max = progress.maxProgress
        resultResumeSeriesProgress.progress = progress.progress
    }

    private val waitRunnable = Runnable {
        resultBinding?.resultWait?.isVisible =
            viewModel.page.value !is Resource.Failure && !isPageComplete()
    }

    /** The first related videos are on the page */
    private var isRelatedShown = false
    private var isWaiting = false

    /** The page does not wait for anything any longer */
    private var isTimeOver = false
    private val timeOverRunnable = Runnable {
        isTimeOver = true
        showDetails()
    }

    /** Everything appeared, and nothing may be added in between after that */
    private var isAllShown = false
    private var isQualityShown = false

    private fun isPageComplete(): Boolean {
        if (viewModel.isComplete.value != true) return false
        isAllShown = true
        return true
    }

    private var isClipPlanned = false

    /** Everything else comes at the same moment and not one after the other */
    private fun showDetails() {
        val binding = resultBinding ?: return
        val isComplete = isPageComplete()
        val alpha = if (isComplete) 1f else 0f
        listOfNotNull(
            binding.resultMetaContentRating, binding.resultMetaType,
            binding.resultMetaRating, binding.resultMetaStatus, binding.resultMetaDuration,
            binding.resultDescription, binding.resultCastText, binding.resultCastItems,
            binding.resultVpn, binding.resultInfo, binding.resultNoEpisodes, binding.resultTag,
            binding.resultComingSoon, binding.resultDataHolder,
            this.binding?.resultBookmarkFab, this.binding?.resultHeart
        ).forEach { it.alpha = if (it in known) 1f else alpha }
        syncTopDownloadButton()

        val quality = viewModel.bestQuality.value
        if (quality != null) {
            val baseText = Qualities.getStringByInt(quality)
            val pageUrl = (viewModel.page.value as? Resource.Success)?.value?.url
                ?: arguments?.getString("url")
            val sizeBytes = pageUrl?.let { com.lagradost.cloudstream3.ui.clips.PageLinks.knownSizeBytes(it) }
            val text = if (sizeBytes != null) {
                "$baseText · " + com.lagradost.cloudstream3.ui.clips.PageLinks.formatSize(sizeBytes)
            } else baseText
            if (binding.resultMetaQuality.text?.toString() != text) {
                binding.resultMetaQuality.text = text
            }
            isQualityShown = true
            known += binding.resultMetaQuality
            if (binding.resultMetaQuality.alpha != 1f) binding.resultMetaQuality.alpha = 1f
        } else if (!isQualityShown) {
            binding.resultMetaQuality.alpha = 0f
        }

        // It would only slow down the page
        if (isComplete && !isClipPlanned) {
            isClipPlanned = true
            binding.resultPosterBackground.removeCallbacks(clipRunnable)
            binding.resultPosterBackground.postDelayed(clipRunnable, CLIP_DELAY_MS)
        }

        binding.root.removeCallbacks(waitRunnable)
        binding.resultWait.isVisible = false
        if (!isComplete) binding.root.postDelayed(waitRunnable, WAIT_MS)
    }

    private fun ensureTrailerPlayer(ctx: android.content.Context) {
        if (playerHostView != null) return
        val root = binding?.root ?: return
        val host = PlayerView(ctx)
        host.player = player
        host.hasPipModeSupport = hasPipModeSupport
        host.callbacks = this
        host.bindViews(root)
        playerBinding = root.findViewById<View?>(R.id.player_holder)?.let {
            TrailerCustomLayoutBinding.bind(it)
        }
        host.initialize()
        playerHostView = host
    }

    private fun loadTrailer(index: Int? = null) {

        val isSuccess =
            currentTrailers.getOrNull(index ?: currentTrailerIndex)
                ?.let { (extractedTrailerLink, _) ->
                    context?.let { ctx ->
                        ensureTrailerPlayer(ctx)
                        player.onPause()
                        player.loadPlayer(
                            ctx,
                            false,
                            extractedTrailerLink,
                            null,
                            startPosition = 0L,
                            subtitles = emptySet(),
                            subtitle = null,
                            autoPlay = false,
                            preview = false
                        )
                        true
                    } ?: run {
                        false
                    }
                } ?: run {
                false
            }
        //result_trailer_thumbnail?.setImageBitmap(result_poster_background?.drawable?.toBitmap())


        // result_trailer_loading?.isVisible = isSuccess
        val turnVis = !isSuccess && !isFullScreenPlayer
        resultBinding?.apply {
            // If we load a trailer, then cancel the big logo and only show the small title
            if (isSuccess) {
                // This is still a bit of a race condition, but it should work if we have the
                // trailers observe after the page observe!
                bindLogo(
                    url = null,
                    headers = null,
                    logoView = backgroundPosterWatermarkBadge,
                    titleView = resultTitle
                )
            }
            resultSmallscreenHolder.isVisible = turnVis
            resultPosterBackgroundHolder.apply {
                val fadeIn: Animation = AlphaAnimation(alpha, if (turnVis) 1.0f else 0.0f).apply {
                    interpolator = DecelerateInterpolator()
                    duration = 200
                    fillAfter = true
                }
                clearAnimation()
                startAnimation(fadeIn)
            }

            // We don't want the trailer to be focusable if it's not visible
            resultSmallscreenHolder.descendantFocusability = if (isSuccess) {
                ViewGroup.FOCUS_AFTER_DESCENDANTS
            } else {
                ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            binding?.resultFullscreenHolder?.isVisible = !isSuccess && isFullScreenPlayer
        }
        //player_view?.apply {
        //alpha = 0.0f
        //ObjectAnimator.ofFloat(player_view, "alpha", 1f).apply {
        //    duration = 200
        //    start()
        //}

        //val fadeIn: Animation = AlphaAnimation(0.0f, 1f).apply {
        //    interpolator = DecelerateInterpolator()
        //    duration = 2000
        //    fillAfter = true
        //}
        //startAnimation(fadeIn)
        //}
    }

    private fun setTrailers(trailers: List<Pair<ExtractorLink, String>>?) {
        context?.updateHasTrailers()
        if (!LoadResponse.isTrailersEnabled) return
        currentTrailers = trailers?.sortedBy { -it.first.quality } ?: emptyList()
        loadTrailer()
    }

    override fun onDestroyView() {
        PanelsChildGestureRegionObserver.Provider.get().let { obs ->
            resultBinding?.resultCastItems?.let {
                obs.unregister(it)
            }

            obs.removeGestureRegionsUpdateListener(gestureRegionsListener)
        }

        // A destroyed view is not proof that a player was launched.
        // The ViewModel records the actual launch.

        updateUIEvent -= ::updateUI
        resultBinding?.root?.removeCallbacks(waitRunnable)
        resultBinding?.root?.removeCallbacks(timeOverRunnable)
        isRelatedShown = false
        isWaiting = false
        isTimeOver = false
        isAllShown = false
        isQualityShown = false
        isClipPlanned = false
        isMoreWanted = false
        isPreview = false
        isPlayWanted = false
        known.clear()
        shownTags = emptyList()
        shortsPosterRequest?.dispose()
        shortsPosterRequest = null
        shortsPosterUrl = null
        resultBinding?.resultPosterBackground?.let { CardClips.stopPage(it) }
        recommendationJob?.cancel()
        submittedRecommendations = emptyList()
        areFirstRecommendationsRendered = false
        playerHostView?.release()
        playerHostView = null
        playerBinding = null
        resultBinding?.resultScroll?.setOnClickListener(null)
        resultBinding = null
        syncBinding = null
        recommendationBinding = null
        activity?.detachBackPressedCallback(this@ResultFragmentPhone.toString())
        super.onDestroyView()
    }

    var loadingDialog: Dialog? = null
    var popupDialog: Dialog? = null

    /**
     * Sets next focus to allow navigation up and down between 2 views
     * if either of them is null nothing happens.
     **/
    private fun setFocusUpAndDown(upper: View?, down: View?) {
        if (upper == null || down == null) return
        upper.nextFocusDownId = down.id
        down.nextFocusUpId = upper.id
    }

    var selectSeason: String? = null
    var selectEpisodeRange: String? = null

    /** Whether the loaded video or its preview can be downloaded */
    private var downloadAvailable = false

    private fun setDownloadButtonVisible(available: Boolean) {
        downloadAvailable = available
        syncTopDownloadButton()
    }

    /** The top download icon appears under the same conditions as the former button below Play */
    private fun syncTopDownloadButton() {
        val button = binding?.downloadButton ?: return
        val page = resultBinding ?: return
        val visible = downloadAvailable && page.resultFinishLoading.isVisible &&
                page.resultDataHolder.isVisible && page.resultMovieParent.isVisible
        if (button.isVisible != visible) button.isVisible = visible
        button.alpha = page.resultDataHolder.alpha
    }

    /** Some plugins put more than the link of the page into the url */
    private fun realLink(url: String): String? = if (url.startsWith("http")) url
    else Regex("https?://[^\\s\"'\\\\]+").find(url.replace("\\/", "/"))?.value

    private fun setUrl(url: String?) {
        val link = url?.let { realLink(it) }
        binding?.resultCopyLink?.apply {
            isVisible = link != null
            setOnClickListener {
                clipboardHelper(txt(R.string.result_copy_link), link ?: return@setOnClickListener)
            }
        }
        if (url == null) return

        resultBinding?.resultReloadConnectionOpenInBrowser?.setOnClickListener {
            view?.context?.openBrowser(url)
        }

        resultBinding?.resultMetaSite?.setOnClickListener {
            view?.context?.openBrowser(url)
        }
    }

    private fun reloadViewModel(forceReload: Boolean) {
        if (!viewModel.hasLoaded() || forceReload) {
            val storedData = getStoredData() ?: return
            viewModel.load(
                activity,
                storedData.url,
                storedData.apiName,
                storedData.showFillers,
                storedData.dubStatus,
                storedData.start
            )
        }
    }

    private var isOnlyForPlayer = false
    private var directPlayReturning = false

    private fun restoreDirectPlayCard() {
        isOnlyForPlayer = false
        endDirectPlay()
        com.lagradost.cloudstream3.ui.ScreenPicture.remove()
        com.lagradost.cloudstream3.ui.ScreenPicture.cancelDirect()
        binding?.root?.alpha = 1f
    }

    override fun onResume() {
        // Back from the player to where the video was touched
        if (isOnlyForPlayer && viewModel.hasLaunchedPlayerForOnlyMode) {
            if (!directPlayReturning) {
                directPlayReturning = true
                val host = activity?.supportFragmentManager
                    ?.findFragmentById(R.id.nav_host_fragment) as? androidx.navigation.fragment.NavHostFragment
                val controller = host?.navController
                val entryId = viewModel.directPlayEntryId
                // Post so navigation does not run inside the fragment lifecycle callback
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    val current = controller?.currentBackStackEntry
                    if (controller != null && current != null &&
                        current.destination.id == R.id.navigation_results_phone &&
                        entryId != null && current.id == entryId
                    ) {
                        controller.popBackStack()
                    } else {
                        directPlayReturning = false
                    }
                }
            }
        }
        afterPluginsLoadedEvent += ::reloadViewModel
        activity?.setNavigationBarColorCompat(R.attr.primaryBlackBackground)
        context?.let { ctx ->
            playerHostView?.onResume(ctx)
            playerHostView?.setupKeyEventListener()
        }
        super.onResume()
        applyRecommendationColumns()
        resultBinding?.resultPosterBackground?.let {
            it.removeCallbacks(clipRunnable)
            it.postDelayed(clipRunnable, CLIP_DELAY_MS)
        }
        TouchPoint.onSwipeUp = onSwipeUp
        PanelsChildGestureRegionObserver.Provider.get()
            .addGestureRegionsUpdateListener(gestureRegionsListener)
    }

    override fun onStop() {
        afterPluginsLoadedEvent -= ::reloadViewModel
        playerHostView?.onStop()
        super.onStop()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun updateUI(id: Int?) {
        syncModel.updateUserData()
        viewModel.reloadEpisodes()
    }

    override fun onBindingCreated(binding: FragmentResultSwipeBinding, savedInstanceState: Bundle?) {
        // Play on tap: hide Result card immediately so it never flashes before/after player.
        // Do not call getStoredData() here: it consumes the start action.
        isOnlyForPlayer = peekDirectPlay()
        if (isOnlyForPlayer) binding.root.alpha = 0f
        // Set up sub-binding references
        viewModel = ViewModelProvider(this)[ResultViewModel2::class.java]
        syncModel = ViewModelProvider(this)[SyncViewModel::class.java]
        if (isOnlyForPlayer && viewModel.directPlayEntryId == null) {
            val host = activity?.supportFragmentManager
                ?.findFragmentById(R.id.nav_host_fragment) as? androidx.navigation.fragment.NavHostFragment
            host?.navController?.currentBackStackEntry?.let { entry ->
                if (entry.destination.id == R.id.navigation_results_phone)
                    viewModel.directPlayEntryId = entry.id
            }
        }
        updateUIEvent += ::updateUI

        val classicRec = PlusSettings.classicRecommendations
        resultBinding = binding.fragmentResult
        binding.endPanel.isVisible = classicRec
        binding.fragmentResult.resultRecommendations.root.isVisible = !classicRec
        recommendationBinding = if (classicRec) {
            binding.resultRecommendationsPanel.apply {
                root.setPadding(0, 4.toPx, 0, 0)
                root.layoutParams = root.layoutParams?.apply {
                    height = ViewGroup.LayoutParams.MATCH_PARENT
                }
                resultRecommendationsTitle.isVisible = false
                resultRecommendationsList.apply {
                    isNestedScrollingEnabled = false
                    layoutManager = object : androidx.recyclerview.widget.GridLayoutManager(context, 3) {
                        override fun canScrollVertically(): Boolean = false
                    }
                    layoutParams = layoutParams?.apply {
                        height = ViewGroup.LayoutParams.MATCH_PARENT
                    }
                    setPadding(2.toPx, 2.toPx, 2.toPx, 16.toPx)
                    clipToPadding = false
                }
            }
        } else {
            binding.fragmentResult.resultRecommendations
        }
        applyRecommendationColumns()
        syncBinding = binding.resultSync

        // Unregister while the cast list is still attached. unregister() removes the scroll listener
        // from view.viewTreeObserver, which is a new one once the view is detached (as it is in
        // onDestroyView), so the window's observer would keep the listener and this whole page.
        binding.fragmentResult.resultCastItems.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    PanelsChildGestureRegionObserver.Provider.get().unregister(v)
                }
            }
        )

        // Trailer player is initialized lazily only when a trailer actually loads
        if (context == null) return

        // ===== setup =====
        val storedData = getStoredData() ?: return
        if (storedData.restart || !viewModel.hasLoaded())
            viewModel.load(
                activity,
                storedData.url,
                storedData.apiName,
                storedData.showFillers,
                storedData.dubStatus,
                storedData.start
            )

        if (!viewModel.hasLoaded()) showCard(storedData)
        else retainedShortsSeed?.takeIf { it.url == storedData.url }?.frame
            ?.takeUnless { it.isRecycled }?.let { frame ->
                resultBinding?.resultPosterBackground?.apply {
                    setImageBitmap(frame)
                    alpha = 1f
                    isVisible = true
                }
            }
        showDetails()
        // In Play on tap mode, keep ScreenPicture until navigation_player opens so no black screen flashes.
        // For normal card opens (including from TikTok), hold briefly (<=220ms) until cover & top icons are ready so nothing flashes.
        if (isOnlyForPlayer) {
            com.lagradost.cloudstream3.ui.ScreenPicture.waitFor(10_000L, isAnimated = false) { false }
        } else {
            Covers.hold(binding.root, 220L, isAnimated = false) {
                val page = viewModel.page.value
                page is Resource.Failure || (page is Resource.Success &&
                    isPageComplete() &&
                    resultBinding?.resultPosterBackground?.drawable != null)
            }
        }

        val openingRoot = binding.root
        openingRoot.post {
            if (resultBinding?.root !== binding.fragmentResult.root) return@post
            activity?.window?.decorView?.clearFocus()
            context?.updateHasTrailers()
            hideKeyboard(openingRoot)
            setUrl(storedData.url)
            syncModel.addFromUrl(storedData.url)
        }
        if (!isOnlyForPlayer) {
            val cacheActivity = activity
            this@ResultFragmentPhone.ioSafe { cacheActivity?.loadCache() }
        }
        val api = APIHolder.getApiFromNameNull(storedData.apiName)

        // This may not be 100% reliable, and may delay for small period
        // before resultCastItems will be scrollable again, but this does work
        // most of the time.
        binding.resultOverlappingPanels.registerEndPanelStateListeners(
            object : OverlappingPanelsLayout.PanelStateListener {
                override fun onPanelStateChange(panelState: PanelState) {
                    PanelsChildGestureRegionObserver.Provider.get().apply {
                        resultBinding?.resultCastItems?.let { register(it) }
                    }
                }
            }
        )

        // ===== ===== =====

        resultBinding?.apply {
            resultReloadConnectionerror.setOnClickListener {
                viewModel.load(
                    activity,
                    storedData.url,
                    storedData.apiName,
                    storedData.showFillers,
                    storedData.dubStatus,
                    storedData.start
                )
            }

            resultCastItems.setLinearListLayout(
                isHorizontal = true,
                nextLeft = FOCUS_SELF,
                nextRight = FOCUS_SELF
            )
            /*resultCastItems.layoutManager = object : LinearListLayout(view.context) {
                override fun onRequestChildFocus(
                    parent: RecyclerView,
                    state: RecyclerView.State,
                    child: View,
                    focused: View?
                ): Boolean {
                    // Make the cast always focus the first visible item when focused
                    // from somewhere else. Otherwise, it jumps to the last item.
                    return if (parent.focusedChild == null) {
                        scrollToPosition(this.findFirstCompletelyVisibleItemPosition())
                        true
                    } else {
                        super.onRequestChildFocus(parent, state, child, focused)
                    }
                }
            }.apply {
                this.orientation = RecyclerView.HORIZONTAL
            }*/
            resultCastItems.setRecycledViewPool(ActorAdaptor.sharedPool)
            resultCastItems.adapter = ActorAdaptor()
            resultEpisodes.setRecycledViewPool(EpisodeAdapter.sharedPool)
            resultEpisodes.itemAnimator = null
            resultEpisodes.adapter =
                EpisodeAdapter(
                    api?.hasDownloadSupport == true,
                    { episodeClick ->
                        when (episodeClick.action) {
                            ACTION_DOWNLOAD_EPISODE, ACTION_DOWNLOAD_MIRROR -> {
                                requirePathForActions(listOf(episodeClick.action to episodeClick.data))
                            }

                            else -> viewModel.handleAction(episodeClick)
                        }
                    },
                    { downloadClickEvent ->
                        DownloadButtonSetup.handleDownloadClick(downloadClickEvent)
                    }

                )

            observeNullable(viewModel.selectedSorting) {
                resultSortButton.setText(it)
            }

            observe(viewModel.sortSelections) { sort ->
                resultBinding?.resultSortButton?.setOnClickListener { view ->
                    view?.context?.let { ctx ->
                        val names = sort
                            .mapNotNull { (text, r) ->
                                r to (text.asStringNull(ctx) ?: return@mapNotNull null)
                            }

                        activity?.showDialog(
                            names.map { it.second },
                            viewModel.selectedSortingIndex.value ?: -1,
                            ctx.getString(R.string.sort_by),
                            false,
                            {}) { itemId ->
                            viewModel.setSort(names[itemId].first)
                        }
                    }
                }
            }

            resultScroll.setOnScrollChangeListener(NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                val dy = scrollY - oldScrollY
                if (dy > 0) wantMore()
                CardClips.setPageVisible(
                    resultPosterBackground, scrollY < resultPosterBackground.height
                )
                if (!isFullScreenPlayer && player.getIsPlaying()) {
                    if (scrollY > (resultBinding?.fragmentTrailer?.playerBackground?.height
                            ?: scrollY)
                    ) {
                        player.handleEvent(CSPlayerEvent.Pause)
                    }
                }
            })
        }

        binding.apply {
            resultOverlappingPanels.setStartPanelLockState(OverlappingPanelsLayout.LockState.CLOSE)
            resultOverlappingPanels.setEndPanelLockState(
                if (PlusSettings.classicRecommendations) OverlappingPanelsLayout.LockState.UNLOCKED
                else OverlappingPanelsLayout.LockState.CLOSE
            )
            resultBack.setOnClickListener {
                activity?.popCurrentPage()
            }

            activity?.attachBackPressedCallback(this@ResultFragmentPhone.toString()) {
                if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                    runDefault()
                } else resultOverlappingPanels.closePanels()
            }

            resultMiniSync.setOnClickListener {
                if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                    resultOverlappingPanels.openStartPanel()
                } else resultOverlappingPanels.closePanels()
            }

            /*
            resultMiniSync.setRecycledViewPool(ImageAdapter.sharedPool)
            resultMiniSync.adapter = ImageAdapter(
                nextFocusDown = R.id.result_sync_set_score,
                clickCallback = { action ->
                    if (action == IMAGE_CLICK || action == IMAGE_LONG_CLICK) {
                        if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                            resultOverlappingPanels.openStartPanel()
                        } else resultOverlappingPanels.closePanels()
                    }
                })
            */
            mediaRouteButton.apply {
                if (!PlusSettings.castEnabled) {
                    isGone = true
                    return@apply
                }
                val chromecastSupport = api?.hasChromecastSupport == true
                alpha = if (chromecastSupport) 1f else 0.3f
                if (!chromecastSupport) {
                    setOnClickListener {
                        showToast(
                            R.string.no_chromecast_support_toast,
                            Toast.LENGTH_LONG
                        )
                    }
                }
                activity?.let { act ->
                    if (act.isCastApiAvailable()) {
                        try {
                            CastButtonFactory.setUpMediaRouteButton(act, this)
                            CastContext.getSharedInstance(act.applicationContext) {
                                it.run()
                            }.addOnCompleteListener {
                                isGone = !it.isSuccessful
                            }
                            // this shit leaks for some reason
                            //castContext.addCastStateListener { state ->
                            //    media_route_button?.isGone = state == CastState.NO_DEVICES_AVAILABLE
                            //}
                        } catch (e: Exception) {
                            logError(e)
                        }
                    }
                }
            }
        }

        playerBinding?.apply {
            playerOpenSource.setOnClickListener {
                currentTrailers.getOrNull(currentTrailerIndex)?.let { (_, ogTrailerLink) ->
                    context?.openBrowser(ogTrailerLink)
                }
            }
        }

        recommendationBinding?.apply {
            resultRecommendationsList.apply {
                // New cards would fade in, and those next to them would blink
                itemAnimator = null
                if (PlusSettings.classicRecommendations) {
                    spanCount = 3
                    adapter = ClassicRecommendationsAdapter(requireActivity()) { callback ->
                        SearchHelper.handleSearchClickCallback(callback, PlusSettings.PlayOnTapPlace.RECOMMENDATIONS)
                    }
                } else {
                    spanCount = PlusSettings.relatedColumns
                    setRecycledViewPool(SearchAdapter.sharedPool)
                    adapter =
                        SearchAdapter(
                            this,
                        ) { callback ->
                            SearchHelper.handleSearchClickCallback(callback, PlusSettings.PlayOnTapPlace.RECOMMENDATIONS)
                        }
                }
            }
        }


        /*
        result_bookmark_button?.setOnClickListener {
            it.popupMenuNoIcons(
                items = WatchType.values()
                    .map { watchType -> Pair(watchType.internalId, watchType.stringRes) },
                //.map { watchType -> Triple(watchType.internalId, watchType.iconRes, watchType.stringRes) },
            ) {
                viewModel.updateWatchStatus(WatchType.fromInternalId(this.itemId))
            }
        }*/

        observeNullable(viewModel.resumeWatching) { resume ->
            if (resume == null && isOnlyPreview) return@observeNullable
            resultBinding?.apply {
                if (resume == null) {
                    resultResumeParent.isVisible = false
                    resultPlayParent.isVisible = true
                    resultResumeProgressHolder.isVisible = false
                    return@observeNullable
                }
                resultResumeParent.isVisible = true
                resume.progress?.let { progress ->
                    resultNextSeriesButton.isVisible = false
                    resultResumeSeriesTitle.apply {
                        isVisible = !resume.isMovie
                        text =
                            if (resume.isMovie) null else context?.getNameFull(
                                resume.result.name,
                                resume.result.episode,
                                resume.result.season
                            )
                    }
                    if (resume.isMovie) {
                        resultPlayParent.isGone = true
                        resultResumeSeriesProgressText.isVisible = true
                        resultResumeSeriesProgressText.setText(progress.progressLeft)
                    }
                    resultResumeSeriesProgress.apply {
                        isVisible = true
                        this.max = progress.maxProgress
                        this.progress = progress.progress
                    }
                    resultResumeProgressHolder.isVisible = true
                } ?: run {
                    resultResumeProgressHolder.isVisible = false
                    if (!resume.isMovie) {
                        resultNextSeriesButton.isVisible = true
                        resultNextSeriesButton.text = context?.getNameFull(
                            resume.result.name,
                            resume.result.episode,
                            resume.result.season
                        )
                    }
                    resultResumeSeriesProgress.isVisible = false
                    resultResumeSeriesTitle.isVisible = false
                    resultResumeSeriesProgressText.isVisible = false
                }

                resultResumeSeriesButton.setOnClickListener {
                    resumeAction(storedData, resume)
                }
                resultNextSeriesButton.setOnClickListener {
                    resumeAction(storedData, resume)
                }
            }
        }

        observeNullable(viewModel.episodes) { episodes ->
            // The buttons are already there and there is nothing else to wait for
            if (isPreview && episodes is Resource.Loading) return@observeNullable
            resultBinding?.apply {
                // no failure?
                resultEpisodeLoading.isVisible = episodes is Resource.Loading
                resultEpisodes.isVisible = episodes is Resource.Success
                resultBatchDownloadButton.isVisible =
                    episodes is Resource.Success && episodes.value.isNotEmpty()

                if (episodes is Resource.Success) {
                    (resultEpisodes.adapter as? EpisodeAdapter)?.submitList(episodes.value)

                    // Show quality dialog with all sources
                    resultBatchDownloadButton.setOnLongClickListener {
                        ioSafe {
                            val defaultSources = QualityProfileDialog.getAllDefaultSources()
                            val activity = activity ?: return@ioSafe
                            activity.runOnUiThread {
                                QualityProfileDialog(
                                    activity,
                                    R.style.DialogFullscreenPlayer,
                                    defaultSources,
                                ).show()
                            }
                        }

                        true
                    }

                    resultBatchDownloadButton.setOnClickListener { view ->
                        val episodeStart =
                            episodes.value.firstOrNull()?.episode ?: return@setOnClickListener
                        val episodeEnd =
                            episodes.value.lastOrNull()?.episode ?: return@setOnClickListener

                        val episodeRange = if (episodeStart == episodeEnd) {
                            episodeStart.toString()
                        } else {
                            txt(
                                R.string.episodes_range,
                                episodeStart,
                                episodeEnd
                            ).asString(view.context)
                        }

                        val rangeMessage = txt(
                            R.string.download_episode_range,
                            episodeRange
                        ).asString(view.context)

                        AlertDialog.Builder(view.context, R.style.AlertDialogCustom)
                            .setTitle(R.string.download_all)
                            .setMessage(rangeMessage)
                            .setPositiveButton(R.string.yes) { _, _ ->
                                requirePathForActions(episodes.value.map { ACTION_DOWNLOAD_EPISODE to it })
                            }
                            .setNegativeButton(R.string.cancel) { _, _ -> }.show()
                    }
                }
            }
        }

        observeNullable(viewModel.movie) { data ->
            if (data !is Resource.Success && isOnlyPreview) return@observeNullable
            resultBinding?.apply {
                resultPlayMovie.isVisible = data is Resource.Success
                setDownloadButtonVisible(data is Resource.Success && viewModel.currentRepo?.api?.hasDownloadSupport == true)

                (data as? Resource.Success)?.value?.let { (text, ep) ->
                    resultPlayMovie.setText(text)
                    resultPlayMovie.setOnClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_CLICK_DEFAULT, ep)
                        )
                    }
                    resultPlayMovie.setOnLongClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_SHOW_OPTIONS, ep)
                        )
                        return@setOnLongClickListener true
                    }
                    resultResumeSeriesButton.setOnLongClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_SHOW_OPTIONS, ep)
                        )
                        return@setOnLongClickListener true
                    }

                    val status = VideoDownloadManager.downloadStatus[ep.id]
                    this@ResultFragmentPhone.binding?.downloadButton?.setStatus(status)
                    this@ResultFragmentPhone.binding?.downloadButton?.setDefaultClickListener(
                        DownloadObjects.DownloadEpisodeCached(
                            name = ep.name,
                            poster = ep.poster,
                            episode = 0,
                            season = null,
                            id = ep.id,
                            parentId = ep.id,
                            score = ep.score,
                            description = ep.description,
                            cacheTime = System.currentTimeMillis(),
                        ),
                        null
                    ) { click ->
                        context?.let { openBatteryOptimizationSettings(it) }

                        when (click.action) {
                            DOWNLOAD_ACTION_DOWNLOAD -> {
                                requirePathForActions(listOf(ACTION_DOWNLOAD_EPISODE to ep))
                            }

                            DOWNLOAD_ACTION_LONG_CLICK -> {
                                requirePathForActions(listOf(ACTION_DOWNLOAD_MIRROR to ep))
                            }

                            else -> DownloadButtonSetup.handleDownloadClick(click)
                        }
                    }
                    if (isPlayWanted) {
                        isPlayWanted = false
                        resultPlayMovie.performClick()
                    }
                }
            }
        }

        observe(viewModel.page) { data ->
            if (data == null) return@observe
            resultBinding?.apply {
                PanelsChildGestureRegionObserver.Provider.get().apply {
                    register(resultCastItems)
                }
                (data as? Resource.Success)?.value?.let { d ->
                    showTexts(d)
                    resultTitle.setTitle(d.title)
                    resultMetaSite.text =
                        siteTitle(d.apiName.asStringNull(root.context) ?: storedData.apiName)
                    resultPoster.loadImage(d.posterImage, headers = d.posterHeaders) {
                        compactCover(resultPoster)
                        error {
                            getImageFromDrawable(
                                context ?: return@error null,
                                R.drawable.default_cover
                            )
                        }
                    }
                    // The small one of the card stays until the big one is there
                    val shown = resultPosterBackground.drawable?.asImage()
                    val still = stillOf(d.url) ?: stillOf(storedData.url)
                    val shortsFrame = retainedShortsSeed?.frame?.takeUnless { it.isRecycled }
                    if (shortsFrame != null) {
                        if (resultPosterBackground.drawable == null) {
                            resultPosterBackground.setImageBitmap(shortsFrame)
                        }
                        resultPosterBackground.alpha = 1f
                        resultPosterBackground.isVisible = true
                        loadShortsPosterWithoutClearing(
                            resultPosterBackground,
                            d.posterBackgroundImage?.takeIf { it.isNotBlank() } ?: getStoredPoster(),
                            d.posterHeaders,
                            shortsFrame,
                        )
                    }
                    else if (still != null) resultPosterBackground.setImageBitmap(still)
                    else resultPosterBackground.loadImage(
                        d.posterBackgroundImage,
                        headers = d.posterHeaders
                    ) {
                        compactCover(resultPosterBackground, Squeezed.transformationFor(d.posterBackgroundImage))
                        placeholder(shown)
                        crossfade(shown == null)
                        error {
                            shown ?: getImageFromDrawable(
                                context ?: return@error null,
                                R.drawable.default_cover
                            )
                        }
                    }

                    // Nothing but the clip itself shows that it stopped
                    resultPosterBackground.setOnClickListener {
                        CardClips.touchPage(resultPosterBackground)
                    }
                    resultPosterBackground.removeCallbacks(clipRunnable)
                    resultPosterBackground.postDelayed(clipRunnable, CLIP_DELAY_MS)

                    bindLogo(
                        url = d.logoUrl,
                        headers = d.posterHeaders,
                        titleView = resultTitle,
                        logoView = backgroundPosterWatermarkBadge
                    )

                    var isExpanded = false
                    resultDescription.apply {
                        setTextHtml(d.plotText)
                        // The tags take its place
                        isGone = !PlusSettings.descriptions || d.plotText == null || d.plotText == txt(R.string.normal_no_plot)
                        setOnClickListener {
                            isExpanded = !isExpanded
                            maxLines = if (isExpanded) {
                                Integer.MAX_VALUE
                            } else 10
                        }
                    }

                    resultComingSoon.isVisible = d.comingSoon
                    resultDataHolder.isGone = d.comingSoon

                    val prefs =
                        androidx.preference.PreferenceManager.getDefaultSharedPreferences(root.context)
                    val showCast = prefs.getBoolean(
                        root.context.getString(R.string.show_cast_in_details_key),
                        true
                    )

                    resultCastItems.isGone = !showCast || d.actors.isNullOrEmpty()
                    (resultCastItems.adapter as? ActorAdaptor)?.submitList(if (showCast) d.actors else emptyList())

                    if (d.contentRatingText == null) {
                        // If there is no rating to display, we don't want an empty gap
                        resultMetaContentRating.width = 0
                    }

                    if (syncModel.addSyncs(d.syncData)) {
                        syncModel.updateMetaAndUser()
                        syncModel.updateSynced()
                    } else {
                        syncModel.addFromUrl(d.url)
                    }

                    binding.apply {
                        setUrl(d.url)
                        resultBookmarkFab.isVisible = true
                    }
                }

                (data as? Resource.Failure)?.let { data ->
                    @SuppressLint("SetTextI18n")
                    resultErrorText.text = storedData.url.plus("\n") + data.errorString
                }

                binding.resultBookmarkFab.isVisible = data is Resource.Success ||
                        isPreview && data !is Resource.Failure
                // The card is already there while the page loads
                resultFinishLoading.isVisible = data !is Resource.Failure
                if (data is Resource.Failure) resultWait.isVisible = false

                resultLoadingError.isVisible = data is Resource.Failure
                syncTopDownloadButton()
                resultErrorText.isVisible = data is Resource.Failure
                resultReloadConnectionOpenInBrowser.isVisible = data is Resource.Failure

                resultTitle.setOnLongClickListener {
                    clipboardHelper(
                        com.lagradost.cloudstream3.utils.txt(R.string.title),
                        resultTitle.text
                    )
                    true
                }
            }
        }

        observe(viewModel.isComplete) { complete ->
            showDetails()
            if (complete && binding.root.alpha == 0f && !viewModel.isPlayedAtOnce && !isOnlyForPlayer) {
                binding.root.alpha = 1f
            }
        }
        if (isOnlyForPlayer) {
            observe(viewModel.directPlayFailed) { failed ->
                if (failed) restoreDirectPlayCard()
            }
            observe(viewModel.page) { data ->
                if (data is Resource.Failure && isOnlyForPlayer &&
                    !viewModel.hasLaunchedPlayerForOnlyMode
                ) restoreDirectPlayCard()
            }
        }
        observe(viewModel.isRelatedReady) { showDetails() }
        observeNullable(viewModel.bestQuality) { showDetails() }
        observe(viewModel.isQualityReady) { showDetails() }

        observeNullable(viewModel.episodesCountText) { count ->
            resultBinding?.resultEpisodesText.setText(count)
        }

        observeNullable(viewModel.selectPopup) { popup ->
            if (popup == null) {
                popupDialog?.dismissSafe(activity)
                popupDialog = null
                return@observeNullable
            }
            popupDialog?.dismissSafe(activity)

            popupDialog = null
            activity?.let { act ->
                val options = popup.getOptions(act)
                val title = popup.getTitle(act)
                com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                    act,
                    title,
                    options,
                    -1,
                    null
                ) { picked ->
                    popup.callback(picked)
                }
            }
        }

        observe(viewModel.trailers) { trailers ->
            setTrailers(trailers.flatMap { it.mirros }) // I don't care about subtitles yet!
        }

        observe(syncModel.synced) { list ->
            syncBinding?.resultSyncNames?.text =
                list.filter { it.isSynced && it.hasAccount }.joinToString { it.name }

            val newList = list.filter { it.isSynced && it.hasAccount }

            binding.resultMiniSync.isVisible = newList.isNotEmpty()
        }


        var currentSyncProgress = 0
        fun setSyncMaxEpisodes(totalEpisodes: Int?) {
            syncBinding?.resultSyncEpisodes?.max = (totalEpisodes ?: 0) * 1000

            safe {
                val ctx = syncBinding?.resultSyncEpisodes?.context
                syncBinding?.resultSyncMaxEpisodes?.text =
                    totalEpisodes?.let { episodes ->
                        ctx?.getString(R.string.sync_total_episodes_some)?.format(episodes)
                    } ?: run {
                        ctx?.getString(R.string.sync_total_episodes_none)
                    }
            }
        }
        observe(syncModel.metadata) { meta ->
            when (meta) {
                is Resource.Success -> {
                    val d = meta.value
                    syncBinding?.resultSyncEpisodes?.progress = currentSyncProgress * 1000
                    setSyncMaxEpisodes(d.totalEpisodes)

                    viewModel.setMeta(d, syncModel.getSyncs())
                }

                is Resource.Loading -> {
                    syncBinding?.resultSyncMaxEpisodes?.text =
                        syncBinding?.resultSyncMaxEpisodes?.context?.getString(R.string.sync_total_episodes_none)
                }

                else -> {}
            }
        }


        observe(syncModel.userData) { status ->
            var closed = false
            syncBinding?.apply {
                when (status) {
                    is Resource.Failure -> {
                    if (binding.root.alpha == 0f && !isOnlyForPlayer) binding.root.alpha = 1f
                        resultSyncLoadingShimmer.stopShimmer()
                        resultSyncLoadingShimmer.isVisible = false
                        resultSyncHolder.isVisible = false
                        closed = true
                    }

                    is Resource.Loading -> {
                        resultSyncLoadingShimmer.startShimmer()
                        resultSyncLoadingShimmer.isVisible = true
                        resultSyncHolder.isVisible = false
                    }

                    is Resource.Success -> {
                        resultSyncLoadingShimmer.stopShimmer()
                        resultSyncLoadingShimmer.isVisible = false
                        resultSyncHolder.isVisible = true

                        val d = status.value
                        val desiredScore = d.score?.toFloat(1) ?: 0.0f
                        val totalSteps = (resultSyncRating.valueTo / resultSyncRating.stepSize)
                        val desiredStep = (totalSteps * desiredScore).roundToInt()
                        resultSyncRating.value = desiredStep * resultSyncRating.stepSize

                        resultSyncCheck.setItemChecked(d.status.internalId + 1, true)
                        val watchedEpisodes = d.watchedEpisodes ?: 0
                        currentSyncProgress = watchedEpisodes

                        d.maxEpisodes?.let {
                            // don't directly call it because we don't want to override metadata observe
                            setSyncMaxEpisodes(it)
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            resultSyncEpisodes.setProgress(watchedEpisodes * 1000, true)
                        } else {
                            resultSyncEpisodes.progress = watchedEpisodes * 1000
                        }
                        resultSyncCurrentEpisodes.text =
                            Editable.Factory.getInstance()?.newEditable(watchedEpisodes.toString())
                        safe { // format might fail
                            val text = d.score?.toFloat(10)?.roundToInt()?.let {
                                context?.getString(R.string.sync_score_format)?.format(it)
                            } ?: "?"
                            resultSyncScoreText.text = text
                        }
                    }

                    null -> {
                        closed = false
                    }
                }
            }
            binding.resultOverlappingPanels.setStartPanelLockState(if (closed) OverlappingPanelsLayout.LockState.CLOSE else OverlappingPanelsLayout.LockState.UNLOCKED)
        }
        observe(viewModel.recommendations) { recommendations ->
            if (recommendations?.firstOrNull()?.url != firstRecommendation) {
                firstRecommendation = recommendations?.firstOrNull()?.url
                shownRecommendations = 0
                areFirstRecommendationsRendered = false
            }
            setRecommendations(recommendations, null)
        }
        observe(HiddenVideos.version) {
            setRecommendations(viewModel.recommendations.value ?: return@observe, null)
        }
        context?.let { ctx ->
            val arrayAdapter = ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)
            /*
            -1 -> None
            0 -> Watching
            1 -> Completed
            2 -> OnHold
            3 -> Dropped
            4 -> PlanToWatch
            5 -> ReWatching
            */
            val items = listOf(
                R.string.none,
                R.string.type_watching,
                R.string.type_completed,
                R.string.type_on_hold,
                R.string.type_dropped,
                R.string.type_plan_to_watch,
                R.string.type_re_watching
            ).map { ctx.getString(it) }
            arrayAdapter.addAll(items)
            syncBinding?.apply {
                resultSyncCheck.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                resultSyncCheck.adapter = arrayAdapter
                resultSyncCheck.post { setListViewHeightBasedOnItems(resultSyncCheck) }

                resultSyncCheck.setOnItemClickListener { _, _, which, _ ->
                    syncModel.setStatus(which - 1)
                }

                resultSyncRating.addOnChangeListener { it, value, fromUser ->
                    if (fromUser) syncModel.setScore(Score.from(value, it.valueTo.roundToInt()))
                }

                resultSyncAddEpisode.setOnClickListener {
                    syncModel.setEpisodesDelta(1)
                }

                resultSyncSubEpisode.setOnClickListener {
                    syncModel.setEpisodesDelta(-1)
                }

                resultSyncCurrentEpisodes.doOnTextChanged { text, _, before, count ->
                    if (count == before) return@doOnTextChanged
                    text?.toString()?.toIntOrNull()?.let { ep ->
                        syncModel.setEpisodes(ep)
                    }
                }
            }
        }

        syncBinding?.resultSyncSetScore?.setOnClickListener {
            syncModel.publishUserData()
        }

        observeNullable(viewModel.favoriteStatus) { isFavorite ->
            this.binding?.resultHeart?.apply {
                // Otherwise the button next to it would move
                isInvisible = isFavorite == null
                setImageResource(
                    if (isFavorite == true) R.drawable.ic_baseline_favorite_24
                    else R.drawable.ic_baseline_favorite_border_24
                )
                setOnClickListener { viewModel.toggleFavoriteStatus(it.context) }
            }
        }

        observe(viewModel.watchStatus) { watchType ->
            binding.resultBookmarkFab.apply {
                val isSaved = watchType != WatchType.NONE
                contentDescription = getString(watchType.stringRes)
                setImageResource(
                    if (isSaved) R.drawable.ic_baseline_favorite_24
                    else R.drawable.ic_baseline_bookmark_border_24
                )
                imageTintList = ColorStateList.valueOf(
                    context.colorFromAttribute(if (isSaved) R.attr.colorPrimary else R.attr.white)
                )

                setOnLongClickListener { fab ->
                    if (!PlusSettings.classicRecommendations) return@setOnLongClickListener false
                    fab.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    refreshClassicRecommendations()
                    true
                }

                setOnClickListener { fab ->
                    val activity = activity ?: return@setOnClickListener
                    CardMenu.showLists(
                        activity, TouchPoint.of(fab), watchType, viewModel.openCard()
                    ) { status ->
                        viewModel.updateWatchStatus(status, context)
                        // Nobody wants to look at it any longer
                        if (status == WatchType.HIDDEN) activity.popCurrentPage()
                    }
                }
            }
        }


        observeNullable(viewModel.loadedLinks) { load ->
            if (load == null) {
                loadingDialog?.dismissSafe(activity)
                loadingDialog = null
                return@observeNullable
            }
            if (loadingDialog?.isShowing != true) {
                loadingDialog?.dismissSafe(activity)
                loadingDialog = null
            }
            loadingDialog = loadingDialog ?: context?.let { ctx ->
                val builder = BottomSheetDialog(ctx)
                builder.setContentView(R.layout.bottom_loading)
                builder.setOnDismissListener {
                    loadingDialog = null
                    viewModel.cancelLinks()
                }
                builder.setCanceledOnTouchOutside(true)
                builder.show()
                builder
            }
            loadingDialog?.findViewById<MaterialButton>(R.id.overlay_loading_skip_button)?.apply {
                if (load.linksLoaded <= 0) {
                    isInvisible = true
                } else {
                    setOnClickListener {
                        viewModel.skipLoading()
                    }
                    isVisible = true
                    @SuppressLint("SetTextI18n")
                    text = "${context.getString(R.string.skip_loading)} (${load.linksLoaded})"
                }
            }
        }

        observeNullable(viewModel.selectedSeason) { text ->
            resultBinding?.apply {
                resultSeasonButton.setText(text)

                selectSeason =
                    text?.asStringNull(resultSeasonButton.context)
                // If the season button is visible the result season button will be next focus down
                if (resultSeasonButton.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultSeasonButton)
                }
            }
        }

        observeNullable(viewModel.selectedDubStatus) { status ->
            resultBinding?.apply {
                resultDubSelect.setText(status)

                if (resultDubSelect.isVisible && !resultSeasonButton.isVisible && !resultEpisodeSelect.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultDubSelect)
                }
            }
        }
        observeNullable(viewModel.selectedRange) { range ->
            resultBinding?.apply {
                resultEpisodeSelect.setText(range)

                selectEpisodeRange = range?.asStringNull(resultEpisodeSelect.context)
                // If Season button is invisible then the bookmark button next focus is episode select
                if (resultEpisodeSelect.isVisible && !resultSeasonButton.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultEpisodeSelect)
                }
            }
        }

//        val preferDub = context?.getApiDubstatusSettings()?.all { it == DubStatus.Dubbed } == true

        observe(viewModel.dubSubSelections) { range ->
            resultBinding?.resultDubSelect?.setOnClickListener { view ->
                view?.context?.let { ctx ->
                    view.popupMenuNoIconsAndNoStringRes(
                        range
                            .mapNotNull { (text, status) ->
                                Pair(
                                    status.ordinal,
                                    text?.asStringNull(ctx) ?: return@mapNotNull null
                                )
                            }) {
                        viewModel.changeDubStatus(DubStatus.entries[itemId])
                    }
                }
            }
        }

        observe(viewModel.rangeSelections) { range ->
            resultBinding?.resultEpisodeSelect?.setOnClickListener { view ->
                view?.context?.let { ctx ->
                    val names = range
                        .mapNotNull { (text, r) ->
                            r to (text?.asStringNull(ctx) ?: return@mapNotNull null)
                        }

                    activity?.showDialog(
                        names.map { it.second },
                        names.indexOfFirst { it.second == selectEpisodeRange },
                        ctx.getString(R.string.episodes),
                        false,
                        {}) { itemId ->
                        viewModel.changeRange(names[itemId].first)
                    }
                }
            }
        }

        observe(viewModel.seasonSelections) { seasonList ->
            resultBinding?.resultSeasonButton?.setOnClickListener { view ->

                view?.context?.let { ctx ->
                    val names = seasonList
                        .mapNotNull { (text, r) ->
                            r to (text?.asStringNull(ctx) ?: return@mapNotNull null)
                        }

                    activity?.showDialog(
                        names.map { it.second },
                        names.indexOfFirst { it.second == selectSeason },
                        ctx.getString(R.string.season),
                        false,
                        {}) { itemId ->
                        viewModel.changeSeason(names[itemId].first)
                    }


                    //view.popupMenuNoIconsAndNoStringRes(names.mapIndexed { index, (_, name) ->
                    //    index to name
                    //}) {
                    //    viewModel.changeSeason(names[itemId].first)
                    //}
                }
            }
        }
    }

    private fun resumeAction(
        storedData: ResultFragment.StoredData,
        resume: ResumeWatchingStatus
    ) {
        viewModel.handleAction(
            EpisodeClickEvent(
                storedData.playerAction, //?: ACTION_PLAY_EPISODE_IN_PLAYER,
                resume.result
            )
        )
    }

    override fun onPause() {
        playerHostView?.releaseKeyEventListener()
        resultBinding?.resultPosterBackground?.let {
            it.removeCallbacks(clipRunnable)
            CardClips.leavePage(it)
            // Stays until the page is gone, or its picture would change while it fades
            if (!isRemoving) CardClips.stopPage(it)
        }
        // The next page may already have its own
        if (TouchPoint.onSwipeUp === onSwipeUp) TouchPoint.onSwipeUp = null
        super.onPause()
        PanelsChildGestureRegionObserver.Provider.get()
            .addGestureRegionsUpdateListener(gestureRegionsListener)
    }

    /** How many are on the page, more come while scrolling */
    /** Which slice of 12 the classic pane shows, advanced by long-pressing the bookmark button */
    private var classicPage = 0
    private var classicShuffle = 0
    private var classicWaitingForMore = false

    private var shownRecommendations = 0
    private var firstRecommendation: String? = null
    private var allRecommendations: List<SearchResponse> = emptyList()

    private var recommendationJob: Job? = null

    private var submittedRecommendations: List<SearchResponse> = emptyList()
    private var areFirstRecommendationsRendered = false
    private var lastRecommendationScrollY = 0
    private var lastRecommendationBatchAt = 0L

    private fun applyRecommendationColumns() {
        val list = recommendationBinding?.resultRecommendationsList ?: return
        val columns = if (PlusSettings.classicRecommendations) 3 else PlusSettings.relatedColumns
        if (list.spanCount == columns) return
        list.spanCount = columns
        // Only an already open page has to resize its existing cards
        list.adapter?.let { adapter ->
            if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
    }

    /** Learn the actual space above the recommendations before the first frame */
    private fun measureRecommendations(list: com.lagradost.cloudstream3.ui.AutofitRecyclerView) {
        val observer = list.viewTreeObserver
        var listener: android.view.ViewTreeObserver.OnPreDrawListener? = null
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                val current = listener ?: return
                listener = null
                if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnPreDrawListener(current)
                if (observer.isAlive) observer.removeOnPreDrawListener(current)
                v.removeOnAttachStateChangeListener(this)
            }
        }
        listener = android.view.ViewTreeObserver.OnPreDrawListener {
            val scroll = resultBinding?.resultScroll
            val rec = recommendationBinding?.root
            if (recommendationBinding?.resultRecommendationsList !== list) {
                detach.onViewDetachedFromWindow(list)
                return@OnPreDrawListener true
            }
            if (scroll == null || rec == null || list.childCount == 0 || list.width <= 0)
                return@OnPreDrawListener true
            detach.onViewDetachedFromWindow(list)
            if (!PlusSettings.firstRelatedAuto || isFullScreenPlayer || scroll.scrollY != 0)
                return@OnPreDrawListener true
            val above = AutoRecommendations.offsetAbove(list, scroll)
                ?: return@OnPreDrawListener true
            val adapter = list.adapter as? SearchAdapter ?: return@OnPreDrawListener true
            AutoRecommendations.remember(above, scroll, list, adapter.isHorizontal)
            val tile = AutoRecommendations.tileHeight(list)
            val count = AutoRecommendations.visible(
                scroll.height.toFloat(), above.toFloat(), tile.toFloat(),
                PlusSettings.relatedColumns
            )
            PlusSettings.publishRelatedCount()
            if (count > submittedRecommendations.size &&
                allRecommendations.size > submittedRecommendations.size
            ) {
                shownRecommendations = maxOf(
                    shownRecommendations, count.coerceAtMost(MoreRecommendations.LIMIT)
                )
                // Show the already loaded tiles before drawing this page
                list.post {
                    if (recommendationBinding?.resultRecommendationsList === list)
                        submitRecommendations()
                }
            }
            true
        }
        observer.addOnPreDrawListener(listener)
        list.addOnAttachStateChangeListener(detach)
    }

    /** Shows the next 12 classic recommendations, or asks for more when there are only 12 */
    private fun refreshClassicRecommendations() {
        if (allRecommendations.size > CLASSIC_PAGE) {
            classicPage++
        } else {
            classicShuffle++
            classicWaitingForMore = true
            viewModel.loadMoreRecommendations()
        }
        submitRecommendations()
        recommendationBinding?.resultRecommendationsList?.let { list ->
            list.alpha = 0.35f
            list.animate().alpha(1f).setDuration(220L).start()
        }
    }

    /** They come together with their covers */
    private fun submitRecommendations() {
        val list = recommendationBinding?.resultRecommendationsList ?: return
        val classicAdapter = list.adapter as? ClassicRecommendationsAdapter
        if (classicAdapter != null) {
            applyRecommendationColumns()
            val pool = allRecommendations
            val cards = if (pool.size <= CLASSIC_PAGE) {
                if (classicShuffle == 0) pool else pool.shuffled(kotlin.random.Random(classicShuffle))
            } else {
                val start = (classicPage * CLASSIC_PAGE) % pool.size
                (pool.drop(start) + pool.take(start)).take(CLASSIC_PAGE)
            }
            submittedRecommendations = cards
            classicAdapter.submitList(cards)
            recommendationBinding?.root?.isGone = cards.isEmpty()
            if (cards.isNotEmpty() && !isRelatedShown) {
                isRelatedShown = true
                showDetails()
            }
            if (cards.isNotEmpty() && !areFirstRecommendationsRendered) {
                areFirstRecommendationsRendered = true
            }
            return
        }
        val adapter = list.adapter as? SearchAdapter ?: return
        applyRecommendationColumns()
        if (!areFirstRecommendationsRendered && PlusSettings.firstRelatedAuto) {
            resultBinding?.resultScroll?.let { scroll ->
                val rec = recommendationBinding?.root
                if (rec != null && !isFullScreenPlayer) {
                    val res = list.resources
                    val above = AutoRecommendations.above(
                        list, rec, scroll, res.displayMetrics.density,
                        res.configuration.fontScale.coerceAtLeast(1f)
                    )
                    // Use the header of this page if it has already been laid out
                    if (above != null && list.width > 0)
                        AutoRecommendations.remember(above, scroll, list, adapter.isHorizontal)
                }
            }
        }
        val initial = if (PlusSettings.classicRecommendations) 12 else PlusSettings.firstRelated
        shownRecommendations = maxOf(shownRecommendations, initial)
        if (areFirstRecommendationsRendered && initial > 0)
            shownRecommendations = maxOf(shownRecommendations, initial + RECOMMENDATIONS_AFTER_OPEN)
        shownRecommendations = minOf(shownRecommendations, MoreRecommendations.LIMIT)
        val previous = submittedRecommendations.associateBy { it.apiName + "|" + it.url }
        // Cards that are already there stay as they are
        val cards = allRecommendations.take(shownRecommendations).map { card ->
            val old = previous[card.apiName + "|" + card.url]
            if (old != null && old.posterUrl == card.posterUrl && old.name == card.name) old else card
        }
        val added = cards.filter { (it.apiName + "|" + it.url) !in previous }
        val width = list.measuredWidth.takeIf { it > 0 }
            ?: (list.resources.displayMetrics.widthPixels - 16.toPx)
        val size = adapter.coverSizeIn(width)
        recommendationJob?.cancel()
        recommendationJob = null

        val render = {
            if (recommendationBinding?.resultRecommendationsList === list && list.adapter === adapter) {
                applyRecommendationColumns()
                submittedRecommendations = cards
                adapter.submitList(cards)
                recommendationBinding?.root?.isGone = cards.isEmpty()
                if (cards.isNotEmpty() && !isRelatedShown) {
                    isRelatedShown = true
                    showDetails()
                }
                if (cards.isNotEmpty() && !areFirstRecommendationsRendered) {
                    areFirstRecommendationsRendered = true
                    if (PlusSettings.firstRelatedAuto) measureRecommendations(list)
                    // Right after opening, six more are shown without another user action
                    list.post {
                        if (recommendationBinding?.resultRecommendationsList === list &&
                            PlusSettings.firstRelated > 0 &&
                            shownRecommendations < PlusSettings.firstRelated + RECOMMENDATIONS_AFTER_OPEN
                        ) {
                            shownRecommendations = minOf(
                                PlusSettings.firstRelated + RECOMMENDATIONS_AFTER_OPEN,
                                MoreRecommendations.LIMIT
                            )
                            if (allRecommendations.size > submittedRecommendations.size)
                                submitRecommendations()
                        }
                    }
                }
            }
        }

        val missing = added.mapNotNull { Covers.of(it, size) }
            .filter { !Covers.isReady(list.context, it) }
        // The page itself has already waited a moment, its first related videos appear with it
        if (missing.isEmpty() || submittedRecommendations.isEmpty() || adapter.immutableCurrentList.isEmpty()) {
            for (cover in missing) Covers.prepare(list.context, cover)
            render()
        } else {
            recommendationJob = viewLifecycleOwner.lifecycleScope.launch {
                Covers.prepareAll(list.context, missing, 300L)
                recommendationJob = null
                render()
            }
        }
    }


    /** The page was scrolled down, or somebody has tried to */
    private var isMoreWanted = false

    private val onSwipeUp = { wantMore() }

    private fun wantMore() {
        val scroll = resultBinding?.resultScroll ?: return
        if (PlusSettings.firstRelated == 0) return
        val content = scroll.getChildAt(0) ?: return
        val y = scroll.scrollY
        val now = android.os.SystemClock.uptimeMillis()
        val first = !isMoreWanted
        isMoreWanted = true
        if (submittedRecommendations.size >= MoreRecommendations.LIMIT) return
        if (shownRecommendations >= MoreRecommendations.LIMIT &&
            allRecommendations.size >= MoreRecommendations.LIMIT
        ) return

        val left = content.height - scroll.height - y
        val screen = scroll.height.coerceAtLeast(1)
        // The first movement starts the next batch, the following ones begin after more scrolling
        if (!first) {
            val moved = y - lastRecommendationScrollY
            val isAtEnd = left <= screen / 6
            if (moved < screen / 2 &&
                !(isAtEnd && now - lastRecommendationBatchAt >= 700L)
            ) return
        }

        lastRecommendationScrollY = y
        lastRecommendationBatchAt = now
        val before = minOf(shownRecommendations, allRecommendations.size)
        val baseCount = maxOf(
            before,
            minOf(
                PlusSettings.firstRelated + RECOMMENDATIONS_AFTER_OPEN,
                maxOf(before, shownRecommendations)
            )
        )
        // Do not skip over a batch that is still loading
        val target = if (!first && shownRecommendations > allRecommendations.size)
            shownRecommendations
        else minOf(MoreRecommendations.LIMIT, baseCount + RECOMMENDATIONS_SCROLL)
        shownRecommendations = minOf(target, MoreRecommendations.LIMIT)

        if (allRecommendations.size < shownRecommendations)
            viewModel.loadMoreRecommendations()
        if (allRecommendations.size > before) submitRecommendations()
    }



    /** The video without sound instead of its picture, until the page is left */
    private val clipRunnable = Runnable {
        val binding = resultBinding ?: return@Runnable
        if (!PlusSettings.pageClips || isFromShorts || !isResumed || !binding.resultSmallscreenHolder.isVisible ||
            isFullScreenPlayer
        ) return@Runnable
        // Nothing else while the page itself loads
        if (!viewModel.hasLoaded() || !isPageComplete()) return@Runnable
        val card = viewModel.openCard() ?: return@Runnable
        CardClips.playPage(binding.resultPosterBackground, card)
    }

    private fun setRecommendations(rec: List<SearchResponse>?, validApiName: String?) {
        val isInvalid = rec.isNullOrEmpty()
        val matchAgainst = validApiName ?: rec?.firstOrNull()?.apiName

        recommendationBinding?.apply {
            if (isInvalid) root.isGone = true
            // In the same frame as the page itself
            rec?.let { list ->
                val shown = HiddenVideos.filter(list.filter { it.apiName == matchAgainst })
                (resultRecommendationsList.adapter as? SearchAdapter)?.apply {
                    // These sites have wide thumbnails instead of posters
                    isHorizontal = shown.isNotEmpty() && shown.all { it.type == TvType.NSFW }
                    applyRecommendationColumns()
                }
                allRecommendations = shown
                if (classicWaitingForMore && shown.size > CLASSIC_PAGE) {
                    classicWaitingForMore = false
                    classicPage = 1
                }
                submitRecommendations()
            }
        }


        binding?.apply {
            rec?.map { it.apiName }?.distinct()?.let { apiNames ->
                // very dirty selection
                recommendationBinding?.resultRecommendationsFilterButton?.apply {
                    isVisible = apiNames.size > 1
                    text = matchAgainst?.let { siteTitle(it) }
                    setOnClickListener { anchorView ->
                        activity?.let { act ->
                            com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                                act,
                                getString(R.string.home_change_provider_img_des),
                                apiNames.map { siteTitle(it) },
                                apiNames.indexOf(matchAgainst),
                                anchorView
                            ) {
                                setRecommendations(rec, apiNames[it])
                            }
                        }
                    }
                }
            } ?: run {
                recommendationBinding?.resultRecommendationsFilterButton?.isVisible = false
            }
        }
    }
}


/** Classic CloudStream 1-to-1 right-pane recommendations grid:
 *  3 columns of tall 2:3 vertical portrait posters, rounded corners, centerCrop,
 *  subtle bottom dark gradient + clean 1-line overlaid title (no 3-dot collision, no flicker). */
private const val CLASSIC_PAGE = 12

private class ClassicRecommendationsAdapter(
    private val activity: android.app.Activity,
    private val onClick: (com.lagradost.cloudstream3.ui.search.SearchClickCallback) -> Unit
) : androidx.recyclerview.widget.RecyclerView.Adapter<ClassicRecommendationsAdapter.VH>() {

    private var items: List<SearchResponse> = emptyList()

    fun submitList(list: List<SearchResponse>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(
        val root: android.widget.FrameLayout,
        val poster: android.widget.ImageView,
        val title: android.widget.TextView
    ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(root)

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val density = activity.resources.displayMetrics.density
        val gap = (3 * density).toInt()
        val radius = 8f * density
        val totalWidth = (parent.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels)
        val colWidth = ((totalWidth - gap * 8) / 3).coerceAtLeast((80 * density).toInt())
        val naturalHeight = (colWidth * 1.48f).toInt()
        // 4 rows of 3 have to fit the pane, so nothing is cut off and nothing scrolls
        val viewport = parent.height - parent.paddingTop - parent.paddingBottom
        val cardHeight = if (viewport > 0)
            minOf(naturalHeight, (viewport / 4 - gap * 2).coerceAtLeast((60 * density).toInt()))
        else naturalHeight

        val root = android.widget.FrameLayout(activity).apply {
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, cardHeight
            ).apply { setMargins(gap, gap, gap, gap) }
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = radius
                setColor(0xFF1A1A1E.toInt())
            }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
        }

        val poster = android.widget.ImageView(activity).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(poster)

        val scrim = View(activity).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000, 0xCC000000.toInt())
            )
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (58 * density).toInt(), android.view.Gravity.BOTTOM
            )
        }
        root.addView(scrim)

        val title = android.widget.TextView(activity).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 11.5f
            maxLines = 2
            setLineSpacing(0f, 0.95f)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((6 * density).toInt(), 0, (6 * density).toInt(), (5 * density).toInt())
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM
            )
        }
        root.addView(title)

        return VH(root, poster, title)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.title.text = item.name
        // The pane may not have been measured when the card was created
        (holder.root.parent as? ViewGroup)?.let { parent ->
            val viewport = parent.height - parent.paddingTop - parent.paddingBottom
            if (viewport > 0) {
                val density = activity.resources.displayMetrics.density
                val gap = (3 * density).toInt()
                val totalWidth = parent.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
                val colWidth = ((totalWidth - gap * 8) / 3).coerceAtLeast((80 * density).toInt())
                val wanted = minOf(
                    (colWidth * 1.48f).toInt(),
                    (viewport / 4 - gap * 2).coerceAtLeast((60 * density).toInt())
                )
                val lp = holder.root.layoutParams
                if (lp != null && lp.height != wanted) {
                    lp.height = wanted
                    holder.root.layoutParams = lp
                }
            }
        }
        val url = item.posterUrl
        if (holder.poster.tag != url) {
            holder.poster.tag = url
            val cached = url?.let { com.lagradost.cloudstream3.utils.Covers.inAnySize(activity, it) }
            if (cached != null) {
                holder.poster.setImageDrawable(cached)
            } else {
                holder.poster.loadImage(url) { crossfade(false) }
            }
        }
        holder.root.setOnClickListener {
            onClick(com.lagradost.cloudstream3.ui.search.SearchClickCallback(com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_LOAD, holder.root, position, item))
        }
        holder.root.setOnLongClickListener {
            onClick(com.lagradost.cloudstream3.ui.search.SearchClickCallback(com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_SHOW_METADATA, holder.root, position, item))
            true
        }
    }
}
