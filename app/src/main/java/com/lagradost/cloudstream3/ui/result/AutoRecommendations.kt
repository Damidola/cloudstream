package com.lagradost.cloudstream3.ui.result

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.utils.PlusSettings
import kotlin.math.ceil

/** Counts the recommendation tiles that fit on the screen when a video page opens. */
internal object AutoRecommendations {
    private data class Geometry(
        val above: Int,
        val viewport: Int,
        val width: Int,
        val orientation: Int,
        val columns: Int,
        val tileHeight: Int,
    )

    @Volatile
    private var geometry: Geometry? = null

    fun visible(viewport: Float, above: Float, tileHeight: Float, columns: Int): Int {
        if (tileHeight <= 0f || columns <= 0) return 4
        val available = viewport - above
        if (available <= 0f) return columns.coerceIn(1, 50)
        val rows = ceil((available / tileHeight).toDouble()).toInt()
        return (rows * columns).coerceIn(1, 50)
    }

    fun count(context: Context): Int {
        val config = context.resources.configuration
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val font = config.fontScale.coerceAtLeast(1f)
        val columns = PlusSettings.relatedColumns
        val measured = geometry?.takeIf { it.orientation == config.orientation }

        val screenWidth =
            if (config.screenWidthDp > 0) config.screenWidthDp * density
            else metrics.widthPixels.toFloat()
        val screenHeight =
            if (config.screenHeightDp > 0) config.screenHeightDp * density
            else metrics.heightPixels.toFloat()

        // Player, title, metadata, play button, tags and the recommendations heading (download is in the top bar)
        val player = if (config.orientation == Configuration.ORIENTATION_LANDSCAPE)
            screenHeight * 0.5f else 200f * density
        val estimatedAbove = player + density * (
            25f + 33f * font + 32f * font + 40f + 10f + 64f * font + 38f * font
        )

        val width = measured?.width?.toFloat() ?: (screenWidth - 16f * density)
        val viewport = measured?.viewport?.toFloat() ?: screenHeight
        val above = measured?.above?.toFloat() ?: estimatedAbove
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val showTitle = prefs.getBoolean("show_title_key", true) &&
            prefs.getBoolean("bottom_title_key", true) && PlusSettings.titleLines > 0
        val lines = minOf(
            PlusSettings.titleLines,
            if (columns == 1) 1 else if (columns == 2) 2 else 3
        )
        val title = if (showTitle) (16f * lines + 4f) * density * font else 0f
        val tileHeight =
            if (measured != null && measured.columns == columns && measured.tileHeight > 0)
                measured.tileHeight.toFloat()
            else width / columns / 1.8f + 4f * density + title
        return visible(viewport, above, tileHeight, columns)
    }

    fun offsetAbove(list: View, scroll: ViewGroup): Int? {
        val content = scroll.getChildAt(0) as? ViewGroup ?: return null
        var offset = 0
        var view = list
        while (view !== content) {
            offset += view.top
            view = view.parent as? View ?: return null
        }
        return offset
    }

    /** Offset of the first tile, also while the recommendations themselves are still hidden */
    fun above(list: View, recommendations: View, scroll: ViewGroup, density: Float, font: Float): Int? {
        if (scroll.height <= 0) return null
        if (recommendations.visibility == View.VISIBLE && list.isLaidOut && list.width > 0) {
            return offsetAbove(list, scroll)
        }
        val parent = recommendations.parent as? ViewGroup ?: return null
        if (!parent.isLaidOut) return null
        val index = parent.indexOfChild(recommendations)
        var bottom = parent.paddingTop
        for (i in index - 1 downTo 0) {
            val child = parent.getChildAt(i)
            if (child.visibility != View.GONE) {
                val margin = (child.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
                bottom = child.bottom + margin
                break
            }
        }
        val parentOffset = offsetAbove(parent, scroll) ?: return null
        return parentOffset + bottom + ((10f + 28f * font) * density).toInt()
    }

    fun tileHeight(list: ViewGroup): Int {
        var height = 0
        for (i in 0 until minOf(list.childCount, PlusSettings.relatedColumns)) {
            val child = list.getChildAt(i)
            val params = child.layoutParams as? ViewGroup.MarginLayoutParams
            height = maxOf(
                height,
                child.height + (params?.topMargin ?: 0) + (params?.bottomMargin ?: 0)
            )
        }
        return height
    }

    fun remember(above: Int, scroll: View, list: ViewGroup, wide: Boolean) {
        if (above <= 0 || scroll.height <= 0 || list.width <= 0) return
        val orientation = scroll.resources.configuration.orientation
        val previous = geometry?.takeIf {
            it.orientation == orientation && it.width == list.width &&
                it.columns == PlusSettings.relatedColumns
        }
        val measured = if (wide) tileHeight(list).takeIf { it > 0 }
            ?: previous?.tileHeight ?: 0 else 0
        geometry = Geometry(
            above, scroll.height, list.width,
            orientation,
            if (wide) PlusSettings.relatedColumns else 0,
            measured,
        )
    }
}
