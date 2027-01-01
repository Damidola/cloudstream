package com.lagradost.cloudstream3.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.Covers

/** The page of a video needs a moment until all of it is there. Until then what was touched stays on
 * screen as a picture. The tabs do not need this, see [KeptPages]. Only used on the main thread. */
object ScreenPicture {
    /** For pages that do not tell when they are ready */
    private const val MIN_MS = 100L
    private const val MAX_MS = 1_500L

    /** The animation of a page is over by then */
    private const val OPEN_MIN_MS = 170L

    /** The page is opened without a picture if it takes longer. Then everything blinks, so it is
     * only for when something is broken. A playing video alone may need more than 100. */
    private const val COPY_MS = 600L

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var view: ImageView? = null
    private var start = 0L
    private var min = 0L
    private var max = 0L
    private var calmFrames = 0
    private var isReady: (() -> Boolean)? = null
    private var isTaking = false
    private var isDirect = false
    private var holdingPlayer = false
    private const val PLAYER_MAX_MS = 30_000L

    private var sourceDialog: java.lang.ref.WeakReference<android.app.Dialog>? = null
    private val removalListeners = LinkedHashSet<() -> Unit>()

    val isHoldingPlayer get() = holdingPlayer
    val playerTimeoutMs get() = PLAYER_MAX_MS
    val isCapturing get() = isTaking
    var generation = 0
        private set

    fun finishPlayer() {
        if (holdingPlayer) remove()
    }

    fun registerDialog(dialog: android.app.Dialog) {
        sourceDialog = java.lang.ref.WeakReference(dialog)
    }

    fun unregisterDialog(dialog: android.app.Dialog) {
        if (sourceDialog?.get() === dialog) sourceDialog = null
    }

    private fun visibleDialog(activity: Activity): android.app.Dialog? {
        val dialog = sourceDialog?.get() ?: return null
        val window = dialog.window ?: return null
        if (!dialog.isShowing || !window.decorView.isShown || !window.decorView.isAttachedToWindow) return null
        var context: android.content.Context? = dialog.context
        while (context is android.content.ContextWrapper) {
            if (context === activity) return dialog
            context = context.baseContext
        }
        return if (dialog.ownerActivity === activity) dialog else null
    }

    fun addRemovalListener(listener: () -> Unit) {
        removalListeners.add(listener)
    }

    fun removeRemovalListener(listener: () -> Unit) {
        removalListeners.remove(listener)
    }

    /** Keep the previous screen until the visible player TextureView has rendered its first frame. */
    fun holdForPlayer() {
        if (!holdingPlayer) {
            generation++
            val token = generation
            // Fallback when capturing failed and the site dialog itself remains visible.
            handler.postDelayed({
                if (holdingPlayer && generation == token) remove()
            }, PLAYER_MAX_MS)
        }
        holdingPlayer = true
        if (view != null) preparePlayerView()
        max = SystemClock.uptimeMillis() + PLAYER_MAX_MS
        isReady = { false }
        min = 0L
    }

    private fun preparePlayerView() {
        val image = view ?: return
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.setBackgroundColor(android.graphics.Color.BLACK)
    }

    /** The next card is drawn at once, with what is already known */
    fun openDirectly() {
        isDirect = true
    }

    fun cancelDirect() {
        isDirect = false
    }

    fun takeDirect(): Boolean {
        val direct = isDirect
        isDirect = false
        return direct
    }

    val isShown get() = view != null

    /** @param then Always called, with null if there is no picture. Not at all if something else is
     * about to open. */
    fun take(activity: Activity, root: View, then: (Bitmap?) -> Unit) {
        if (isTaking) return
        return take(activity, root, false, then)
    }

    fun take(activity: Activity, root: View, forPlayer: Boolean, then: (Bitmap?) -> Unit) {
        if (isTaking) return
        if (!isLayout(PHONE) || root.width <= 0 || root.height <= 0) return then(null)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return then(if (forPlayer) drawVisible(activity, root) else null)
        }

