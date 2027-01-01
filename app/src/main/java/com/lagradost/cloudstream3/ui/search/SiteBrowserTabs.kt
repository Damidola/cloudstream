package com.lagradost.cloudstream3.ui.search

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt


internal object SiteBrowserTabColors {
    const val ACTIVE_TEXT: Int = 0xFFFFFFFF.toInt()
    const val INACTIVE_TEXT: Int = 0xFFC0C0C8.toInt()
    const val RICH_AMBER_PILL: Int = 0xFFA66308.toInt()

    /**
     * Ensures the active category pill ALWAYS has strong contrast with pure WHITE text
     * so category titles never switch to black or blink dark during swipes.
     */
    fun activePillBackground(accent: Int): Int {
        val opaque = accent or (0xFF shl 24)
        val r = (opaque ushr 16) and 0xFF
        val g = (opaque ushr 8) and 0xFF
        val b = opaque and 0xFF
        // Relative luminance approximation (Rec. 709)
        val luma = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
        if (luma <= 0.34) return opaque
        // Bright yellow/gold/warm accents get a rich amber pill with crisp contrast for white text
        if (r >= 180 && g >= 120 && b <= 130) return RICH_AMBER_PILL
        // Other bright accents are darkened by 45% to keep white text clearly readable
        val dr = (r * 0.55).roundToInt().coerceIn(0, 255)
        val dg = (g * 0.55).roundToInt().coerceIn(0, 255)
        val db = (b * 0.55).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (dr shl 16) or (dg shl 8) or db
    }
}

internal object SiteBrowserMotion {
    data class Position(val first: Int, val second: Int, val fraction: Float)
    data class PageDepth(val distance: Float, val alpha: Float, val scale: Float, val offset: Float)

    fun lerp(a: Float, b: Float, fraction: Float): Float = a + (b - a) * fraction.coerceIn(0f, 1f)

    fun position(position: Int, offset: Float, count: Int): Position {
        if (count <= 0) return Position(0, 0, 0f)
        if (position >= count - 1) return Position(count - 1, count - 1, 0f)
        val first = position.coerceAtLeast(0)
        val fraction = if (offset.isFinite()) offset.coerceIn(0f, 1f) else 0f
        return Position(first, minOf(first + 1, count - 1), fraction)
    }

    fun position(value: Float, count: Int): Position {
        val safe = if (value.isFinite()) value else 0f
        val first = floor(safe).toInt()
        return position(first, safe - first, count)
    }

    fun activation(index: Int, position: Position): Float = when {
        index == position.first && index == position.second -> 1f
        index == position.first -> 1f - position.fraction
        index == position.second -> position.fraction
        else -> 0f
    }

    fun centeredScroll(left: Float, width: Float, viewport: Int, content: Int): Int {
        if (viewport <= 0) return 0
        return (left + width / 2f - viewport / 2f).roundToInt()
            .coerceIn(0, maxOf(0, content - viewport))
    }

    fun interpolatedScroll(
        firstLeft: Float, firstWidth: Float,
        secondLeft: Float, secondWidth: Float,
        fraction: Float, viewport: Int, content: Int,
    ): Int {
        val a = centeredScroll(firstLeft, firstWidth, viewport, content)
        val b = centeredScroll(secondLeft, secondWidth, viewport, content)
        return lerp(a.toFloat(), b.toFloat(), fraction).roundToInt()
    }

    fun depth(position: Float): PageDepth {
        val p = if (position.isFinite()) position.coerceIn(-1f, 1f) else 0f
        val d = abs(p)
        return PageDepth(
            distance = d,
            alpha = 1f - 0.15f * d,
            scale = 1f - 0.015f * d,
            offset = p,
        )
    }

    fun tapDuration(distance: Float): Int {
        val d = if (distance.isFinite()) abs(distance) else 1f
        return (280f + 40f * (d.coerceAtLeast(1f) - 1f)).roundToInt().coerceIn(280, 400)
    }
}

internal class SiteBrowserPageTransformer(private val margin: Float) : ViewPager2.PageTransformer {
    override fun transformPage(page: View, position: Float) {
        // Clean 1:1 horizontal slide: no alpha/scale/offset transforms that blink or stutter on the GPU
        if (page.alpha != 1f) page.alpha = 1f
        if (page.scaleX != 1f) page.scaleX = 1f
        if (page.scaleY != 1f) page.scaleY = 1f
        if (page.translationX != 0f) page.translationX = 0f
    }
}

