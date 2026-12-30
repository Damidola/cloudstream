package com.lagradost.cloudstream3.ui.library

import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.AutofitRecyclerView
import com.lagradost.cloudstream3.ui.search.cardTitle
import com.lagradost.cloudstream3.ui.search.defaultTitle
import com.lagradost.cloudstream3.ui.search.fullCardTitle
import com.lagradost.cloudstream3.ui.search.setTitle
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.HtmlTextCleaner
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Resizes the views of a library card in place, its picture stays where it is */
internal class LibraryCards(private val list: AutofitRecyclerView) {
    private class TextOriginal(view: TextView) {
        val size = view.textSize
        val start = view.paddingStart
        val top = view.paddingTop
        val end = view.paddingEnd
        val bottom = view.paddingBottom
        val gravity = view.gravity
        val colors: ColorStateList = view.textColors
        val shadowRadius = view.shadowRadius
        val shadowDx = view.shadowDx
        val shadowDy = view.shadowDy
        val shadowColor = view.shadowColor
        val minWidth = view.minWidth
        val maxWidth = view.maxWidth
        val maxLines = view.maxLines
    }

    private class Originals {
        val texts = HashMap<Int, TextOriginal>()
    }

    private val originals = WeakHashMap<View, Originals>()

    private val custom: Boolean
        get() = isLayout(PHONE) && PlusSettings.libraryColumns in 1..6

    val columns: Int get() = list.spanCount.coerceAtLeast(1)

    private val single: Boolean get() = isLayout(PHONE) && columns == 1 && custom

    val coverWidth: Int
        get() {
            val width = list.itemWidth
            if (!single || width <= 0) return width
            val metrics = list.resources.displayMetrics
            val screenHeight = metrics.heightPixels
            // One card becomes a row: a big cover and the whole title beside it
            val wanted = (width * 0.58f).roundToInt()
            val highest = (screenHeight * 0.62f * 0.68f).roundToInt()
            return minOf(wanted, highest).coerceAtLeast(1)
        }

    val coverHeight: Int get() = (coverWidth / 0.68).roundToInt()

    private val badgeIds = intArrayOf(
        R.id.text_quality, R.id.text_is_dub, R.id.text_is_sub, R.id.text_rating,
        R.id.text_duration, R.id.text_flag, R.id.episode_text
    )

    fun apply(view: View, item: SearchResponse) {
        val image = view.findViewById<ImageView>(R.id.imageView) ?: return
        val height = coverHeight
        val imageParams = image.layoutParams
        if (imageParams.height != height || imageParams.width != ViewGroup.LayoutParams.MATCH_PARENT) {
            image.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
        }
        if (!isLayout(PHONE)) return
        val root = view as? LinearLayout ?: return

        // Keep the previous appearance until the user chooses another size
        if (!custom && !originals.containsKey(view)) return

        val card = view.findViewById<FrameLayout>(R.id.background_card) ?: return
        val title = view.findViewById<TextView>(R.id.imageText)
        val holder: View = if (card.parent === root) card else (card.parent as? View ?: return)
        val saved = originals.getOrPut(view) { Originals() }
        val density = view.resources.displayMetrics.density
        fun dp(value: Float) = (value * density).roundToInt()

        // The default look depends on the width of the card, so that landscape stays readable too
        val widthDp = coverWidth / density
        val isCustom = custom
        val single = this.single
        val titleSize: Float? = when {
            !isCustom -> null
            single -> 17f
            widthDp >= 150f -> 14f
            widthDp >= 105f -> null
            widthDp >= 80f -> 11f
            widthDp >= 65f -> 10f
            else -> 9f
        }
        val small = when {
            !isCustom -> 1f
            widthDp >= 105f || single -> 1f
            widthDp >= 80f -> 0.85f
            widthDp >= 65f -> 0.72f
            else -> 0.62f
        }

        val orientation = if (single) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (root.orientation != orientation) root.orientation = orientation
        root.gravity = if (single) Gravity.CENTER_VERTICAL else Gravity.START or Gravity.TOP
        val rootPadding = if (single) dp(4f) else 0
        if (root.paddingTop != rootPadding || root.paddingBottom != rootPadding)
            root.setPadding(root.paddingLeft, rootPadding, root.paddingRight, rootPadding)

        (holder.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
            val wanted = if (single) coverWidth else ViewGroup.LayoutParams.MATCH_PARENT
            if (params.width != wanted) {
                params.width = wanted
                holder.layoutParams = params
            }
        }
        (card.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
            val margin = dp(if (single) 4f else if (small < 0.8f) 1f else 2f)
            if (params.leftMargin != margin || params.topMargin != margin) {
                params.setMargins(margin, margin, margin, margin)
                card.layoutParams = params
            }
        }

        if (title != null) {
            val original = saved.texts.getOrPut(R.id.imageText) { TextOriginal(title) }
            // With titles over the picture, the row shows its title beside the picture
            val overlay = holder === card
            if (overlay) {
                val bottom = view.findViewById<View>(R.id.episode_text)?.parent as? ViewGroup
                if (single && title.parent !== root) {
                    (title.parent as? ViewGroup)?.removeView(title)
                    root.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                } else if (!single && title.parent === root && bottom != null) {
                    root.removeView(title)
                    bottom.addView(title, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { gravity = Gravity.BOTTOM })
                }
                view.findViewById<View>(R.id.title_shadow)?.alpha = if (single) 0f else 1f
                if (single) {
                    title.setTextColor(view.context.colorFromAttribute(R.attr.textColor))
                    title.setShadowLayer(0f, 0f, 0f, 0)
                } else {
                    title.setTextColor(original.colors)
                    title.setShadowLayer(
                        original.shadowRadius, original.shadowDx, original.shadowDy, original.shadowColor
                    )
                }
            }

            (title.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                val wanted = if (single) 0 else ViewGroup.LayoutParams.MATCH_PARENT
                val weight = if (single) 1f else 0f
                if (params.width != wanted || params.weight != weight) {
                    params.width = wanted
                    params.weight = weight
                    title.layoutParams = params
                }
            }
            val size = if (titleSize != null) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, titleSize, view.resources.displayMetrics
            ) else original.size
            setSize(title, size)
            title.gravity = if (single) Gravity.START or Gravity.CENTER_VERTICAL else original.gravity

            val lines = PlusSettings.titleLines.coerceAtLeast(1)
            val maxLines = when {
                single && PlusSettings.titleLines > 0 -> maxOf(lines, 8)
                else -> lines
            }
            if (title.maxLines != maxLines) title.maxLines = maxLines

            if (single) {
                val name = fullCardTitle(item)
                setFullTitle(title, name)
                setPadding(title, dp(12f), dp(4f), dp(8f), dp(4f))
            } else {
                title.setTitle(cardTitle(item))
                val side = (original.start * small).roundToInt().let {
                    if (small < 0.8f) minOf(it, dp(2f)) else it
                }
                val sideEnd = (original.end * small).roundToInt().let {
                    if (small < 0.8f) minOf(it, dp(2f)) else it
                }
                setPadding(title, side, original.top, sideEnd, original.bottom)
            }
        }