        isTaking = true
        var isDone = false
        fun done(picture: Bitmap?) {
            if (isDone) return
            isDone = true
            isTaking = false
            then(picture ?: if (forPlayer) drawVisible(activity, root) else null)
        }
        try {
            val dialog = visibleDialog(activity)
            val window = dialog?.window ?: activity.window
            val picture = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            picture.density = root.resources.displayMetrics.densityDpi
            val source = if (dialog != null) {
                val rootOnScreen = IntArray(2).also { root.getLocationOnScreen(it) }
                val dialogOnScreen = IntArray(2).also { window.decorView.getLocationOnScreen(it) }
                val decor = window.decorView
                Rect(
                    rootOnScreen[0] - dialogOnScreen[0],
                    rootOnScreen[1] - dialogOnScreen[1],
                    rootOnScreen[0] - dialogOnScreen[0] + root.width,
                    rootOnScreen[1] - dialogOnScreen[1] + root.height,
                ).apply {
                    if (!intersect(0, 0, decor.width, decor.height)) {
                        set(0, 0, decor.width, decor.height)
                    }
                }
            } else {
                val place = IntArray(2).also { root.getLocationInWindow(it) }
                Rect(place[0], place[1], place[0] + root.width, place[1] + root.height)
            }
            PixelCopy.request(
                window, source, picture,
                { result -> done(picture.takeIf { result == PixelCopy.SUCCESS }) }, handler
            )
            handler.postDelayed({ done(null) }, COPY_MS)
        } catch (t: Throwable) {
            logError(t)
            done(null)
        }
    }

    private fun drawVisible(activity: Activity, root: View): Bitmap? = try {
        val source = visibleDialog(activity)?.window?.decorView ?: root
        val w = if (source.width > 0) source.width else root.width
        val h = if (source.height > 0) source.height else root.height
        if (w <= 0 || h <= 0) null else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.density = root.resources.displayMetrics.densityDpi
                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawColor(android.graphics.Color.BLACK)
                source.draw(canvas)
            }
        }
    } catch (t: Throwable) {
        logError(t)
        null
    }

    fun show(root: ViewGroup, picture: Bitmap) = show(root, picture, forPlayer = false)

    private fun show(root: ViewGroup, picture: Bitmap, forPlayer: Boolean) {
        if (forPlayer) removeViewOnly() else remove()
        // The phone was turned
        if (!forPlayer && (picture.width != root.width || picture.height != root.height)) return
        val image = ImageView(root.context).apply {
            scaleType = ImageView.ScaleType.MATRIX
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageBitmap(picture)
        }
        root.addView(
            image, minOf(1, root.childCount), FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        view = image
        start = SystemClock.uptimeMillis()
        min = start + MIN_MS
        max = start + MAX_MS
        calmFrames = 0
        isReady = null
        holdingPlayer = forPlayer
        if (forPlayer) {
            generation++
            preparePlayerView()
            isReady = { false }
            max = start + PLAYER_MAX_MS
        }
        Choreographer.getInstance().postFrameCallback(check)
    }

    /** Show a captured screen for a player, even if rotation happened during the capture. */
    fun showForPlayer(root: ViewGroup, picture: Bitmap) {
        show(root, picture, forPlayer = true)
    }

    /** The picture stays until the page below it is ready, but never much longer than [millis]
     * @return False if there is none */
    fun waitFor(millis: Long, isAnimated: Boolean, isReady: () -> Boolean): Boolean {
        if (holdingPlayer) return true
        if (view == null) return false
        this.isReady = isReady
        min = start + if (isAnimated) OPEN_MIN_MS else 0
        max = SystemClock.uptimeMillis() + millis
        return true
    }

    private val check = object : Choreographer.FrameCallback {
        override fun doFrame(time: Long) {
            if (view == null) return
            val now = SystemClock.uptimeMillis()
            val isCalm = now >= min && isReady?.invoke() != false && !Covers.isWaiting()
            calmFrames = if (isCalm) calmFrames + 1 else 0
            // What has changed in this frame is only drawn after it
            if (calmFrames > 2 || now >= max) remove()
            else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun remove() {
        val wasHolding = holdingPlayer
        holdingPlayer = false
        removeViewOnly()
        if (wasHolding || removalListeners.isNotEmpty()) {
            val listeners = removalListeners.toList()
            removalListeners.clear()
            listeners.forEach { it() }
        }
    }

    private fun removeViewOnly() {
        val old = view ?: return
        view = null
        isReady = null
        Choreographer.getInstance().removeFrameCallback(check)
        (old.parent as? ViewGroup)?.removeView(old)
        old.setImageDrawable(null)
    }
}