internal fun navigateSiteBrowserTab(pager: ViewPager2, index: Int, visualPosition: Float) {
    if (index !in 0 until (pager.adapter?.itemCount ?: 0)) return
    if (pager.isFakeDragging) return
    val distance = abs(index - visualPosition)
    pager.setCurrentItem(index, true)
    if (!pager.isLaidOut || pager.width <= 0 || distance <= 0.001f || distance > 3f) return
    val inner = pager.getChildAt(0) as? RecyclerView ?: return
    if (inner.hasPendingAdapterUpdates()) return
    val lm = inner.layoutManager ?: return
    // Only replace the native animation when the destination is already laid out.
    val target = lm.findViewByPosition(index) ?: return
    if (target.width <= 0) return
    val easing = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
    val duration = SiteBrowserMotion.tapDuration(distance)
    val scroller = object : LinearSmoothScroller(pager.context) {
        override fun getHorizontalSnapPreference(): Int = SNAP_TO_ANY

        override fun onTargetFound(targetView: View, state: RecyclerView.State, action: Action) {
            val dx = lm.getDecoratedLeft(targetView) - lm.paddingLeft
            action.update(dx, 0, if (dx == 0) 1 else duration, easing)
        }
    }
    scroller.targetPosition = index
    lm.startSmoothScroll(scroller)
    inner.invalidate()
}

/** Draws one accent pill behind the category labels and moves it with the pager. */
internal class SiteBrowserTabStrip(
    context: Context,
    private val accent: Int,
    textColor: Int,
    grayColor: Int,
) : LinearLayout(context) {
    var tabCount = 0
    var visualPosition = 0f
        private set

    private val activeBackground = SiteBrowserTabColors.activePillBackground(accent)
    private val activeText = SiteBrowserTabColors.ACTIVE_TEXT
    private val inactiveText = SiteBrowserTabColors.INACTIVE_TEXT
    private val inactiveBackground = ColorUtils.setAlphaComponent(textColor, 16)
    private val inactiveStroke = ColorUtils.setAlphaComponent(textColor, 24)
    private val indicator = GradientDrawable().apply {
        cornerRadius = 100.toPx.toFloat()
        setColor(activeBackground)
    }
    private val inactivePillDrawable = GradientDrawable().apply {
        cornerRadius = 100.toPx.toFloat()
        setColor(inactiveBackground)
        setStroke(1.toPx.coerceAtLeast(1), inactiveStroke)
    }

    fun decorate(pill: TextView, category: Boolean, selected: Boolean) {
        pill.textSize = 13f
        pill.gravity = android.view.Gravity.CENTER
        pill.includeFontPadding = false
        pill.isSingleLine = true
        pill.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL))
        pill.minHeight = 36.toPx
        pill.setPadding(16.toPx, 8.toPx, 16.toPx, 8.toPx)
        (pill.layoutParams as? LinearLayout.LayoutParams)?.marginEnd = 8.toPx
        if (category) {
            // Category pills are painted by SiteBrowserTabStrip.dispatchDraw so they never mutate
            // child drawable alpha or trigger per-frame invalidate/blink loops while swiping.
            pill.setTextColor(if (selected) activeText else inactiveText)
            if (pill.background != null) pill.background = null
        } else {
            pill.setTextColor(if (selected) activeBackground else inactiveText)
            val pillBackground = (pill.background as? GradientDrawable) ?: GradientDrawable().apply {
                cornerRadius = 100.toPx.toFloat()
            }
            pillBackground.setColor(
                if (selected) ColorUtils.setAlphaComponent(accent, 40) else inactiveBackground
            )
            pillBackground.setStroke(
                1.toPx.coerceAtLeast(1),
                if (selected) ColorUtils.setAlphaComponent(accent, 140) else inactiveStroke
            )
            if (pill.background !== pillBackground) pill.background = pillBackground
        }
        pill.foreground = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(rippleColor, 40)),
            null,
            GradientDrawable().apply {
                cornerRadius = 100.toPx.toFloat()
                setColor(Color.WHITE)
            }
        )
    }

    private val rippleColor = textColor

    fun showPosition(value: Float) {
        val p = SiteBrowserMotion.position(value, tabCount)
        val nextVisual = p.first + p.fraction
        val moved = abs(nextVisual - visualPosition) > 0.0005f
        visualPosition = nextVisual
        val count = minOf(tabCount, childCount)
        for (i in 0 until count) {
            val pill = getChildAt(i) as? TextView ?: continue
            val weight = SiteBrowserMotion.activation(i, p)
            val color = if (weight <= 0.001f) inactiveText else if (weight >= 0.999f) activeText
                else ColorUtils.blendARGB(inactiveText, activeText, weight)
            if (pill.currentTextColor != color) pill.setTextColor(color)
        }
        if (moved) postInvalidateOnAnimation() else invalidate()
    }

    fun scrollTarget(scroll: HorizontalScrollView, value: Float = visualPosition): Int? {
        if (scroll.width <= 0 || tabCount <= 0 || childCount < tabCount) return null
        val p = SiteBrowserMotion.position(value, tabCount)
        val a = getChildAt(p.first) ?: return null
        val b = getChildAt(p.second) ?: return null
        if (a.width <= 0 || b.width <= 0) return null
        return SiteBrowserMotion.interpolatedScroll(
            a.left.toFloat(), a.width.toFloat(),
            b.left.toFloat(), b.width.toFloat(),
            p.fraction, scroll.width, width
        )
    }

    override fun dispatchDraw(canvas: Canvas) {
        val count = minOf(tabCount, childCount)
        for (i in 0 until count) {
            val child = getChildAt(i)
            if (child.width > 0 && child.height > 0) {
                inactivePillDrawable.setBounds(child.left, child.top, child.right, child.bottom)
                inactivePillDrawable.draw(canvas)
            }
        }
        if (count > 0) {
            val p = SiteBrowserMotion.position(visualPosition, count)
            val a = getChildAt(p.first)
            val b = getChildAt(p.second)
            indicator.setBounds(
                SiteBrowserMotion.lerp(a.left.toFloat(), b.left.toFloat(), p.fraction).roundToInt(),
                SiteBrowserMotion.lerp(a.top.toFloat(), b.top.toFloat(), p.fraction).roundToInt(),
                SiteBrowserMotion.lerp(a.right.toFloat(), b.right.toFloat(), p.fraction).roundToInt(),
                SiteBrowserMotion.lerp(a.bottom.toFloat(), b.bottom.toFloat(), p.fraction).roundToInt(),
            )
            indicator.draw(canvas)
        }
        super.dispatchDraw(canvas)
    }
}

