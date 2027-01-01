package com.lagradost.cloudstream3.ui.player

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import android.content.Context
import android.content.DialogInterface
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AlphaAnimation
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.blue
import androidx.core.graphics.green
import androidx.core.graphics.red
import androidx.core.view.children
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.CommonActivity.keyEventListener
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentPlayerBinding
import com.lagradost.cloudstream3.databinding.PlayerCustomLayoutBinding
import com.lagradost.cloudstream3.databinding.SpeedDialogBinding
import com.lagradost.cloudstream3.databinding.SubtitleOffsetBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.player.GeneratorPlayer.Companion.subsProvidersIsActive
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.isUsingMobileData
import com.lagradost.cloudstream3.utils.AppContextUtils.shouldShowPlayerMetadata
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideSystemUI
import com.lagradost.cloudstream3.utils.UIHelper.showSystemUI
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.txt
import kotlin.math.roundToInt

private const val SUBTITLE_DELAY_BUNDLE_KEY = "subtitle_delay"

// All the UI Logic for the player
@OptIn(UnstableApi::class)
open class FullScreenPlayer : AbstractPlayerFragment<FragmentPlayerBinding>(
    BindingCreator.Bind(FragmentPlayerBinding::bind)
) {
    override fun pickLayout(): Int = R.layout.fragment_player
    protected open var lockRotation = true
    protected var playerBinding: PlayerCustomLayoutBinding? = null

    // state of player UI
    protected var isShowing = isLayout(PHONE)
    protected var isLocked = false
        set(value) {
            field = value && !isLayout(PHONE)
        }
    private var playerQualityPopup: PlayerQualityPopup? = null
    protected var timestampShowState = false
    private var metadataVisibilityToken = 0
    protected var hasEpisodes = false
        private set

    /**
     * Default profile 1
     * Decides how links should be sorted based on a priority system.
     * This will be set in runtime based on settings.
     **/
    protected var currentQualityProfile = 1

    protected var androidTVInterfaceOffSeekTime = 10000L
    protected var androidTVInterfaceOnSeekTime = 30000L
    protected var playBackSpeedEnabled = false
    protected var playerResizeEnabled = false
    protected var playerRotateEnabled = false
    protected var rotatedManually = false
    private var hideControlsNames = false
    protected var subtitleDelay
        set(value) = try {
            player.setSubtitleOffset(value)
        } catch (e: Exception) {
            logError(e)
        }
        get() = try {
            player.getSubtitleOffset()
        } catch (e: Exception) {
            logError(e)
            0L
        }

    private var isShowingEpisodeOverlay: Boolean = false
    private var previousPlayStatus: Boolean = false

    override fun fixLayout(view: View) = Unit

    /**
     * Wet code but this can not be made into a function as it is a setter.
     *
     * The reason for this setter is to fix a bug with the titlecard popup, as we want it to autohide
     * when pressing back.
     *
     * Note that we move the call to autoHide after field assignment with prevField to avoid inf recursion. */
    protected var selectSourceDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var selectTrackDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var selectSpeedDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var selectSubtitlesDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var selectCompressorDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var playBackCompressorEnabled = false

    /** Checks if any top level dialog is open and showing */
    fun isDialogOpen() =
        selectSourceDialog?.isShowing == true
                || selectTrackDialog?.isShowing == true
                || selectSpeedDialog?.isShowing == true
                || selectSubtitlesDialog?.isShowing == true
                || selectCompressorDialog?.isShowing == true
                || isShowingEpisodeOverlay

    private fun scheduleMetadataVisibility() {
        val metadataScrim = playerBinding?.playerMetadataScrim ?: return
        val ctx = metadataScrim.context ?: return

        if (!ctx.shouldShowPlayerMetadata()) {
            metadataScrim.isVisible = false
            metadataVisibilityToken++
            return
        }

        if (isLayout(PHONE)) {
            metadataScrim.isVisible = false
            metadataVisibilityToken++
            return
        }

        val isPaused = currentPlayerStatus == CSPlayerLoading.IsPaused
        val token = ++metadataVisibilityToken

        if (isPaused) {
            metadataScrim.postDelayed({
                /** Make sure the user has not interacted with anything */
                if (token != metadataVisibilityToken) return@postDelayed
                /** If already visible, then do not rerun the animation */
                if (metadataScrim.isVisible) return@postDelayed
                /** Failsafe, as this should only be shown when paused */
                if (currentPlayerStatus != CSPlayerLoading.IsPaused) return@postDelayed
                /** We do not want to show the logo in the background when the user is within another screen */
                if (isDialogOpen()) return@postDelayed

                metadataScrim.alpha = 0f
                metadataScrim.isVisible = true
                metadataScrim.animate()
                    .alpha(1f)
                    .setDuration(500L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
                hidePlayerUI()
            }, 8000L)
        } else {
            if (metadataScrim.isVisible) {
                metadataScrim.animate()
                    .alpha(0f)
                    .setDuration(300L)
                    .setInterpolator(AccelerateDecelerateInterpolator())
                    .withEndAction {
                        metadataScrim.alpha = 0f      // force final state
                        metadataScrim.isVisible = false
                    }
                    .start()
            }
        }
    }

    override fun onDestroyView() {
        stopPhoneProgressTicker()
        playerQualityPopup?.dismiss()
        playerQualityPopup = null
        playerHostView?.releaseOverlayLayoutListener()
        phoneOverlayPreDrawListener?.let { listener ->
            playerBinding?.root?.viewTreeObserver?.let { observer ->
                if (observer.isAlive) observer.removeOnPreDrawListener(listener)
            }
        }
        phoneOverlayPreDrawListener = null
        phoneOverlayViews = null
        phoneOverlayViewsBinding = null
        playerBinding = null
        super.onDestroyView()
    }

    protected open fun getPhoneQualityEntries(): List<PlayerQualityEntry> = emptyList()

    protected open fun getPhoneQualityEmptyText(): String = getString(R.string.loading)

    protected var seededDurationMs: Long = 0L
    protected var phoneScrubbing = false
    private var heldScrubPositionMs: Long? = null
    private var heldScrubUntilMs = 0L
    private var phoneProgressTickerRunning = false
    private val phoneProgressTicker: Runnable = object : Runnable {
        override fun run() {
            if (!phoneProgressTickerRunning || !isLayout(PHONE)) return
            val root = playerBinding?.root ?: return
            val pos = player.getPosition()
            val dur = player.getDuration()
            if (!holdsPhoneScrubTime(pos) && pos != null && pos >= 0L) {
                updatePhoneScrubber(pos, dur ?: seededDurationMs)
            }
            root.postDelayed(this, 250L)
        }
    }

    private fun startPhoneProgressTicker() {
        if (!isLayout(PHONE)) return
        val root = playerBinding?.root ?: return
        root.removeCallbacks(phoneProgressTicker)
        phoneProgressTickerRunning = true
        root.post(phoneProgressTicker)
    }

    private fun stopPhoneProgressTicker() {
        phoneProgressTickerRunning = false
        playerBinding?.root?.removeCallbacks(phoneProgressTicker)
    }

    private var phoneTitleRequested = false

    protected fun setPhoneTitleRequested(requested: Boolean) {
        phoneTitleRequested = requested
        updatePhoneTitleVisibility()
    }

    private fun updatePhoneTitleVisibility(orientation: Int = resources.configuration.orientation) {
        if (!isLayout(PHONE)) return
        val title = playerBinding?.phoneTiktokTitle ?: return
        val visible = phoneTitleRequested && orientation != Configuration.ORIENTATION_LANDSCAPE
        if (title.isVisible != visible) title.isVisible = visible
    }

    internal fun applyPhoneSystemUiForOrientation() {
        updatePhoneTitleVisibility()
        val act = activity ?: return
        val keepNavBar = isLayout(PHONE) &&
            resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        if (keepNavBar) act.showSystemUI() else act.hideSystemUI()
    }

    private fun isActivityBottomNavVisible(): Boolean {
        val navView = activity?.findViewById<View>(R.id.nav_view) ?: return false
        return navView.visibility == View.VISIBLE
    }

    private fun applyPhonePortraitNavBarInset() {
        val overlay = playerBinding?.phoneTiktokOverlay ?: return
        if (!isLayout(PHONE)) return
        val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val isBottomNavVisible = isActivityBottomNavVisible()
        val mainAct = activity as? com.lagradost.cloudstream3.MainActivity
        val navH = mainAct?.navBarHeight() ?: 0
        val sysBottom = androidx.core.view.ViewCompat.getRootWindowInsets(overlay)
            ?.getInsetsIgnoringVisibility(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )?.bottom ?: 0
        val bottomInset = computePhoneOverlayBottomInset(
            isPortrait = isPortrait,
            isBottomNavVisible = isBottomNavVisible,
            navBarHeightPx = navH,
            systemNavBottomPx = sysBottom,
        )
        if (overlay.paddingBottom != bottomInset) {
            overlay.setPadding(overlay.paddingLeft, overlay.paddingTop, overlay.paddingRight, bottomInset)
        }
        (playerBinding?.phoneTiktokBarHolder?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            val botM = if (!isPortrait || isBottomNavVisible) 0 else sysBottom
            if (lp.bottomMargin != botM) {
                lp.bottomMargin = botM
                playerBinding?.phoneTiktokBarHolder?.layoutParams = lp
            }
        }
    }
    private var phoneLastSeekMs = 0L
    private var phoneAskedForMs = -1L
    private var phoneSeekTargetMs = 0L
    private val phoneScrubSettle = Runnable {
        if (phoneScrubbing) followPhoneScrub(phoneSeekTargetMs)
    }

    private var phonePlayerMuted = false

    protected open fun phoneWatchType(): com.lagradost.cloudstream3.ui.WatchType =
        com.lagradost.cloudstream3.ui.WatchType.NONE

    protected open fun isPhoneTikTokLiked(): Boolean = false

    protected open fun openPhoneBookmarkMenu(anchor: View) {}

    protected fun refreshPhoneFavoriteButton() {
        val button = playerBinding?.phoneBtnLike ?: return
        val state = PhoneBookmarkIcon.resolve(phoneWatchType(), isPhoneTikTokLiked())
        button.setImageResource(state.drawableRes)
        val tintColor = when (state.tintStyle) {
            PhoneBookmarkIcon.TintStyle.FAVORITE -> PhoneBookmarkIcon.FAVORITE_TINT
            PhoneBookmarkIcon.TintStyle.SAVED -> button.context.colorFromAttribute(R.attr.colorPrimary)
            PhoneBookmarkIcon.TintStyle.NONE -> android.graphics.Color.WHITE
        }
        button.imageTintList = android.content.res.ColorStateList.valueOf(tintColor)
    }

    private fun refreshPhoneSoundButton() {
        val button = playerBinding?.phoneBtnSound ?: return
        button.setImageResource(
            if (phonePlayerMuted) R.drawable.ic_baseline_volume_off_24
            else R.drawable.ic_baseline_volume_up_24
        )
    }

    private fun applyPhoneMute() {
        val exo = (player as? CS3IPlayer)
        if (exo != null) {
            val mutedNow = exo.isPlayerMuted()
            if (mutedNow != phonePlayerMuted) {
                player.handleEvent(CSPlayerEvent.ToggleMute)
            }
        }
        refreshPhoneSoundButton()
    }

    protected fun reapplyPhoneMuteIfNeeded() {
        if (phonePlayerMuted) applyPhoneMute()
    }

    private fun togglePhoneMute() {
        phonePlayerMuted = !phonePlayerMuted
        applyPhoneMute()
    }

    private fun setupPhoneQualityControls() {
        playerBinding?.apply {
            if (!isLayout(PHONE)) {
                playerQualityGear.visibility = View.GONE
                phoneTiktokOverlay.visibility = View.GONE
                return@apply
            }
            isLocked = false
            // Hide legacy top & bottom bars on phone; TikTok-style overlay replaces them cleanly
            playerTopHolder.visibility = View.GONE
            bottomPlayerBar.visibility = View.GONE
            playerQualityGear.visibility = View.GONE
            playerGoBackHolder.visibility = View.GONE
            playerTimeText.visibility = View.GONE
            listOf<View>(playerLock, playerSourcesBtt).forEach { removed ->
                removed.visibility = View.GONE
                (removed.parent as? ViewGroup)?.removeView(removed)
            }

            // Show all TikTok-style controls simultaneously on frame 0
            showPhoneTikTokOverlay()

            phoneTiktokTopBack.setOnClickListener { closePlayer() }
            phoneBtnBack.setOnClickListener { closePlayer() }
            phoneBtnQuality.setOnClickListener { togglePhoneQualityPopup(it) }
            phoneBtnLike.setOnClickListener { openPhoneBookmarkMenu(it) }
            phoneBtnSound.setOnClickListener { togglePhoneMute() }
            phoneBtnRotate.setOnClickListener { toggleRotate() }
            refreshPhoneFavoriteButton()
            refreshPhoneSoundButton()

            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(playerHolder) { _, insets ->
                val bars = insets.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.statusBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                )
                val nav = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
                val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                (phoneTiktokTopBack.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    // Keep the back arrow and title below the status bar in portrait AND landscape
                    val topM = bars.top + 6.toPx
                    val startM = (if (isLand) maxOf(bars.left, 6.toPx) else 6.toPx)
                    if (lp.topMargin != topM || lp.marginStart != startM) {
                        lp.topMargin = topM
                        lp.marginStart = startM
                        phoneTiktokTopBack.layoutParams = lp
                    }
                }
                (phoneTiktokBarHolder.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    // When bottom nav_view is visible in portrait, nav_host_fragment already ends
                    // right above nav_view (just like TikTok/Shorts), so bottomMargin must be 0.
                    val botM = if (isLand || isActivityBottomNavVisible()) 0 else nav.bottom
                    if (lp.bottomMargin != botM) {
                        lp.bottomMargin = botM
                        phoneTiktokBarHolder.layoutParams = lp
                    }
                }
                insets
            }

            setupPhoneTikTokScrubber()
            updatePhoneScrubber(0L, seededDurationMs)

            // Use insets already known by the window so the first frame is positioned correctly.
            val initialInsets = androidx.core.view.ViewCompat.getRootWindowInsets(root)
                ?: androidx.core.view.ViewCompat.getRootWindowInsets(activity?.window?.decorView ?: root)
            val initialTop = initialInsets?.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.statusBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )?.top ?: with(com.lagradost.cloudstream3.utils.UIHelper) { root.context.getStatusBarHeight() }
            (phoneTiktokTopBack.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.topMargin = initialTop + 6.toPx
                phoneTiktokTopBack.layoutParams = lp
            }

            // Before drawing any frame, restore all controls if another callback hid or faded one.
            val overlayBinding = this
            phoneOverlayPreDrawListener?.let { old ->
                if (playerHolder.viewTreeObserver.isAlive)
                    playerHolder.viewTreeObserver.removeOnPreDrawListener(old)
            }
            val listener = android.view.ViewTreeObserver.OnPreDrawListener {
                if (playerBinding === overlayBinding) showPhoneTikTokOverlay()
                true
            }
            phoneOverlayPreDrawListener = listener
            playerHolder.viewTreeObserver.addOnPreDrawListener(listener)
        }
    }

    private var phoneOverlayPreDrawListener: android.view.ViewTreeObserver.OnPreDrawListener? = null
    private var phoneOverlayViews: List<View>? = null
    private var phoneOverlayViewsBinding: PlayerCustomLayoutBinding? = null

    private fun keepPhoneOverlayViewVisible(v: View) {
        if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
        if (v.alpha != 1f) {
            v.animate().cancel()
            v.alpha = 1f
        }
        if (v.animation != null) v.clearAnimation()
    }

    /** All phone controls appear together on the first frame and stay opaque. */
    protected fun showPhoneTikTokOverlay() {
        if (!isLayout(PHONE) || isClosing || pendingPortraitExit) return
        val b = playerBinding ?: return
        var views = phoneOverlayViews
        if (views == null || phoneOverlayViewsBinding !== b) {
            val videoView: View? = binding?.playerView
            views = listOf<View>(
                b.root,
                b.phoneTiktokOverlay, b.phoneTiktokTopBack, b.phoneTiktokButtons,
                b.phoneTiktokBarHolder, b.phoneTiktokBar, b.phoneTiktokProgress,
                b.phoneTiktokPassed, b.phoneTiktokLength, b.phoneTiktokSeek
            ) + listOfNotNull(videoView)
            phoneOverlayViews = views
            phoneOverlayViewsBinding = b
            b.root.layoutTransition = null
            b.phoneTiktokOverlay.layoutTransition = null
        }
        for (v in views) keepPhoneOverlayViewVisible(v)
        if (!com.lagradost.cloudstream3.CommonActivity.isInPIPMode)
            keepPhoneOverlayViewVisible(b.piphide)
        b.root.layoutTransition = null
        b.phoneTiktokOverlay.layoutTransition = null
        // The title text itself is filled in synchronously from the opened card.
        updatePhoneTitleVisibility()
        if (b.phoneTiktokTitle.alpha != 1f) {
            b.phoneTiktokTitle.animate().cancel()
            b.phoneTiktokTitle.alpha = 1f
        }
        applyPhonePortraitNavBarInset()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun PlayerCustomLayoutBinding.setupPhoneTikTokScrubber() {
        val slop = android.view.ViewConfiguration.get(root.context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var target = 0L
        var duration = 0L

        phoneTiktokSeek.setOnTouchListener { view, event ->
            val currentDuration = (player.getDuration()?.takeIf { it > 0L } ?: seededDurationMs)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    duration = currentDuration
                    target = player.getPosition()?.coerceAtLeast(0L) ?: 0L
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (duration <= 0L || view.width <= 0) return@setOnTouchListener true
                    if (!phoneScrubbing) {
                        val dx = kotlin.math.abs(event.x - downX)
                        val dy = kotlin.math.abs(event.y - downY)
                        if (dx < slop && dy < slop) return@setOnTouchListener true
                        beginPhoneScrub()
                    }
                    val maxPos = (duration - 500L).coerceAtLeast(0L)
                    target = ((event.x / view.width.toFloat()) * duration).toLong().coerceIn(0L, maxPos)
                    renderPhoneScrubber(target, duration)
                    followPhoneScrub(target)
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (phoneScrubbing) {
                        endPhoneScrub(target)
                    } else if (duration > 0L && view.width > 0) {
                        val maxPos = (duration - 500L).coerceAtLeast(0L)
                        val place = ((event.x / view.width.toFloat()) * duration).toLong().coerceIn(0L, maxPos)
                        renderPhoneScrubber(place, duration)
                        endPhoneScrub(place)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (phoneScrubbing) endPhoneScrub(target)
                    true
                }

                else -> false
            }
        }
    }

    private fun holdsPhoneScrubTime(playerPositionMs: Long?): Boolean =
        UnifiedScrubEngine.holdsDisplayedTime(
            scrubbing = phoneScrubbing,
            heldPositionMs = heldScrubPositionMs,
            playerPositionMs = playerPositionMs,
            nowMs = android.os.SystemClock.uptimeMillis(),
            holdUntilMs = heldScrubUntilMs,
        )

    private fun beginPhoneScrub() {
        phoneScrubbing = true
        heldScrubPositionMs = null
        phoneAskedForMs = -1L
        // Keep the bottom progress bar permanently slim like Shorts (never thicken on scrub),
        // and use the exact same zero-overhead scrub start as TikTok.
        player.beginPhoneScrub()
    }

    private fun followPhoneScrub(position: Long) {
        phoneSeekTargetMs = position
        playerBinding?.root?.removeCallbacks(phoneScrubSettle)
        if (position == phoneAskedForMs) return
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = now - phoneLastSeekMs
        // Long videos (> 3 min) are asked less often while dragging, so the server is not flooded
        val intervalMs = UnifiedScrubEngine.dragThrottleMs(player.getDuration() ?: seededDurationMs)
        if (phoneAskedForMs >= 0L && elapsed < intervalMs) {
            playerBinding?.root?.postDelayed(phoneScrubSettle, intervalMs - elapsed)
            return
        }
        phoneLastSeekMs = now
        phoneAskedForMs = position
        player.scrubSeekTo(position)
    }

    private fun endPhoneScrub(position: Long) {
        val wasScrubbing = phoneScrubbing
        val lastPreview = phoneAskedForMs
        phoneScrubbing = false
        phoneAskedForMs = -1L
        playerBinding?.root?.removeCallbacks(phoneScrubSettle)
        val renderedBeforeExit = player.getPosition() ?: -1L
        val exactPos = UnifiedScrubEngine.resolveExactReleasePosition(
            afterPreview = wasScrubbing && lastPreview >= 0L,
            renderedPositionMs = renderedBeforeExit,
            fingerPositionMs = position,
            durationMs = (player.getDuration() ?: seededDurationMs).coerceAtLeast(0L)
        )
        // The player itself keeps a rendered preview; otherwise it needs the finger's final position.
        player.finishPhoneScrub(
            time = if (wasScrubbing) position.coerceAtLeast(0L) else exactPos,
            lastScrubTime = if (wasScrubbing) lastPreview else -1L,
            resumePlayback = true,
        )
        val dur = (player.getDuration() ?: seededDurationMs).coerceAtLeast(0L)
        if (wasScrubbing && dur > 0L) {
            // Keep the exact released frame's time on screen until playback ticks forward
            heldScrubPositionMs = exactPos.coerceAtLeast(0L)
            heldScrubUntilMs = android.os.SystemClock.uptimeMillis() + UnifiedScrubEngine.SETTLE_MS
            renderPhoneScrubber(heldScrubPositionMs!!, dur)
        } else {
            heldScrubPositionMs = null
        }
        startPhoneProgressTicker()
    }

    protected fun updatePhoneScrubber(position: Long, duration: Long) {
        if (!isLayout(PHONE) || holdsPhoneScrubTime(position)) return
        heldScrubPositionMs = null
        val effectiveDuration = if (duration > 0L) {
            seededDurationMs = duration
            duration
        } else seededDurationMs
        renderPhoneScrubber(position, effectiveDuration)
    }

    private fun renderPhoneScrubber(position: Long, duration: Long) {
        val binding = playerBinding ?: return
        val (passedText, totalText, fraction) = formatSafeScrubberTimes(position, duration)
        if (binding.phoneTiktokPassed.text.toString() != passedText) {
            binding.phoneTiktokPassed.text = passedText
        }
        if (binding.phoneTiktokLength.text.toString() != totalText) {
            binding.phoneTiktokLength.text = totalText
        }
        binding.phoneTiktokProgress.scaleX = fraction
    }

    override fun playerPositionChanged(position: Long, duration: Long) {
        updatePhoneScrubber(position, duration)
    }

    private fun togglePhoneQualityPopup(anchor: View) {
        val existing = playerQualityPopup
        if (existing != null && existing.isShowing) {
            existing.dismiss()
            playerQualityPopup = null
            return
        }
        val act = activity ?: return
        var created: PlayerQualityPopup? = null
        created = PlayerQualityPopup(
            activity = act,
            anchor = anchor,
            provide = { getPhoneQualityEntries() },
            emptyText = { getPhoneQualityEmptyText() },
            onClosed = {
                if (playerQualityPopup === created) playerQualityPopup = null
            }
        )
        playerQualityPopup = created
        created.show()
    }

    open fun showMirrorsDialogue() {
        onPlayerInteraction()
        throw NotImplementedError()
    }

    open fun showTracksDialogue() {
        onPlayerInteraction()
        throw NotImplementedError()
    }

    open fun openOnlineSubPicker(
        context: Context,
        loadResponse: LoadResponse?,
        dismissCallback: (() -> Unit)
    ) {
        onPlayerInteraction()
        throw NotImplementedError()
    }

    open fun showEpisodesOverlay() {
        onPlayerInteraction()
        throw NotImplementedError()
    }

    open fun isThereEpisodes(): Boolean {
        return false
    }

    override fun exitedPipMode() {
        animateLayoutChanges()
    }

    private fun animateLayoutChangesForSubtitles() =
        // Post here as bottomPlayerBar is gone the first frame => bottomPlayerBar.height = 0
        playerBinding?.bottomPlayerBar?.post {
            val sView = subView ?: return@post
            val sStyle = CustomDecoder.style
            val binding = playerBinding ?: return@post

            val move = if (isShowing) minOf(
                // We do not want to drag down subtitles if the subtitle elevation is large
                -sStyle.elevation.toPx,
                // The lib uses Invisible instead of Gone for no reason
                binding.previewFrameLayout.height - binding.bottomPlayerBar.height
            ) else -sStyle.elevation.toPx

            sView.animateY(move.toFloat())
        }

    private fun View.animateY(value: Float) {
        ObjectAnimator.ofFloat(this, "translationY", value).apply {
            duration = 200
            start()
        }
    }

    private fun View.animateX(value: Float) {
        ObjectAnimator.ofFloat(this, "translationX", value).apply {
            duration = 200
            start()
        }
    }

    protected fun animateLayoutChanges() {

        playerBinding?.apply {

            if (isLayout(PHONE) && !isLocked) {
                isShowing = true
                exoProgress.isEnabled = true
                updateUIVisibility()
                showPhoneTikTokOverlay()
                playerTopHolder.clearAnimation()
                playerTopHolder.alpha = 1f
                bottomPlayerBar.clearAnimation()
                bottomPlayerBar.alpha = 1f
                bottomPlayerBar.translationY = 0f
                playerOpenSource.clearAnimation()
                playerOpenSource.alpha = 1f
                playerOpenSource.translationY = 0f
                downloadBothHeader.clearAnimation()
                downloadBothHeader.alpha = 1f
                playerVideoTitleHolder.translationY = 0f
                playerGoBackHolder.translationY = 0f
                playerEpisodesButton.translationX = 0f
                animateLayoutChangesForSubtitles()
                return
            }

            if (isLayout(PHONE)) { // isEnabled also disables the onKeyDown
                exoProgress.isEnabled = isShowing // Prevent accidental clicks/drags
            }

            if (isShowing) {
                updateUIVisibility()
            } else {
                toggleEpisodesOverlay(false)
                playerHolder.postDelayed({ updateUIVisibility() }, 200)
            }

            val titleMove = if (isShowing) 0f else -50.toPx.toFloat()

            listOfNotNull(
                playerVideoTitleHolder,
                playerVideoTitleRez,
                playerVideoInfo,
                playerGoBackHolder,
                playerVideoClock,
            ).forEach {
                it.animateY(titleMove)
            }

            playerMetadataScrim.animateY(1f)

            val playerBarMove = if (isShowing) 0f else 50.toPx.toFloat()
            bottomPlayerBar.animateY(playerBarMove)

            if (isLayout(PHONE)) {
                playerEpisodesButton.animateX(if (isShowing) 0f else 50.toPx.toFloat())
            }

            val fadeTo = if (isShowing) 1f else 0f
            val fadeAnimation = AlphaAnimation(1f - fadeTo, fadeTo)

            fadeAnimation.duration = 100
            fadeAnimation.fillAfter = true

            animateLayoutChangesForSubtitles()

            val playerSourceMove = if (isShowing) 0f else -50.toPx.toFloat()

            playerOpenSource.animateY(playerSourceMove)

            if (!isLocked) {
                playerHostView?.gestureHelper?.animateCenterControls(fadeTo)
                shadowOverlay.isVisible = true
                shadowOverlay.startAnimation(fadeAnimation)
                downloadBothHeader.startAnimation(fadeAnimation)
            }

            bottomPlayerBar.startAnimation(fadeAnimation)
            playerOpenSource.startAnimation(fadeAnimation)
            playerTopHolder.startAnimation(fadeAnimation)
        }
    }

    override fun subtitlesChanged() {
        val tracks = player.getVideoTracks()
        val isBuiltinSubtitles = tracks.currentTextTracks.all { track ->
            track.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES
        }
        // Subtitle offset is not possible on built-in media3 tracks
        playerBinding?.playerSubtitleOffsetBtt?.isGone =
            isBuiltinSubtitles || tracks.currentTextTracks.isEmpty()
    }

    private fun restoreOrientationWithSensor(activity: Activity) {
        val currentOrientation = activity.resources.configuration.orientation
        val orientation = when (currentOrientation) {
            Configuration.ORIENTATION_LANDSCAPE ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

            Configuration.ORIENTATION_PORTRAIT ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT

            else -> playerHostView?.dynamicOrientation() ?: return
        }
        activity.requestedOrientation = orientation
    }

    private fun toggleOrientationWithSensor(activity: Activity) {
        val currentOrientation = activity.resources.configuration.orientation
        val orientation: Int = when (currentOrientation) {
            Configuration.ORIENTATION_LANDSCAPE ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT

            Configuration.ORIENTATION_PORTRAIT ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

            else -> playerHostView?.dynamicOrientation() ?: return
        }
        activity.requestedOrientation = orientation
    }

    private fun lockOrientation(activity: Activity) {
        val display = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
            @Suppress("DEPRECATION")
            (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        else activity.display!!
        val rotation = display.rotation
        val currentOrientation = activity.resources.configuration.orientation
        val orientation: Int
        when (currentOrientation) {
            Configuration.ORIENTATION_LANDSCAPE ->
                orientation =
                    if (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_90)
                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else
                        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE

            Configuration.ORIENTATION_PORTRAIT ->
                orientation =
                    if (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_270)
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    else
                        ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT

            else -> orientation = playerHostView?.dynamicOrientation() ?: return
        }
        activity.requestedOrientation = orientation
    }

    /** Until then the phone stays as it is, turning it twice is worse */
    private var isShapeKnown = false
    private var enteredFromPortrait = false
    private var isClosing = false
    private var pendingPortraitExit = false
    private var portraitExitFallback: Runnable? = null
    private var portraitLayoutListener: View.OnLayoutChangeListener? = null

    private fun finishPortraitExit() {
        if (!pendingPortraitExit) return
        pendingPortraitExit = false
        val act = activity ?: return
        val decor = act.window?.decorView
        portraitExitFallback?.let { decor?.removeCallbacks(it) }
        portraitExitFallback = null
        portraitLayoutListener?.let { decor?.removeOnLayoutChangeListener(it) }
        portraitLayoutListener = null
        playerHostView?.exitFullscreen()
        act.popCurrentPage("FullScreenPlayer")
        decor?.postDelayed({
            if (!act.isFinishing && !act.isDestroyed) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER
            }
        }, 250L)
    }

    protected fun closePlayer() {
        playerQualityPopup?.dismiss()
        com.lagradost.cloudstream3.ui.ScreenPicture.remove()
        if (isClosing) return
        isClosing = true
        player.handleEvent(CSPlayerEvent.Pause)
        val act = activity
        val isCurrentlyLandscape =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (act != null && isLayout(PHONE) && isCurrentlyLandscape) {
            // Cover with solid black and hide HUD/surface immediately so nothing squishes or flashes while rotating
            pendingPortraitExit = true
            view?.setBackgroundColor(Color.BLACK)
            playerBinding?.root?.visibility = View.INVISIBLE
            playerHostView?.visibility = View.INVISIBLE
            val decor = act.window?.decorView
            val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (pendingPortraitExit && v.height > v.width) {
                    v.post { finishPortraitExit() }
                }
            }
            portraitLayoutListener = listener
            decor?.addOnLayoutChangeListener(listener)
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            val fallback = Runnable { finishPortraitExit() }
            portraitExitFallback = fallback
            decor?.postDelayed(fallback, 450L)
        } else {
            act?.popCurrentPage("FullScreenPlayer")
        }
    }

    private fun updateOrientation(ignoreDynamicOrientation: Boolean = false) {
        if (pendingPortraitExit) return
        if (!isShapeKnown && !isLocked && isLayout(PHONE)) {
            if (enteredFromPortrait) {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            return
        }
        activity?.apply {
            if (playerHostView?.isVerticalOrientation == true && !rotatedManually && !isLocked && isLayout(PHONE)) {
                this.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                return@apply
            }
            // Experimental: horizontal videos stay portrait until the rotate button is used
            if (PlusSettings.openHorizontalVertically && !rotatedManually && !isLocked && isLayout(PHONE)) {
                this.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                return@apply
            }
            if (lockRotation) {
                if (isLocked) {
                    lockOrientation(this)
                } else {
                    if (ignoreDynamicOrientation || rotatedManually) {
                        // Restore when lock is disabled.
                        restoreOrientationWithSensor(this)
                    } else {
                        this.requestedOrientation =
                            playerHostView?.dynamicOrientation() ?: return@apply
                    }
                }
            }
        }
    }

    private fun setupKeyEventListener() {
        keyEventListener = { (event, hasNavigated) ->
            when {
                event == null -> false
                event.action == KeyEvent.ACTION_DOWN &&
                        (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) ->
                    playerHostView?.handleVolumeKey(event.keyCode) ?: false

                player.isActive() -> handleKeyEvent(event, hasNavigated)
                else -> false
            }
        }
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        // Turn the phone the right way before the player is drawn, so it never flips after opening
        val shape = PlusSettings.nextShape ?: return
        if (!isLayout(PHONE)) return
        val act = context as? Activity ?: return
        val portrait = shape || PlusSettings.openHorizontalVertically
        val wanted = if (portrait) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (act.requestedOrientation != wanted) act.requestedOrientation = wanted
    }

    override fun onResume() {
        showPhoneTikTokOverlay()
        if (com.lagradost.cloudstream3.ui.ScreenPicture.isShown) {
            com.lagradost.cloudstream3.ui.ScreenPicture.waitFor(4_000L, isAnimated = false) { false }
        }
        PlusSettings.nextShape?.let {
            playerHostView?.isVerticalOrientation = it
            isShapeKnown = true
            PlusSettings.nextShape = null
        }
        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            enteredFromPortrait = true
        }
        playerHostView?.enterFullscreen { updateOrientation() }
        setupKeyEventListener()
        playerHostView?.verifyVolume()
        activity?.attachBackPressedCallback("FullScreenPlayer") {
            if (isShowingEpisodeOverlay) {
                // isShowingEpisodeOverlay pauses, so this makes it easier to unpause
                if (isLayout(TV or EMULATOR)) {
                    playerPausePlay?.requestFocus()
                }
                toggleEpisodesOverlay(show = false)
                return@attachBackPressedCallback
            } else if (isShowing && isLayout(TV or EMULATOR)) {
                // netflix capture back and hide ~monke
                onClickChange()
            } else {
                closePlayer()
            }
        }
        playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()
        applyPhonePortraitNavBarInset()
        playerBinding?.phoneTiktokOverlay?.post { applyPhonePortraitNavBarInset() }
        startPhoneProgressTicker()
        super.onResume()
    }

    override fun onPause() {
        stopPhoneProgressTicker()
        super.onPause()
    }

    override fun onStop() {
        playerQualityPopup?.dismiss()
        activity?.detachBackPressedCallback("FullScreenPlayer")
        super.onStop()
    }

    override fun onDestroy() {
        if (!com.lagradost.cloudstream3.ui.ScreenPicture.isHoldingPlayer ||
            activity?.let {
                it.supportFragmentManager
                    .findFragmentById(R.id.nav_host_fragment)
                    ?.let { host -> (host as? androidx.navigation.fragment.NavHostFragment)?.navController?.currentDestination?.id }
            } != R.id.navigation_player
        ) {
            com.lagradost.cloudstream3.ui.ScreenPicture.remove()
        }
        playerHostView?.exitFullscreen()
        super.onDestroy()
    }

    private fun setPlayBackSpeed(speed: Float) {
        try {
            DataStoreHelper.playBackSpeed = speed
            playerBinding?.playerSpeedBtt?.text =
                getString(R.string.player_speed_text_format).format(speed)
                    .replace(".0x", "x")
        } catch (e: Exception) {
            // the format string was wrong
            logError(e)
        }

        player.setPlaybackSpeed(speed)
    }

    private fun skipOp() {
        player.seekTime(85000) // skip 85s
    }

    private fun showSubtitleOffsetDialog() {
        onPlayerInteraction()
        val ctx = context ?: return
        // Pause player because the subtitles cannot be continuously updated to follow playback.
        player.handleEvent(
            CSPlayerEvent.Pause,
            PlayerEventSource.UI
        )

        val binding = SubtitleOffsetBinding.inflate(LayoutInflater.from(ctx), null, false)

        // Use dialog as opposed to alertdialog to get fullscreen
        val dialog = Dialog(ctx, R.style.DialogFullscreenPlayer).apply {
            setContentView(binding.root)
        }
        this.selectSubtitlesDialog = dialog
        dialog.show()

        val isPortrait =
            ctx.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        fixSystemBarsPadding(binding.root, fixIme = isPortrait)

        var currentOffset = subtitleDelay
        binding.apply {
            var subtitleAdapter: SubtitleOffsetItemAdapter? = null

            subtitleOffsetInput.doOnTextChanged { text, _, _, _ ->
                text?.toString()?.toLongOrNull()?.let { time ->
                    currentOffset = time

                    // Scroll to the first active subtitle
                    val playerPosition = player.getPosition() ?: 0
                    val totalPosition = playerPosition + currentOffset
                    subtitleAdapter?.updateTime(totalPosition)

                    subtitleAdapter?.getLatestActiveItem(totalPosition)
                        ?.let { subtitlePos ->
                            subtitleOffsetRecyclerview.scrollToPosition(subtitlePos)
                        }

                    val str = when {
                        time > 0L -> {
                            txt(R.string.subtitle_offset_extra_hint_before_format, time)
                        }

                        time < 0L -> {
                            txt(R.string.subtitle_offset_extra_hint_later_format, -time)
                        }

                        else -> {
                            txt(R.string.subtitle_offset_extra_hint_none_format)
                        }
                    }
                    subtitleOffsetSubTitle.setText(str)
                }
            }
            subtitleOffsetInput.text =
                Editable.Factory.getInstance()?.newEditable(currentOffset.toString())

            val subtitles = player.getSubtitleCues().toMutableList()

            subtitleOffsetRecyclerview.isVisible = subtitles.isNotEmpty()
            noSubtitlesLoadedNotice.isVisible = subtitles.isEmpty()

            val initialSubtitlePosition = (player.getPosition() ?: 0) + currentOffset
            subtitleAdapter =
                SubtitleOffsetItemAdapter(initialSubtitlePosition) { subtitleCue ->
                    val playerPosition = player.getPosition() ?: 0
                    subtitleOffsetInput.text = Editable.Factory.getInstance()
                        ?.newEditable((subtitleCue.startTimeMs - playerPosition).toString())
                }.apply {
                    submitList(subtitles)
                }

            subtitleOffsetRecyclerview.adapter = subtitleAdapter
            // Prevent flashing changes when changing items
            (subtitleOffsetRecyclerview.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations =
                false

            val firstSubtitle = subtitleAdapter.getLatestActiveItem(initialSubtitlePosition)
            subtitleOffsetRecyclerview.scrollToPosition(firstSubtitle)

            val buttonChange = 100L
            val buttonChangeMore = 1000L

            fun changeBy(by: Long) {
                val current = (subtitleOffsetInput.text?.toString()?.toLongOrNull() ?: 0) + by
                subtitleOffsetInput.text =
                    Editable.Factory.getInstance()?.newEditable(current.toString())
            }

            subtitleOffsetAdd.setOnClickListener {
                changeBy(buttonChange)
            }
            subtitleOffsetAddMore.setOnClickListener {
                changeBy(buttonChangeMore)
            }
            subtitleOffsetSubtract.setOnClickListener {
                changeBy(-buttonChange)
            }
            subtitleOffsetSubtractMore.setOnClickListener {
                changeBy(-buttonChangeMore)
            }

            dialog.setOnDismissListener {
                selectSubtitlesDialog = null
                activity?.hideSystemUI()
            }
            applyBtt.setOnClickListener {
                selectSubtitlesDialog = null
                subtitleDelay = currentOffset
                dialog.dismissSafe(activity)
                player.seekTime(1L)
            }
            resetBtt.setOnClickListener {
                selectSubtitlesDialog = null
                subtitleDelay = 0
                dialog.dismissSafe(activity)
                player.seekTime(1L)
            }
            cancelBtt.setOnClickListener {
                selectSubtitlesDialog = null
                dialog.dismissSafe(activity)
            }
        }
    }

    @SuppressLint("SetTextI18n")
    fun updateSpeedDialogBinding(binding: SpeedDialogBinding) {
        val speed = player.getPlaybackSpeed()
        binding.speedText.text = "%.2fx".format(speed).replace(".0x", "x")
        // Android crashes if you don't round to an exact step size
        binding.speedBar.value =
            (speed.coerceIn(0.1f, 2.0f) / binding.speedBar.stepSize).roundToInt()
                .toFloat() * binding.speedBar.stepSize
    }

    private fun showSpeedDialog() {
        onPlayerInteraction()
        val act = activity ?: return
        val isPlaying = player.getIsPlaying()
        player.handleEvent(CSPlayerEvent.Pause, PlayerEventSource.UI)

        val binding: SpeedDialogBinding = SpeedDialogBinding.inflate(
            LayoutInflater.from(act)
        )

        updateSpeedDialogBinding(binding)
        for ((view, speed) in arrayOf(
            binding.speed25 to 0.25f,
            binding.speed100 to 1.0f,
            binding.speed125 to 1.25f,
            binding.speed150 to 1.5f,
            binding.speed200 to 2.0f,
        )) {
            view.setOnClickListener {
                setPlayBackSpeed(speed)
                updateSpeedDialogBinding(binding)
            }
        }

        binding.speedMinus.setOnClickListener {
            setPlayBackSpeed(maxOf((player.getPlaybackSpeed() - 0.1f), 0.1f))
            updateSpeedDialogBinding(binding)
        }

        binding.speedPlus.setOnClickListener {
            setPlayBackSpeed(minOf((player.getPlaybackSpeed() + 0.1f), 2.0f))
            updateSpeedDialogBinding(binding)
        }

        binding.speedBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                setPlayBackSpeed(value)
                updateSpeedDialogBinding(binding)
            }
        }

        val dismiss = DialogInterface.OnDismissListener {
            activity?.hideSystemUI()
            if (isPlaying) {
                player.handleEvent(CSPlayerEvent.Play, PlayerEventSource.UI)
            }
            selectSpeedDialog = null
        }

        // if (isLayout(PHONE)) {
        //    val builder =
        //        BottomSheetDialog(act, R.style.AlertDialogCustom)
        //    builder.setContentView(binding.root)
        //    builder.setOnDismissListener(dismiss)
        //    builder.show()
        //} else {
        val builder =
            AlertDialog.Builder(act, R.style.AlertDialogCustom)
                .setView(binding.root)
        builder.setOnDismissListener(dismiss)
        val dialog = builder.create()
        this.selectSpeedDialog = dialog
        dialog.show()
        //}
    }

    // getColorStateList(index) on a TypedArray built from a raw intArrayOf(...) can't be
    // statically verified by lint as a styleable resource index (it isn't tied to an
    // <declare-styleable>), so it always flags a false-positive ResourceType error here —
    // this is the standard, expected suppression for this obtainStyledAttributes pattern.
    @SuppressLint("ResourceType")
    private fun showCompressorDialog() {
        onPlayerInteraction()
        val act = activity ?: return
        val compressor = (player as? CS3IPlayer)?.compressor ?: return

        // Always restore — CS3IPlayer is recreated between videos
        restoreCompressorSettings()

        // Snapshot for Cancel revert
        data class Snap(val enabled: Boolean, val threshold: Float, val makeupGain: Float)
        val snap = Snap(compressor.enabled, compressor.threshold, compressor.makeupGain)

        val binding = com.lagradost.cloudstream3.databinding.CompressorDialogBinding
            .inflate(android.view.LayoutInflater.from(act))

        // ── Visual update helpers ──────────────────────────────────────────
        fun updateCurrentLabel() {
            binding.compressorCurrentLabel.text = if (compressor.enabled) {
                act.getString(
                    R.string.compressor_on_format,
                    compressor.threshold.toInt(),
                    compressor.makeupGain.toInt()
                )
            } else {
                act.getString(R.string.compressor_off)
            }
        }

        fun updateThresholdLabel() {
            binding.compressorThresholdLabel.text =
                act.getString(R.string.compressor_threshold_label, compressor.threshold.toInt())
        }

        fun updateMakeupLabel() {
            binding.compressorMakeupLabel.text =
                act.getString(R.string.compressor_makeup_label, compressor.makeupGain.toInt())
        }

        // Short, plain-language explanation of what each slider does, updated live —
        // same idea as the "Use this if the subtitles are shown X ms too late" hint.
        fun updateThresholdHint() {
            binding.compressorThresholdHint.text =
                act.getString(R.string.compressor_threshold_hint, compressor.threshold.toInt())
        }

        fun updateMakeupHint() {
            binding.compressorMakeupHint.text =
                act.getString(R.string.compressor_makeup_hint, compressor.makeupGain.toInt())
        }

        // WhiteButton = selected/active, BlackButton = unselected — same as speed presets
        fun syncEnableButtons() {
            val ctx = context ?: return
            listOf(
                binding.compressorEnableBtt to compressor.enabled,
                binding.compressorDisableBtt to !compressor.enabled,
            ).forEach { (btn, active) ->
                // Apply the full WhiteButton or BlackButton style — backgroundTint only.
                // Also update setTextColor so we don't get white text on white background.
                val styleAttr = if (active) R.style.WhiteButton else R.style.BlackButton
                val ta = ctx.obtainStyledAttributes(
                    styleAttr,
                    intArrayOf(
                        com.google.android.material.R.attr.backgroundTint,
                        android.R.attr.textColor,
                    )
                )
                btn.backgroundTintList = ta.getColorStateList(0)
                ta.getColorStateList(1)?.let { btn.setTextColor(it) }
                ta.recycle()
            }
            updateCurrentLabel()
        }

        // ── Presets — declared before the sliders so their listeners can call
        //    syncPresetButtons(matchingPresetButton()) to keep the highlight accurate ──
        val allPresets = listOf(
            binding.compressorPresetLight,
            binding.compressorPresetDialog,
            binding.compressorPresetHeavy,
        )

        fun syncPresetButtons(active: com.google.android.material.button.MaterialButton?) {
            val ctx = context ?: return
            allPresets.forEach { btn ->
                val isActive = btn == active
                val ta = ctx.obtainStyledAttributes(
                    if (isActive) R.style.WhiteButton else R.style.BlackButton,
                    intArrayOf(
                        com.google.android.material.R.attr.backgroundTint,
                        android.R.attr.textColor,
                    )
                )
                btn.backgroundTintList = ta.getColorStateList(0)
                ta.getColorStateList(1)?.let { btn.setTextColor(it) }
                ta.recycle()
            }
        }

        // Figures out which preset (if any) matches the current values, so the
        // correct button stays highlighted when the dialog is reopened, instead
        // of always resetting to "none selected".
        fun matchingPresetButton(): com.google.android.material.button.MaterialButton? = when {
            compressor.threshold == -18f && compressor.makeupGain == 4f -> binding.compressorPresetLight
            compressor.threshold == -24f && compressor.makeupGain == 12f -> binding.compressorPresetDialog
            compressor.threshold == -30f && compressor.makeupGain == 16f -> binding.compressorPresetHeavy
            else -> null
        }

        fun applyPreset(
            threshold: Float,
            makeup: Float,
            activeBtn: com.google.android.material.button.MaterialButton
        ) {
            compressor.threshold = threshold
            compressor.makeupGain = makeup
            binding.compressorThresholdBar.value = threshold.coerceIn(-30f, 0f)
            binding.compressorRatioBar.value = makeup.coerceIn(0f, 24f)
            updateThresholdLabel()
            updateMakeupLabel()
            updateThresholdHint()
            updateMakeupHint()
            updateCurrentLabel()
            syncPresetButtons(activeBtn)
        }

        // ── Restore UI to current compressor state ─────────────────────────
        binding.compressorThresholdBar.value = compressor.threshold.coerceIn(-30f, 0f)
        binding.compressorRatioBar.value = compressor.makeupGain.coerceIn(0f, 24f)
        updateThresholdLabel()
        updateMakeupLabel()
        updateThresholdHint()
        updateMakeupHint()
        syncEnableButtons()
        syncPresetButtons(matchingPresetButton())

        // ── On / Off ───────────────────────────────────────────────────────
        binding.compressorEnableBtt.setOnClickListener {
            compressor.enabled = true
            syncEnableButtons()
        }
        binding.compressorDisableBtt.setOnClickListener {
            compressor.enabled = false
            syncEnableButtons()
        }

        // ── Threshold slider + FABs ────────────────────────────────────────
        binding.compressorThresholdBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                compressor.threshold = value
                updateThresholdLabel()
                updateThresholdHint()
                updateCurrentLabel()
                syncPresetButtons(matchingPresetButton())
            }
        }
        binding.thresholdMinus.setOnClickListener {
            val v = (compressor.threshold - 1f).coerceIn(-30f, 0f)
            compressor.threshold = v
            binding.compressorThresholdBar.value = v
            updateThresholdLabel()
            updateThresholdHint()
            updateCurrentLabel()
            syncPresetButtons(matchingPresetButton())
        }
        binding.thresholdPlus.setOnClickListener {
            val v = (compressor.threshold + 1f).coerceIn(-30f, 0f)
            compressor.threshold = v
            binding.compressorThresholdBar.value = v
            updateThresholdLabel()
            updateThresholdHint()
            updateCurrentLabel()
            syncPresetButtons(matchingPresetButton())
        }

        // ── Makeup gain slider + FABs (reusing ratio_minus/plus ids) ──────
        binding.compressorRatioBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                compressor.makeupGain = value
                updateMakeupLabel()
                updateMakeupHint()
                updateCurrentLabel()
                syncPresetButtons(matchingPresetButton())
            }
        }
        binding.ratioMinus.setOnClickListener {
            val v = (compressor.makeupGain - 1f).coerceIn(0f, 24f)
            compressor.makeupGain = v
            binding.compressorRatioBar.value = v
            updateMakeupLabel()
            updateMakeupHint()
            updateCurrentLabel()
            syncPresetButtons(matchingPresetButton())
        }
        binding.ratioPlus.setOnClickListener {
            val v = (compressor.makeupGain + 1f).coerceIn(0f, 24f)
            compressor.makeupGain = v
            binding.compressorRatioBar.value = v
            updateMakeupLabel()
            updateMakeupHint()
            updateCurrentLabel()
            syncPresetButtons(matchingPresetButton())
        }

        // ── Preset buttons ─────────────────────────────────────────────────
        binding.compressorPresetLight.setOnClickListener {
            applyPreset(-18f, 4f, binding.compressorPresetLight)
        }
        binding.compressorPresetDialog.setOnClickListener {
            applyPreset(-24f, 12f, binding.compressorPresetDialog)
        }
        binding.compressorPresetHeavy.setOnClickListener {
            applyPreset(-30f, 16f, binding.compressorPresetHeavy)
        }

        // ── Dialog lifecycle ───────────────────────────────────────────────
        val dialog = AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setView(binding.root)
            .setOnDismissListener {
                activity?.hideSystemUI()
                selectCompressorDialog = null
            }
            .create()
        selectCompressorDialog = dialog

        binding.applyBtt.setOnClickListener {
            saveCompressorSettings(compressor)
            dialog.dismiss()
        }
        binding.resetBtt.setOnClickListener {
            applyPreset(-24f, 12f, binding.compressorPresetDialog)
            compressor.enabled = true
            syncEnableButtons()
        }
        binding.cancelBtt.setOnClickListener {
            compressor.enabled = snap.enabled
            compressor.threshold = snap.threshold
            compressor.makeupGain = snap.makeupGain
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun saveCompressorSettings(c: DynamicRangeCompressor) {
        setKey(COMPRESSOR_ENABLED_KEY,   c.enabled)
        setKey(COMPRESSOR_THRESHOLD_KEY, c.threshold)
        setKey(COMPRESSOR_RATIO_KEY,     c.ratio)
        setKey(COMPRESSOR_ATTACK_KEY,    c.attackMs)
        setKey(COMPRESSOR_RELEASE_KEY,   c.releaseMs)
        setKey(COMPRESSOR_MAKEUP_KEY,    c.makeupGain)
    }

    protected fun restoreCompressorSettings() {
        val c = (player as? CS3IPlayer)?.compressor ?: return
        c.restoreSavedSettings()
    }

    private fun onClickChange() {
        if (isLayout(PHONE) && !isLocked) {
            isShowing = true
            applyPhoneSystemUiForOrientation()
            animateLayoutChanges()
            return
        }
        isShowing = !isShowing
        if (isShowing) autoHide()
        applyPhoneSystemUiForOrientation()
        animateLayoutChanges()
        if (playerBinding?.playerEpisodeOverlay?.isGone == true) playerBinding?.playerPausePlay?.requestFocus()
    }

    private fun toggleLock() {
        if (isLayout(PHONE)) {
            isLocked = false
            playerHostView?.isLocked = false
            return
        }
        if (!isShowing) {
            onClickChange()
        }

        isLocked = !isLocked
        playerHostView?.isLocked = isLocked
        updateOrientation(true) // set true to ignore auto rotate to stay in current orientation

        if (isLocked && isShowing) {
            playerBinding?.playerHolder?.postDelayed({
                if (isLocked && isShowing) {
                    onClickChange()
                }
            }, 200)
        }

        val fadeTo = if (isLocked) 0f else 1f
        playerHostView?.gestureHelper?.animateCenterControls(fadeTo)
        playerBinding?.apply {
            val fadeAnimation = AlphaAnimation(playerVideoTitleHolder.alpha, fadeTo).apply {
                duration = 100
                fillAfter = true
            }

            updateUIVisibility()
            downloadBothHeader.startAnimation(fadeAnimation)

            if (hasEpisodes)
                playerEpisodesButton.startAnimation(fadeAnimation)
            // player_media_route_button?.startAnimation(fadeAnimation)
            // video_bar.startAnimation(fadeAnimation)

            // TITLE
            playerVideoTitleRez.startAnimation(fadeAnimation)
            playerVideoInfo.startAnimation(fadeAnimation)
            playerEpisodeFiller.startAnimation(fadeAnimation)
            playerVideoTitleHolder.startAnimation(fadeAnimation)
            playerTopHolder.startAnimation(fadeAnimation)
            // BOTTOM
            playerLockHolder.startAnimation(fadeAnimation)
            // player_go_back_holder?.startAnimation(fadeAnimation)
            shadowOverlay.isVisible = true
            shadowOverlay.startAnimation(fadeAnimation)
        }
        updateLockUI()
    }

    protected fun updateUIVisibility() {
        if (isLayout(PHONE)) {
            isLocked = false
            playerHostView?.isLocked = false
        }
        val isGone = isLocked || !isShowing
        var togglePlayerTitleGone = isGone
        context?.let {
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(it)
            val limitTitle = settingsManager.getInt(getString(R.string.prefer_limit_title_key), 0)
            if (limitTitle < 0) {
                togglePlayerTitleGone = true
            }
        }
        playerBinding?.apply {
            if (isLayout(PHONE)) {
                val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                val desiredTopMargin = if (isLandscape) 0 else with(com.lagradost.cloudstream3.utils.UIHelper) {
                    playerTopHolder.context.getStatusBarHeight()
                }
                val topLp = playerTopHolder.layoutParams as? ViewGroup.MarginLayoutParams
                if (topLp != null && topLp.topMargin != desiredTopMargin) {
                    topLp.topMargin = desiredTopMargin
                    playerTopHolder.layoutParams = topLp
                }
                if (playerTopHolder.getTag(R.id.player_top_holder) == null) {
                    playerTopHolder.setTag(R.id.player_top_holder, true)
                    // Keep the phone top bar compact (~48dp) so landscape video has zero wasted black gap
                    val compactSize = 48.toPx
                    (playerGoBackHolder.layoutParams as? ViewGroup.MarginLayoutParams)?.let { backLp ->
                        backLp.width = compactSize
                        backLp.height = compactSize
                        val m = 2.toPx
                        backLp.setMargins(m, m, m, m)
                        playerGoBackHolder.layoutParams = backLp
                    }
                    playerGoBack.layoutParams = playerGoBack.layoutParams.apply {
                        width = compactSize
                        height = compactSize
                    }
                    val pad = 12.toPx
                    playerGoBack.setPadding(pad, pad, pad, pad)
                    playerTopHolder.getChildAt(0)?.let { titleContainer ->
                        (titleContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                            lp.marginStart = 54.toPx
                            lp.marginEnd = 54.toPx
                            titleContainer.layoutParams = lp
                        }
                        titleContainer.setPadding(
                            titleContainer.paddingLeft,
                            10.toPx,
                            titleContainer.paddingRight,
                            titleContainer.paddingBottom
                        )
                    }
                }
            }
            playerLockHolder.isGone = isGone
            playerVideoBar.isGone = isGone

            val isPhone = isLayout(PHONE)
            val effectiveGone = if (isPhone && !isLocked) false else isGone
            playerLockHolder.isGone = isPhone || effectiveGone
            playerVideoBar.isGone = isPhone || effectiveGone
            bottomPlayerBar.isGone = isPhone || effectiveGone
            playerPausePlayHolderHolder.isGone =
                isPhone || effectiveGone || currentPlayerStatus == CSPlayerLoading.IsBuffering
            playerPausePlay.isGone = isPhone
            playerRew.isGone = isPhone
            playerFfwd.isGone = isPhone
            playerRewHolder.isGone = isPhone
            playerFfwdHolder.isGone = isPhone
            exoRewText.isGone = isPhone
            exoFfwdText.isGone = isPhone
            playerTopHolder.isGone = isPhone || effectiveGone
            playerGoBackHolder.isGone = isPhone || effectiveGone
            if (isPhone) {
                showPhoneTikTokOverlay()
            } else {
                phoneTiktokOverlay.isVisible = false
                phoneTiktokTopBack.isVisible = false
                phoneTiktokButtons.isVisible = false
                phoneTiktokBarHolder.isVisible = false
                phoneTiktokTitle.isVisible = false
            }
            val showPlayerEpisodes = !isPhone && !isGone && isThereEpisodes()
            playerEpisodesButtonRoot.isVisible = showPlayerEpisodes
            playerEpisodesButton.isVisible = showPlayerEpisodes
            playerVideoTitleHolder.isGone = isPhone || togglePlayerTitleGone || playerVideoTitle.text.isBlank()
            playerVideoTitleRez.isGone = isPhone || effectiveGone || playerVideoTitleRez.text.isBlank()
            playerEpisodeFiller.isGone = effectiveGone
            playerCenterMenu.isGone = isPhone || effectiveGone
            playerLock.isGone = isPhone || !isShowing
            playerGoBackHolder.isGone = effectiveGone
            playerSourcesBtt.isGone = isPhone || effectiveGone
            playerQualityGear.isVisible = isPhone && !effectiveGone
            if (isPhone) {
                playerQualityGear.clearAnimation()
                playerQualityGear.alpha = 1f
                playerQualityGear.translationY = 0f
            }
            shadowOverlay.isGone = isPhone || effectiveGone
            playerSkipEpisode.isClickable = !effectiveGone
            if (isPhone) {
                if (!isLocked) {
                    playerTopHolder.clearAnimation()
                    playerTopHolder.alpha = 1f
                    bottomPlayerBar.clearAnimation()
                    bottomPlayerBar.alpha = 1f
                    bottomPlayerBar.translationY = 0f
                    exoProgress.isEnabled = true
                }
                val applyVideoBounds = {
                    val pv = playerView
                    val contentFrame = pv?.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                    if (pv != null && contentFrame != null) {
                        val isLandscapeNow = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                        val expectedTopMargin = if (isLandscapeNow) 0 else with(com.lagradost.cloudstream3.utils.UIHelper) {
                            playerTopHolder.context.getStatusBarHeight()
                        }
                        val topHolderLp = playerTopHolder.layoutParams as? ViewGroup.MarginLayoutParams
                        if (topHolderLp != null && topHolderLp.topMargin != expectedTopMargin) {
                            topHolderLp.topMargin = expectedTopMargin
                            playerTopHolder.layoutParams = topHolderLp
                        }
                        // player_top_holder has layout_height="match_parent", so never use playerTopHolder.bottom!
                        // Measure only the actual wrap_content top bar row (title container & back button).
                        val topBarChildBottom = if (playerTopHolder.isVisible) {
                            var maxBottom = 0
                            val titleRow = playerTopHolder.getChildAt(0)
                            if (titleRow != null && titleRow.isVisible && titleRow.height < pv.height / 2) {
                                maxBottom = maxOf(maxBottom, titleRow.bottom)
                            }
                            if (playerGoBackHolder.isVisible && playerGoBackHolder.bottom < pv.height / 2) {
                                maxBottom = maxOf(maxBottom, playerGoBackHolder.bottom)
                            }
                            if (maxBottom > 0) playerTopHolder.top + maxBottom else 0
                        } else 0
                        // Measure ONLY the visible seekbar + control row (ignore invisible previewFrameLayout inside playerVideoBar!)
                        val bottomBarHeight = if (bottomPlayerBar.isVisible) {
                            val seekH = if (exoProgress.isVisible) exoProgress.height else 0
                            val controlsH = if (playerControlsScroll.isVisible) playerControlsScroll.height else 0
                            val barMargin = (bottomPlayerBar.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
                            seekH + controlsH + barMargin
                        } else 0
                        val (topInset, bottomInset) = computeVideoInsets(
                            parentHeight = pv.height,
                            isLocked = isLocked,
                            topBarBottom = topBarChildBottom,
                            bottomBarHeight = bottomBarHeight,
                            isLandscape = isLandscapeNow
                        )
                        if (contentFrame.paddingTop != 0 || contentFrame.paddingBottom != 0) {
                            contentFrame.setPadding(contentFrame.paddingLeft, 0, contentFrame.paddingRight, 0)
                        }
                        val lp = contentFrame.layoutParams as? ViewGroup.MarginLayoutParams
                        if (lp != null && (lp.topMargin != topInset || lp.bottomMargin != bottomInset)) {
                            lp.topMargin = topInset
                            lp.bottomMargin = bottomInset
                            contentFrame.layoutParams = lp
                        }
                    }
                }
                if (playerVideoBar.getTag(R.id.player_video_bar) == null) {
                    playerVideoBar.setTag(R.id.player_video_bar, true)
                    val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyVideoBounds() }
                    playerTopHolder.addOnLayoutChangeListener(listener)
                    playerTopHolder.getChildAt(0)?.addOnLayoutChangeListener(listener)
                    playerGoBackHolder.addOnLayoutChangeListener(listener)
                    bottomPlayerBar.addOnLayoutChangeListener(listener)
                    exoProgress.addOnLayoutChangeListener(listener)
                    playerControlsScroll.addOnLayoutChangeListener(listener)
                    playerView?.addOnLayoutChangeListener(listener)
                }
                applyVideoBounds()
            }
        }
    }

    private fun updateLockUI() {
        playerBinding?.apply {
            playerLock.setIconResource(if (isLocked) R.drawable.video_locked else R.drawable.video_unlocked)
            val color = if (isLocked) context?.colorFromAttribute(R.attr.colorPrimary)
            else Color.WHITE
            if (color != null) {
                playerLock.setTextColor(color)
                playerLock.iconTint = ColorStateList.valueOf(color)
                playerLock.rippleColor =
                    ColorStateList.valueOf(Color.argb(50, color.red, color.green, color.blue))
            }
        }
    }

    protected fun autoHide() {
        metadataVisibilityToken++
        playerHostView?.scheduleAutoHide()
        scheduleMetadataVisibility()
    }

    override fun onAutoHideUI() {
        if (isLayout(PHONE)) return
        if (player.getIsPlaying()) onClickChange()
    }

    protected fun hidePlayerUI() {
        if (isLayout(PHONE)) return
        if (isShowing) {
            isShowing = false
            animateLayoutChanges()
        }
    }

    /** PlayerView.Callbacks touch overrides */

    override fun isUIShowing(): Boolean = isShowing

    /**
     * Called whenever the user interacts with the player while it is active
     * (tap, swipe or key press). Lets subclasses abort automatic actions
     * such as the auto-skip countdown.
     */
    override fun onPlayerInteraction() {}

    override fun onSingleTap() {
        onPlayerInteraction()
        if (isLayout(PHONE)) {
            if (!isShowing) {
                isShowing = true
                updateUIVisibility()
            }
            if (!isLocked) player.handleEvent(CSPlayerEvent.PlayPauseToggle)
            return
        }
        onClickChange()
    }

    override fun onCenterSingleTap() {
        onPlayerInteraction()
        if (isLocked) {
            onClickChange()
            return
        }
        player.handleEvent(CSPlayerEvent.PlayPauseToggle)
    }

    override fun onTouchDown() {
        onPlayerInteraction()
        if (isShowingEpisodeOverlay) toggleEpisodesOverlay(show = false)
    }

    @SuppressLint("SetTextI18n")
    override fun onSeekPreviewText(text: String?) {
        if (isLayout(PHONE)) {
            playerBinding?.playerTimeText?.isVisible = false
            return
        }
        playerBinding?.playerTimeText?.apply {
            isVisible = text != null
            if (text != null) this.text = text
        }
    }

    override fun onSwipeSeekStart() {
        if (!isLayout(PHONE) || phoneScrubbing) return
        beginPhoneScrub()
    }

    override fun onSwipeSeekUpdate(positionMs: Long, durationMs: Long) {
        if (!isLayout(PHONE)) return
        if (!phoneScrubbing) beginPhoneScrub()
        val effectiveDuration = durationMs.takeIf { it > 0L } ?: seededDurationMs
        if (effectiveDuration <= 0L) return
        val maxPos = (effectiveDuration - 500L).coerceAtLeast(0L)
        val clamped = positionMs.coerceIn(0L, maxPos)
        renderPhoneScrubber(clamped, effectiveDuration)
        followPhoneScrub(clamped)
    }

    override fun onSwipeSeekEnd(positionMs: Long) {
        if (!isLayout(PHONE) || !phoneScrubbing) return
        val effectiveDuration = player.getDuration()?.takeIf { it > 0L } ?: seededDurationMs
        val clamped = if (effectiveDuration > 0L) {
            positionMs.coerceIn(0L, (effectiveDuration - 500L).coerceAtLeast(0L))
        } else positionMs.coerceAtLeast(0L)
        renderPhoneScrubber(clamped, effectiveDuration)
        endPhoneScrub(clamped)
    }

    override fun onHidePlayerUI() {
        hidePlayerUI()
    }

    override fun onGestureEnd(hadSwipe: Boolean, wasUiShowing: Boolean) {
        if (!player.getIsPlaying() && hadSwipe && wasUiShowing && !isShowing) {
            isShowing = true
            animateLayoutChanges()
        }
        autoHide()
    }

    override fun playerStatusChanged() {
        super.playerStatusChanged()
        scheduleMetadataVisibility()
    }

    // When the hold-speedup gesture fires, hide controls so the video is unobstructed.
    // The speedup button show/hide and speed change are handled by PlayerView.
    override fun onHoldSpeedUp(show: Boolean) {
        if (show && isShowing) onClickChange()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyPhoneSystemUiForOrientation()
        updatePhoneTitleVisibility(newConfig.orientation)
        applyPhonePortraitNavBarInset()
        playerBinding?.phoneTiktokOverlay?.post { applyPhonePortraitNavBarInset() }
        playerQualityPopup?.dismiss()
        if (!com.lagradost.cloudstream3.ui.ScreenPicture.isHoldingPlayer)
            com.lagradost.cloudstream3.ui.ScreenPicture.remove()
        if (pendingPortraitExit && newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) {
            val decor = activity?.window?.decorView
            if (decor != null && decor.height > decor.width) {
                decor.post { finishPortraitExit() }
            }
            return
        }

        // If we rotate the device we need to recalculate the zoom
        val gh = playerHostView?.gestureHelper ?: return
        val matrix = gh.zoomMatrix
        val animation = gh.matrixAnimation
        if ((animation == null || !animation.isRunning) && matrix != null) {
            // Ignore if we have no zoom or mid-animation
            playerView?.post {
                gh.applyZoomMatrix(matrix, true)
                playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()
            }
        }
    }

    override fun resize(resize: PlayerResize, showToast: Boolean) {
        super.resize(resize, showToast)
        playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()
    }

    private fun handleKeyDownEvent(keyCode: Int): Boolean? {
        // adb shell input keyevent [INT]
        when (keyCode) {
            KeyEvent.KEYCODE_FORWARD, KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                player.handleEvent(CSPlayerEvent.SeekForward)
            }

            KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                player.handleEvent(CSPlayerEvent.SeekBack)
            }

            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_N, KeyEvent.KEYCODE_NUMPAD_2, KeyEvent.KEYCODE_CHANNEL_UP -> {
                player.handleEvent(CSPlayerEvent.NextEpisode)
            }

            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                player.handleEvent(CSPlayerEvent.PrevEpisode)
            }

            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                player.handleEvent(CSPlayerEvent.Pause)
            }

            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_BUTTON_START -> {
                player.handleEvent(CSPlayerEvent.Play)
            }

            KeyEvent.KEYCODE_L, KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_7 -> {
                toggleLock()
            }

            KeyEvent.KEYCODE_H -> {
                onClickChange()
            }

            KeyEvent.KEYCODE_M, KeyEvent.KEYCODE_VOLUME_MUTE -> {
                player.handleEvent(CSPlayerEvent.ToggleMute)
            }

            KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_NUMPAD_9, KeyEvent.KEYCODE_9 -> {
                if (isLayout(PHONE)) {
                    playerBinding?.playerQualityGear?.performClick()
                } else {
                    showMirrorsDialogue()
                }
            }
            // OpenSubtitles shortcut
            KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_NUMPAD_8, KeyEvent.KEYCODE_8 -> {
                val context = context
                if (subsProvidersIsActive && context != null) {
                    openOnlineSubPicker(context, null) {}
                }
            }

            KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_NUMPAD_3, KeyEvent.KEYCODE_3 -> {
                showSpeedDialog()
            }

            KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_0 -> {
                nextResize()
            }

            KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_4 -> {
                skipOp()
            }

            KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_NUMPAD_5, KeyEvent.KEYCODE_5 -> {
                player.handleEvent(CSPlayerEvent.SkipCurrentChapter)
            }

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_NUMPAD_ENTER -> { // space is not captured due to navigation
                player.handleEvent(CSPlayerEvent.PlayPauseToggle)
            }

            // KEYCODE_DPAD_CENTER and KEYCODE_ENTER both act as a "select/confirm" button.
            // Some remotes (e.g. LG Magic Remote) send KEYCODE_ENTER instead of KEYCODE_DPAD_CENTER.
            // When the player UI or a dialog is visible, we let the event pass through (return null)
            // so the focused button/item can handle the click normally, rather than always toggling
            // play/pause. Only when the UI is hidden do we treat it as a play/pause toggle.
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> {
                if (isShowing || isDialogOpen()) {
                    return null
                }
                // If UI is not shown make click instantly skip to next chapter even if locked
                if (timestampShowState) {
                    player.handleEvent(CSPlayerEvent.SkipCurrentChapter)
                } else if (!isLocked) {
                    player.handleEvent(CSPlayerEvent.PlayPauseToggle)
                }
                onClickChange()
            }

            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (isShowing || isShowingEpisodeOverlay) {
                    return null
                }
                onClickChange()
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (!isShowing && !isLocked && !isShowingEpisodeOverlay) {
                    player.seekTime(-androidTVInterfaceOffSeekTime)
                    return true
                } else if (playerBinding?.playerPausePlay?.isFocused == true) {
                    player.seekTime(-androidTVInterfaceOnSeekTime)
                    return true
                } else {
                    return null
                }
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!isShowing && !isLocked && !isShowingEpisodeOverlay) {
                    player.seekTime(androidTVInterfaceOffSeekTime)
                } else if (playerBinding?.playerPausePlay?.isFocused == true) {
                    player.seekTime(androidTVInterfaceOnSeekTime)
                } else {
                    return null
                }
            }

            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_UP -> {
                // Handled entirely by PlayerView.handleVolumeKey (checks PHONE/EMULATOR).
                if (playerHostView?.handleVolumeKey(keyCode) != true) {
                    return null
                }
            }

            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS -> {
                if (isLocked || !isThereEpisodes()) {
                    return null
                }
                toggleEpisodesOverlay(true)
            }

            else -> return null // Avoid capturing all input
        }
        return true
    }

    private fun handleKeyEvent(event: KeyEvent, hasNavigated: Boolean): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            onPlayerInteraction()
        }

        if (hasNavigated) {
            autoHide()
            return false
        }
        val keyCode = event.keyCode

        if (event.action == KeyEvent.ACTION_DOWN) {
            val value = handleKeyDownEvent(keyCode)
            if (value != null) {
                return value
            }
        }

        when (keyCode) {
            // don't allow dpad move when hidden, except in the episode list

            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN_LEFT,
            KeyEvent.KEYCODE_DPAD_DOWN_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP_LEFT,
            KeyEvent.KEYCODE_DPAD_UP_RIGHT -> {
                if (!isShowing && !isShowingEpisodeOverlay) {
                    return true
                } else {
                    autoHide()
                }
            }

            // netflix capture back and hide ~monke
            // This is removed due to inconsistent behavior on A36 vs A22, see https://github.com/recloudstream/cloudstream/issues/1804
            /*KeyEvent.KEYCODE_BACK -> {
                if (isShowing && isLayout(TV or EMULATOR)) {
                    onClickChange()
                    return true
                }
            }*/
        }

        return false
    }

    protected fun uiReset() {
        metadataVisibilityToken++
        if (isLayout(PHONE)) {
            playerQualityPopup?.dismiss()
            isLocked = false
            playerHostView?.isLocked = false
        }
        playerBinding?.playerMetadataScrim?.let {
            it.animate().cancel()
            it.alpha = 0f
            it.isVisible = false
        }
        isShowing = isLayout(PHONE)
        toggleEpisodesOverlay(false)
        // if nothing has loaded these buttons should not be visible
        playerBinding?.apply {
            playerSkipEpisode.isVisible = false
            playerGoForwardRoot.isVisible = false
            playerTracksBtt.isVisible = false
            playerSkipOp.isVisible = false
            shadowOverlay.isVisible = false
        }
        updateLockUI()
        updateUIVisibility()
        animateLayoutChanges()
        showPhoneTikTokOverlay()
        playerHostView?.gestureHelper?.resetFastForwardText()
        playerHostView?.gestureHelper?.resetRewindText()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // As this is video specific it is better to not do any setKey/getKey
        outState.putLong(SUBTITLE_DELAY_BUNDLE_KEY, subtitleDelay)
        super.onSaveInstanceState(outState)
    }

    override fun onBindingCreated(binding: FragmentPlayerBinding, savedInstanceState: Bundle?) {
        // Set up playerBinding before super initializes the player
        // (brightness overlay is now injected by PlayerView.initialize())
        playerBinding =
            PlayerCustomLayoutBinding.bind(binding.root.findViewById(R.id.player_holder))

        setupPhoneQualityControls()
        super.onBindingCreated(binding, savedInstanceState)

        // This player is always full-screen; tell PlayerView so volume-key handling is active.
        playerHostView?.isFullScreen = true

        // Wire up the snap-hint outline view and schedule brightness overlay bounds update
        playerHostView?.videoOutline = playerBinding?.videoOutline
        playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()

        val view = binding.root
        // init variables
        setPlayBackSpeed(DataStoreHelper.playBackSpeed)
        savedInstanceState?.getLong(SUBTITLE_DELAY_BUNDLE_KEY)?.let {
            subtitleDelay = it
        }

        // handle tv controls directly based on player state
        setupKeyEventListener()

        try {
            context?.let { ctx ->
                val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)

                androidTVInterfaceOffSeekTime =
                    settingsManager.getInt(
                        ctx.getString(R.string.android_tv_interface_off_seek_key),
                        10
                    )
                        .toLong() * 1000L
                androidTVInterfaceOnSeekTime =
                    settingsManager.getInt(
                        ctx.getString(R.string.android_tv_interface_on_seek_key),
                        10
                    )
                        .toLong() * 1000L

                playBackSpeedEnabled = settingsManager.getBoolean(
                    ctx.getString(R.string.playback_speed_enabled_key),
                    false
                )
                playBackCompressorEnabled = settingsManager.getBoolean(
                    ctx.getString(R.string.compressor_enabled_key),
                    false
                )
                playerRotateEnabled = settingsManager.getBoolean(
                    ctx.getString(R.string.rotate_video_key),
                    false
                )
                playerResizeEnabled =
                    settingsManager.getBoolean(
                        ctx.getString(R.string.player_resize_enabled_key),
                        true
                    )
                hideControlsNames = settingsManager.getBoolean(
                    ctx.getString(R.string.hide_player_control_names_key),
                    false
                )

                val profiles = QualityDataHelper.getProfiles()
                val type = if (ctx.isUsingMobileData())
                    QualityDataHelper.QualityProfileType.Data
                else QualityDataHelper.QualityProfileType.WiFi

                currentQualityProfile =
                    profiles.firstOrNull { it.types.contains(type) }?.id
                        ?: profiles.firstOrNull()?.id
                                ?: currentQualityProfile
            }
            playerBinding?.apply {
                playerSpeedBtt.isVisible = playBackSpeedEnabled
                playerCompressorBtt.isVisible = playBackCompressorEnabled
                if (playBackCompressorEnabled) {
                    restoreCompressorSettings()
                }
                playerResizeBtt.isVisible = playerResizeEnabled
                playerRotateBtt.isVisible =
                    if (isLayout(TV or EMULATOR)) false else playerRotateEnabled
                if (hideControlsNames || isLayout(PHONE)) {
                    hideControlsNames()
                }
                if (isLayout(PHONE)) compactPhoneControls()
            }
        } catch (e: Exception) {
            logError(e)
        }

        playerBinding?.apply {
            if (isLayout(TV or EMULATOR)) {
                mapOf(
                    playerGoBack to playerGoBackText,
                    playerRestart to playerRestartText,
                    playerGoForward to playerGoForwardText,
                    downloadHeaderToggle to downloadHeaderToggleText,
                    playerEpisodesButton to playerEpisodesButtonText
                ).forEach { (button, text) ->
                    button.setOnFocusChangeListener { _, hasFocus ->
                        if (!hasFocus) {
                            text.isSelected = false
                            text.isVisible = false
                            return@setOnFocusChangeListener
                        }
                        if (button.id == R.id.player_episodes_button) {
                            toggleEpisodesOverlay(show = true)
                        } else {
                            toggleEpisodesOverlay(show = false)
                        }
                        text.isSelected = true
                        text.isVisible = true
                    }
                }
            }

            skipChapterButton.setOnClickListener {
                // Switch focus for a better UX, as otherwise it is reset to a random button like "back button"
                if(skipChapterButton.hasFocus()) {
                    playerPausePlay.requestFocus()
                }
                player.handleEvent(CSPlayerEvent.SkipCurrentChapter)
            }

            playerRotateBtt.setOnClickListener {
                onPlayerInteraction()
                autoHide()
                toggleRotate()
            }

            // init clicks
            playerResizeBtt.setOnClickListener {
                onPlayerInteraction()
                autoHide()
                nextResize()
            }

            playerSpeedBtt.setOnClickListener {
                onPlayerInteraction()
                autoHide()
                showSpeedDialog()
            }

            playerCompressorBtt.setOnClickListener {
                onPlayerInteraction()
                autoHide()
                showCompressorDialog()
            }

            playerSkipOp.setOnClickListener {
                onPlayerInteraction()
                autoHide()
                skipOp()
            }

            playerSkipEpisode.setOnClickListener {
                onPlayerInteraction()
                autoHide()
                player.handleEvent(CSPlayerEvent.NextEpisode)
            }

            playerGoForward.setOnClickListener {
                onPlayerInteraction()
                autoHide()
                player.handleEvent(CSPlayerEvent.NextEpisode)
            }

            playerRestart.setOnClickListener {
                onPlayerInteraction()
                autoHide()
                player.handleEvent(CSPlayerEvent.Restart)
            }

            if (isLayout(PHONE)) {
                playerLock.setOnClickListener(null)
            } else {
                playerLock.setOnClickListener {
                    onPlayerInteraction()
                    autoHide()
                    toggleLock()
                }
            }

            playerSubtitleOffsetBtt.setOnClickListener {
                onPlayerInteraction()
                showSubtitleOffsetDialog()
            }

            playerGoBack.setOnClickListener {
                onPlayerInteraction()
                closePlayer()
            }

            if (isLayout(PHONE)) {
                playerSourcesBtt.setOnClickListener(null)
            } else {
                playerSourcesBtt.setOnClickListener {
                    onPlayerInteraction()
                    showMirrorsDialogue()
                }
            }

            playerTracksBtt.setOnClickListener {
                onPlayerInteraction()
                showTracksDialogue()
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                playerControlsScroll.setOnScrollChangeListener { _, _, _, _, _ ->
                    autoHide()
                }
            }

            exoProgress.registerPlayerView(playerView)

            @SuppressLint("ClickableViewAccessibility")
            exoProgress.setOnTouchListener { _, event ->
                onPlayerInteraction()
                // this makes the bar not disappear when sliding
                when (event.action) {
                    MotionEvent.ACTION_DOWN,
                    MotionEvent.ACTION_MOVE -> {
                        playerHostView?.cancelAutoHide()
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_BUTTON_RELEASE -> {
                        autoHide()
                    }
                }
                return@setOnTouchListener false
            }
            playerEpisodesButton.setOnClickListener {
                onPlayerInteraction()
                toggleEpisodesOverlay(show = true)
            }
        }
        // init UI
        try {
            uiReset()
        } catch (e: Exception) {
            logError(e)
        }
    }

    private fun toggleRotate() {
        activity?.let {
            toggleOrientationWithSensor(it)
            rotatedManually = true
        }
    }

    private fun PlayerCustomLayoutBinding.hideControlsNames() {
        fun iterate(layout: LinearLayout) {
            layout.children.forEach {
                if (it is MaterialButton) {
                    it.textSize = 0f
                    it.iconPadding = 0
                    it.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                    it.setPadding(0, 0, 0, 0)
                } else if (it is LinearLayout) {
                    iterate(it)
                }
            }
        }
        iterate(playerLockHolder.parent as LinearLayout)
    }

    /** Phone bottom controls are icon-only and compact so every icon fits in one row */
    private fun PlayerCustomLayoutBinding.compactPhoneControls() {
        val density = root.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        fun iterate(layout: LinearLayout) {
            layout.children.forEach {
                if (it is MaterialButton) {
                    it.text = ""
                    it.iconPadding = 0
                    it.minWidth = 0
                    it.minimumWidth = 0
                    it.insetTop = 0
                    it.insetBottom = 0
                    (it.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                        lp.width = dp(44)
                        lp.marginStart = dp(2)
                        lp.marginEnd = dp(2)
                        it.layoutParams = lp
                    }
                } else if (it is LinearLayout) {
                    iterate(it)
                }
            }
        }
        iterate(playerLockHolder.parent as LinearLayout)
        (playerControlsScroll.getChildAt(0) as? LinearLayout)?.let { row ->
            row.setPadding(dp(4), row.paddingTop, dp(4), row.paddingBottom)
        }
    }

    override fun playerError(exception: Throwable) {
        com.lagradost.cloudstream3.ui.ScreenPicture.remove()
        super.playerError(exception)
    }

    /** The player has drawn a frame of the current video */
    protected var phoneCoverFrameRendered = false

    protected var phoneCoverToken = 0

    override fun onFirstFrameRendered() {
        playerHostView?.gestureHelper?.restoreFramingIfPossible()
        phoneCoverFrameRendered = true
        phoneCoverToken++
        com.lagradost.cloudstream3.ui.search.TappedPlayerCover.clear()
        val v = view
        val picture = com.lagradost.cloudstream3.ui.ScreenPicture
        if (v != null && picture.isHoldingPlayer) {
            val generation = picture.generation
            val started = android.os.SystemClock.uptimeMillis()
            val reveal = object : Runnable {
                override fun run() {
                    if (!picture.isHoldingPlayer || picture.generation != generation) return
                    val surface = playerHostView?.exoPlayerView?.videoSurfaceView
                    if (view === v && surface is android.view.TextureView && !surface.isAvailable &&
                        android.os.SystemClock.uptimeMillis() - started < 1_000L
                    ) {
                        v.postDelayed(this, 16L)
                        return
                    }
                    surface?.invalidate()
                    picture.remove()
                }
            }
            v.postOnAnimation(reveal)
        } else if (v != null) v.post { picture.remove() }
        else picture.remove()
    }

    override fun playerDimensionsLoaded(width: Int, height: Int) {
        // PlayerView already set isVerticalOrientation; skip rotation on TV (pillarbox instead).
        if (isLayout(TV or EMULATOR)) return
        // Skip zero-size events emitted when the player transitions to STATE_IDLE,
        // acting on them would reset auto-detected orientation to landscape.
        if (width <= 0 || height <= 0) return
        isShapeKnown = true
        playerHostView?.isVerticalOrientation = height > width
        updateOrientation()
    }

    private fun toggleEpisodesOverlay(show: Boolean) {
        if (show) onPlayerInteraction()
        if (show && !isShowingEpisodeOverlay) {
            previousPlayStatus = player.getIsPlaying()
            player.handleEvent(CSPlayerEvent.Pause)
            showEpisodesOverlay()
            isShowingEpisodeOverlay = true
            animateEpisodesOverlay(true)
        } else if (isShowingEpisodeOverlay) {
            if (previousPlayStatus) player.handleEvent(CSPlayerEvent.Play)
            isShowingEpisodeOverlay = false
            animateEpisodesOverlay(false)
        }
    }

    private fun animateEpisodesOverlay(show: Boolean) {
        playerBinding?.playerEpisodeOverlay?.let { overlay ->
            overlay.animate().cancel()
            (overlay.parent as? ViewGroup)?.layoutTransition = null // Disable layout transitions

            val offset = 50 * overlay.resources.displayMetrics.density

            overlay.translationX = if (show) offset else 0f
            playerBinding?.playerEpisodeOverlay?.isVisible = true

            overlay.animate()
                .translationX(if (show) 0f else offset)
                .alpha(if (show) 1f else 0f)
                .setDuration(300)
                .setInterpolator(AccelerateDecelerateInterpolator()).withEndAction {
                    if (!show) {
                        playerBinding?.playerEpisodeOverlay?.isGone = true
                    }
                }
                .start()
        }
    }

    companion object {
        /**
         * Computes safe top/bottom margins for exo_content_frame so the video sits cleanly
         * between the top and bottom controls without ever collapsing the video surface.
         */
        internal fun formatClockMs(ms: Long): String {
            val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return if (h > 0) String.format("%d:%02d:%02d", h, m, s)
            else String.format("%d:%02d", m, s)
        }

        /**
         * Never renders elapsed > total (e.g. 00:22 / 00:00 while loading).
         * Returns Triple(passedLabel, totalLabel, progressFraction).
         */
        internal fun formatSafeScrubberTimes(positionMs: Long, durationMs: Long): Triple<String, String, Float> {
            if (durationMs <= 0L) {
                return Triple("0:00", "--:--", 0f)
            }
            val safePos = positionMs.coerceIn(0L, durationMs)
            val fraction = (safePos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            return Triple(formatClockMs(safePos), formatClockMs(durationMs), fraction)
        }

        /**
         * Computes bottom padding for the phone TikTok-style player overlay.
         * When [isBottomNavVisible] is true in portrait, `nav_host_fragment` is already constrained
         * directly above `nav_view` (same as Shorts/TikTok), so 0 extra padding keeps the yellow
         * scrubber flush above the bottom tabs and the right buttons comfortably low.
         */
        internal fun computePhoneOverlayBottomInset(
            isPortrait: Boolean,
            isBottomNavVisible: Boolean,
            navBarHeightPx: Int,
            systemNavBottomPx: Int,
        ): Int {
            if (!isPortrait || isBottomNavVisible) return 0
            return if (navBarHeightPx > 0) navBarHeightPx else systemNavBottomPx.coerceAtLeast(0)
        }

        internal fun computeVideoInsets(
            parentHeight: Int,
            isLocked: Boolean,
            topBarBottom: Int,
            bottomBarHeight: Int,
            isLandscape: Boolean = false
        ): Pair<Int, Int> {
            // Landscape: the video fills the whole screen and the compact bars overlay it.
            // Insetting top + bottom bars on a short landscape screen shrinks a 16:9 video
            // to a small box in the center.
            if (isLandscape || isLocked || parentHeight <= 0) return 0 to 0
            val maxTop = parentHeight / 4
            val maxBottom = parentHeight / 3
            val top = if (topBarBottom in 1..maxTop) topBarBottom else 0
            val bottom = if (bottomBarHeight in 1..maxBottom) bottomBarHeight else 0
            return if (top + bottom > parentHeight / 2) 0 to 0 else top to bottom
        }
    }
}
