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

/** Every tab and page is made again when it is opened, and its parts come one after the other. So a
 * picture of how it looked before lies above it until everything is in its place. Only used on the
 * main thread. */
object ScreenPicture {
    /** The parts of a known screen may still change for so long */
    private const val RESTORE_MIN_MS = 450L
    private const val RESTORE_MAX_MS = 1_500L

    /** For screens that do not tell when they are ready */
    private const val RESTORE_MS = 500L
    private const val OTHER_MS = 100L

    /** The animation of a page is over by then */
    private const val OPEN_MIN_MS = 170L

    /** The screen is opened without a picture if it takes longer */
    private const val COPY_MS = 120L
    private const val MAX_PICTURES = 4

    private val handler by lazy { Handler(Looper.getMainLooper()) }

    /** By the id of the screen, the last one is at the end */
    private val pictures = LinkedHashMap<Int, Bitmap>()

    private var view: ImageView? = null
    private var isRestored = false
    private var start = 0L
    private var min = 0L
    private var max = 0L
    private var calmFrames = 0
    private var isReady: (() -> Boolean)? = null

    val isShown get() = view != null

    /** Something else is about to open */
    var isTaking = false
        private set

    /** @param id Of the screen that is left, null if nobody comes back to it like this
     * @param then Always called, with null if there is no picture */
    fun take(activity: Activity, root: View, id: Int?, then: (Bitmap?) -> Unit) {
        if (isTaking) return
        if (id != null) pictures.remove(id)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isLayout(PHONE) ||
            root.width <= 0 || root.height <= 0
        ) return then(null)

        isTaking = true
        var isDone = false
        fun done(picture: Bitmap?) {
            if (isDone) return
            isDone = true
            isTaking = false
            if (picture != null && id != null) {
                pictures[id] = picture
                while (pictures.size > MAX_PICTURES) pictures.remove(pictures.keys.first())
            }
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

    /** Shows how the screen looked when it was left
     * @param height What is below stays visible
     * @return False if there is no picture of it */
    fun restore(root: ViewGroup, id: Int, height: Int = root.height): Boolean =
        show(root, pictures[id] ?: return false, height, isRestored = true)

    /** @param isRestored The screen below looks the same as soon as it is there. Otherwise it is the
     * one before it. */
    fun show(
        root: ViewGroup, picture: Bitmap, height: Int = root.height, isRestored: Boolean = false
    ): Boolean {
        remove()
        // The phone was turned
        if (picture.width != root.width || picture.height != root.height || height <= 0) return false
        val image = ImageView(root.context).apply {
            scaleType = ImageView.ScaleType.MATRIX
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageBitmap(picture)
        }
        root.addView(
            image, minOf(1, root.childCount),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
        )
        view = image
        this.isRestored = isRestored
        start = SystemClock.uptimeMillis()
        min = start + if (isRestored) RESTORE_MS else OTHER_MS
        max = start + RESTORE_MAX_MS
        calmFrames = 0
        isReady = null
        Choreographer.getInstance().postFrameCallback(check)
        return true
    }

    /** The picture stays until the screen below it is ready, but never much longer than [millis]
     * @return False if there is none */
    fun waitFor(millis: Long, isAnimated: Boolean, isReady: () -> Boolean): Boolean {
        if (view == null) return false
        this.isReady = isReady
        min = start + if (isRestored) RESTORE_MIN_MS else if (isAnimated) OPEN_MIN_MS else 0
        max = if (isRestored) start + maxOf(millis, RESTORE_MAX_MS)
        else SystemClock.uptimeMillis() + millis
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

    /** The screen below has to follow the finger */
    fun onTouch() {
        if (isRestored) remove()
    }

    fun remove() {
        val old = view ?: return
        view = null
        isReady = null
        Choreographer.getInstance().removeFrameCallback(check)
        (old.parent as? ViewGroup)?.removeView(old)
        old.setImageDrawable(null)
    }

    /** It looks different the next time */
    fun forget(id: Int) {
        handler.post { pictures.remove(id) }
    }

    fun forgetAll() {
        handler.post { pictures.clear() }
    }
}
