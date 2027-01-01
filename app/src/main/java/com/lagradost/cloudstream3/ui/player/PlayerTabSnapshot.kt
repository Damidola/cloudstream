package com.lagradost.cloudstream3.ui.player

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import com.lagradost.cloudstream3.R

/**
 * Keeps the picture of a paused regular phone player on screen while bottom tabs change
 * underneath it, so switching to TikTok never flashes Home and coming back to the origin tab
 * shows the video on the very first frame instead of Home for a moment.
 */
object PlayerTabSnapshot {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var picture: Bitmap? = null
    private var overlay: ImageView? = null
    private var originTabId: Int? = null
    private var token = 0

    private const val MAX_HOLD_MS = 2_500L

    val hasPicture: Boolean get() = picture != null
    val isShowing: Boolean get() = overlay != null

    /** Pure decision: keep the held picture only while the preserved session belongs to [tabId]. */
    fun shouldCoverReturn(tabId: Int, preservedOriginTabId: Int?, hasPicture: Boolean): Boolean =
        hasPicture && preservedOriginTabId != null && preservedOriginTabId == tabId

    /** Draws [source] and every TextureView inside it at 0.5x RGB_565 (~8x less RAM than full ARGB_8888). */
    fun capture(source: View): Bitmap? {
        if (source.width <= 0 || source.height <= 0) return null
        return try {
            val scale = 0.5f
            val targetW = (source.width * scale).toInt().coerceAtLeast(1)
            val targetH = (source.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.BLACK)
            canvas.save()
            canvas.scale(scale, scale)
            source.draw(canvas)
            val textures = ArrayList<TextureView>()
            collectTextures(source, textures)
            val base = IntArray(2).also { source.getLocationInWindow(it) }
            for (texture in textures) {
                if (!texture.isShown || !texture.isAvailable || texture.width <= 0 || texture.height <= 0) continue
                val texW = (texture.width * scale).toInt().coerceAtLeast(1)
                val texH = (texture.height * scale).toInt().coerceAtLeast(1)
                val frame = runCatching { texture.getBitmap(texW, texH) }.getOrNull() ?: continue
                val at = IntArray(2).also { texture.getLocationInWindow(it) }
                val left = (at[0] - base[0]).toFloat()
                val top = (at[1] - base[1]).toFloat()
                canvas.save()
                canvas.translate(left, top)
                canvas.concat(texture.getTransform(null))
                canvas.drawBitmap(
                    frame,
                    null,
                    android.graphics.RectF(0f, 0f, texture.width.toFloat(), texture.height.toFloat()),
                    null
                )
                canvas.restore()
                frame.recycle()
            }
            canvas.restore()
            bitmap
        } catch (_: Throwable) {
            null
        }
    }

    private fun collectTextures(view: View, out: MutableList<TextureView>) {
        if (view is TextureView) {
            out.add(view)
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collectTextures(view.getChildAt(i), out)
        }
    }

    /** Called right before the player is popped for a tab switch. */
    fun holdLeavingPlayer(activity: Activity, originTab: Int?) {
        clear()
        val host = activity.findViewById<ViewGroup>(R.id.nav_host_fragment) ?: return
        val shot = capture(host) ?: return
        picture = shot
        originTabId = originTab
        show(activity, shot)
    }

    /** Called before the origin tab is opened again while its paused video is preserved. */
    fun coverReturn(activity: Activity, destinationTab: Int): Boolean {
        val shot = picture ?: return false
        if (originTabId != destinationTab) return false
        show(activity, shot)
        return overlay != null
    }

    private fun show(activity: Activity, shot: Bitmap) {
        removeOverlayOnly()
        val root = activity.findViewById<FrameLayout>(R.id.homeRoot) ?: return
        val host = activity.findViewById<View>(R.id.nav_host_fragment)
        val image = ImageView(activity).apply {
            setImageBitmap(shot)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (host != null && host.height > 0) host.height else ViewGroup.LayoutParams.MATCH_PARENT
        )
        if (host != null) {
            val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
            val hostAt = IntArray(2).also { host.getLocationInWindow(it) }
            params.topMargin = (hostAt[1] - rootAt[1]).coerceAtLeast(0)
        }
        root.addView(image, params)
        overlay = image
        val mine = ++token
        handler.postDelayed({ if (token == mine) removeOverlayOnly() }, MAX_HOLD_MS)
    }

    /** Removes the held picture after [frames] drawn frames, once what is underneath is on screen. */
    fun releaseAfterFrames(frames: Int = 2) {
        if (overlay == null) return
        val mine = token
        fun step(left: Int) {
            val view = overlay ?: return
            if (token != mine) return
            if (left <= 0) {
                removeOverlayOnly()
                return
            }
            view.postOnAnimation { step(left - 1) }
        }
        step(frames)
    }

    private fun removeOverlayOnly() {
        overlay?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
        overlay = null
    }

    /** Drops the picture completely (player closed, or nothing preserved any more). */
    fun clear() {
        token++
        removeOverlayOnly()
        picture = null
        originTabId = null
    }
}
