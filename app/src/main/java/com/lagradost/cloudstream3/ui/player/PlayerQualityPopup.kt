package com.lagradost.cloudstream3.ui.player

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.toPx

data class PlayerQualityEntry(
    val key: String,
    val quality: Int?,
    val source: String,
    val selected: Boolean,
    val auto: Boolean = false,
    val select: () -> Unit,
)

internal object PlayerQualityLabels {
    private val qualityInName = Regex("""(?i)(?<!\d)(144|240|360|480|540|576|720|1080|1440|2160)\s*p(?![a-z])""")

    fun parse(name: String?): Int? =
        name?.let { qualityInName.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    fun fromDimensions(width: Int?, height: Int?): Int? {
        val w = width?.takeIf { it > 0 }
        val h = height?.takeIf { it > 0 }
        return if (w != null && h != null) minOf(w, h) else h ?: w
    }

    fun label(quality: Int): String = when (quality) {
        0 -> "Auto"
        2160 -> "4K"
        else -> "${quality}p"
    }

    fun build(entries: List<PlayerQualityEntry>): List<String> {
        val counts = entries.groupingBy { if (it.auto) "auto" else it.quality }.eachCount()
        val labels = entries.map { entry ->
            val q = entry.quality
            if (entry.auto) {
                if (entries.any { !it.auto && it.quality == 0 } && entry.source.isNotBlank())
                    "Auto · ${entry.source}" else "Auto"
            } else if (q == null) {
                entry.source.ifBlank { "Video" }
            } else if ((counts[q] ?: 0) > 1 && entry.source.isNotBlank()) {
                val base = label(q)
                if (cleanSource(entry.source, q).isBlank()) base
                else "$base · ${cleanSource(entry.source, q)}"
            } else {
                label(q)
            }
        }.toMutableList()

        val seen = HashMap<String, Int>()
        val totals = labels.groupingBy { it }.eachCount()
        for (i in labels.indices) {
            val label = labels[i]
            if ((totals[label] ?: 0) > 1) {
                val n = (seen[label] ?: 0) + 1
                seen[label] = n
                if (n > 1) labels[i] = "$label ($n)"
            }
        }
        val used = HashSet<String>()
        for (i in labels.indices) {
            val original = labels[i]
            var n = 2
            while (!used.add(labels[i])) {
                labels[i] = "$original ($n)"
                n++
            }
        }
        return labels
    }

    private fun cleanSource(source: String, quality: Int): String {
        if (quality <= 0) return source.trim()
        val stripped = source.replace(
            Regex("""(?i)[\[(\s-]*\b(?:${quality}p|${quality})\b[\])\s-]*$"""), ""
        ).trim()
        return stripped
    }
}

/** Compact quality picker anchored directly below the phone player's top gear. */
internal class PlayerQualityPopup(
    private val activity: Activity,
    private val anchor: View,
    private val provide: () -> List<PlayerQualityEntry>,
    private val emptyText: () -> String,
    private val onClosed: () -> Unit,
) {
    private var entries: List<PlayerQualityEntry> = emptyList()
    private var signature: List<String>? = null
    private var popupWidth = 0

    private val grayColor = activity.colorFromAttribute(R.attr.grayTextColor)
    private val textColor = activity.colorFromAttribute(R.attr.textColor)
    private val bgColor = activity.colorFromAttribute(R.attr.primaryGrayBackground)
    private val accent = activity.colorFromAttribute(R.attr.colorPrimary)

    private val rows = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val scroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(rows, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }
    private val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = 12.toPx.toFloat()
            setColor(activity.colorFromAttribute(R.attr.primaryBlackBackground))
            setStroke(1.toPx.coerceAtLeast(1), ColorUtils.setAlphaComponent(grayColor, 115))
        }
        setPadding(6.toPx, 5.toPx, 6.toPx, 6.toPx)
        addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }
    private val popup = PopupWindow(
        root,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        true
    ).apply {
        isOutsideTouchable = true
        elevation = 12.toPx.toFloat()
        animationStyle = 0
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!popup.isShowing) return
            if (!anchor.isShown) {
                dismiss()
                return
            }
            refresh()
            root.postDelayed(this, 400)
        }
    }

    init {
        popup.setOnDismissListener {
            root.removeCallbacks(refreshRunnable)
            onClosed()
        }
    }

    val isShowing: Boolean get() = popup.isShowing

    fun show() {
        if (!anchor.isAttachedToWindow || activity.isFinishing || activity.isDestroyed) return
        render()
        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val xoff = if (rtl) popupWidth - anchor.width else anchor.width - popupWidth
        popup.showAsDropDown(anchor, xoff, 4.toPx, if (rtl) Gravity.RIGHT else Gravity.LEFT)
        val selected = entries.indexOfFirst { it.selected }
        if (selected >= 0) {
            scroll.post {
                rows.getChildAt(selected)?.let { row ->
                    if (row.bottom > scroll.height) scroll.scrollTo(0, row.top)
                }
            }
        }
        root.postDelayed(refreshRunnable, 400)
    }

    fun refresh() {
        if (!popup.isShowing) return
        val next = provide()
        val nextSignature = signatureOf(next)
        if (nextSignature == signature) {
            entries = next
            return
        }
        val scrollY = scroll.scrollY
        render(next)
        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val xoff = if (rtl) popupWidth - anchor.width else anchor.width - popupWidth
        popup.update(anchor, xoff, 4.toPx, popup.width, popup.height)
        scroll.post { scroll.scrollTo(0, scrollY) }
    }

    fun dismiss() {
        root.removeCallbacks(refreshRunnable)
        if (popup.isShowing) popup.dismiss()
    }

    private fun signatureOf(list: List<PlayerQualityEntry>): List<String> =
        if (list.isEmpty()) listOf("empty:" + emptyText())
        else list.map { "${it.key}|${it.quality}|${it.source}|${it.selected}|${it.auto}" }

    private fun render(list: List<PlayerQualityEntry> = provide()) {
        entries = list
        signature = signatureOf(list)
        rows.removeAllViews()
        val labels = PlayerQualityLabels.build(list)

        if (list.isEmpty()) {
            rows.addView(makeRow(emptyText(), false))
        } else {
            list.forEachIndexed { index, entry ->
                val row = makeRow(labels[index], entry.selected)
                row.setOnClickListener {
                    val chosen = entries.firstOrNull { it.key == entry.key }
                    dismiss()
                    if (chosen != null && !chosen.selected) chosen.select()
                }
                rows.addView(row)
            }
        }

        val visible = Rect()
        anchor.getWindowVisibleDisplayFrame(visible)
        val screenWidth = if (visible.width() > 0) visible.width()
            else activity.resources.displayMetrics.widthPixels
        val maxWidth = minOf(300.toPx, (screenWidth - 16.toPx).coerceAtLeast(1))
        val minWidth = minOf(112.toPx, maxWidth)

        var contentWidth = 0
        for (i in 0 until rows.childCount) {
            val child = rows.getChildAt(i)
            child.measure(
                View.MeasureSpec.makeMeasureSpec(
                    (maxWidth - root.paddingLeft - root.paddingRight).coerceAtLeast(1),
                    View.MeasureSpec.AT_MOST
                ),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            contentWidth = maxOf(contentWidth, child.measuredWidth)
        }
        popupWidth = (contentWidth + root.paddingLeft + root.paddingRight)
            .coerceIn(minWidth, maxWidth)

        root.measure(
            View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val bottom = if (visible.height() > 0) visible.bottom
            else activity.resources.displayMetrics.heightPixels
        val available = (bottom - location[1] - anchor.height - 12.toPx).coerceAtLeast(48.toPx)
        popup.width = popupWidth
        popup.height = minOf(root.measuredHeight, available)
    }

    private fun makeRow(label: String, active: Boolean): TextView = TextView(activity).apply {
        text = label
        textSize = 13f
        setTextColor(if (active) textColor else grayColor)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        minHeight = 32.toPx
        setPadding(8.toPx, 5.toPx, 8.toPx, 5.toPx)
        isSelected = active
        background = GradientDrawable().apply {
            cornerRadius = 8.toPx.toFloat()
            setColor(
                if (active) ColorUtils.blendARGB(bgColor, accent, 0.16f)
                else ColorUtils.setAlphaComponent(bgColor, 130)
            )
            if (active) setStroke(1.toPx.coerceAtLeast(1), ColorUtils.setAlphaComponent(accent, 110))
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 2.toPx }
    }
}
