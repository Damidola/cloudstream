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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isLayout(PHONE) ||
            root.width <= 0 || root.height <= 0
        ) return then(null)

        isTaking = true
        var isDone = false
        fun done(picture: Bitmap?) {
            if (isDone) return
            isDone = true
            isTaking = false
            then(picture)
        }
        try {
            val place = IntArray(2).also { root.getLocationInWindow(it) }
            val picture = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            picture.density = root.resources.displayMetrics.densityDpi
            PixelCopy.request(
                activity.window,
                Rect(place[0], place[1], place[0] + root.width, place[1] + root.height), picture,
                { result -> done(picture.takeIf { result == PixelCopy.SUCCESS }) }, handler
            )
            handler.postDelayed({ done(null) }, COPY_MS)
        } catch (t: Throwable) {
            logError(t)
            done(null)
        }
    }

    fun show(root: ViewGroup, picture: Bitmap) {
        remove()
        // The phone was turned
        if (picture.width != root.width || picture.height != root.height) return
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
        Choreographer.getInstance().postFrameCallback(check)
    }

    /** The picture stays until the page below it is ready, but never much longer than [millis]
     * @return False if there is none */
    fun waitFor(millis: Long, isAnimated: Boolean, isReady: () -> Boolean): Boolean {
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
        val old = view ?: return
        view = null
        isReady = null
        Choreographer.getInstance().removeFrameCallback(check)
        (old.parent as? ViewGroup)?.removeView(old)
        old.setImageDrawable(null)
    }
}