internal class SiteBrowserTabScroll(context: Context) : HorizontalScrollView(context) {
    private val easing = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private var centerAnimator: android.animation.ValueAnimator? = null

    fun stopCentering() {
        centerAnimator?.cancel()
        centerAnimator = null
    }

    fun centerAt(x: Int, animate: Boolean) {
        stopCentering()
        if (!animate) {
            scrollTo(x, 0)
            return
        }
        if (scrollX == x) return
        centerAnimator = android.animation.ValueAnimator.ofInt(scrollX, x).apply {
            duration = 260L
            interpolator = easing
            addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
            start()
        }
    }

    // Centering is controlled by the pager; tapping a partially faded tab must not jump the strip.
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: android.graphics.Rect): Int = 0

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) stopCentering()
        return super.dispatchTouchEvent(ev)
    }
}

internal object SiteBrowserLoading {
    internal const val BATCH_SIZE = 12
    /** Stop a broken source that repeatedly returns the same page while claiming there is more. */
    internal const val MAX_UNCHANGED_PAGES = 3

    fun requiredNew(visibleCount: Int, initial: Boolean): Int =
        if (initial && visibleCount < BATCH_SIZE) BATCH_SIZE - visibleCount.coerceAtLeast(0)
        else BATCH_SIZE

    fun newCount(urls: List<String>, before: Set<String>): Int =
        urls.asSequence().filter { it !in before }.distinct().count()

    fun shouldLoadMore(lastVisible: Int, itemCount: Int, columns: Int): Boolean =
        lastVisible >= 0 && itemCount > 0 &&
            lastVisible >= itemCount - (columns * 5).coerceAtLeast(14)

    /** Pages fetched per batch at most while collecting filtered videos. */
    const val MAX_PAGES_PER_BATCH = 4

    /** Neighbours warmed first: next, previous, then the one after next. */
    fun neighborTabs(current: Int, count: Int): List<Int> =
        listOf(current + 1, current - 1, current + 2).filter { it in 0 until count }.distinct()

    fun preloadOrder(current: Int, count: Int): List<Int> {
        val result = ArrayList<Int>()
        for (n in neighborTabs(current, count)) if (n !in result) result.add(n)
        for (i in 0 until count) if (i != current && i !in result) result.add(i)
        return result.filter { it != current }
    }
}