        for (id in badgeIds) {
            val badge = view.findViewById<TextView>(id) ?: continue
            val original = saved.texts.getOrPut(id) { TextOriginal(badge) }
            val scale = if (id == R.id.text_flag && small < 1f) maxOf(small, 0.7f) else small
            setSize(badge, original.size * scale)
            setPadding(
                badge,
                (original.start * scale).roundToInt(),
                (original.top * scale).roundToInt(),
                (original.end * scale).roundToInt(),
                (original.bottom * scale).roundToInt()
            )
            val minWidth = (original.minWidth * scale).roundToInt()
            if (badge.minWidth != minWidth) badge.minWidth = minWidth
            if (small < 1f) {
                badge.maxWidth = (coverWidth - dp(2f)).coerceAtLeast(1)
                if (badge.maxLines != 1) badge.maxLines = 1
            } else {
                if (badge.maxWidth != original.maxWidth) badge.maxWidth = original.maxWidth
            }
        }

        view.findViewById<View>(R.id.card_menu)?.let { menu ->
            (menu.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                val size = (38 * density * maxOf(small, 0.63f)).toInt()
                val padding = (9 * density * maxOf(small, 0.63f)).toInt()
                val top = if (small < 1f) (24 * density * small).toInt() else (24 * density).toInt()
                if (params.width != size || params.topMargin != top) {
                    params.width = size
                    params.height = size
                    params.topMargin = top
                    menu.layoutParams = params
                }
                if (menu.paddingLeft != padding) menu.setPadding(padding, padding, padding, padding)
            }
        }

    }

    private fun setFullTitle(title: TextView, name: String) {
        title.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_FULL
        val clean = HtmlTextCleaner.title(name, defaultTitle())
        val locale = com.lagradost.cloudstream3.ui.search.titleLocale(clean)
        if (title.textLocale != locale) title.textLocale = locale
        if (title.text.toString() != clean) title.text = clean
    }

    private fun setSize(view: TextView, pixels: Float) {
        if (abs(view.textSize - pixels) > 0.1f)
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, pixels)
    }

    private fun setPadding(view: View, start: Int, top: Int, end: Int, bottom: Int) {
        if (view.paddingStart != start || view.paddingTop != top ||
            view.paddingEnd != end || view.paddingBottom != bottom
        ) view.setPaddingRelative(start, top, end, bottom)
    }
}
