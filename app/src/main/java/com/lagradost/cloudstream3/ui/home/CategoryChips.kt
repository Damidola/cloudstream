
package com.lagradost.cloudstream3.ui.home

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

internal fun Context.chipDp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

internal const val CHIP_GAP_DP = 2

/** Sequential rows, so the chosen order of the categories stays as it is */
internal fun packChipRows(widths: List<Int>, available: Int, gap: Int): List<List<Int>> {
    val rows = ArrayList<List<Int>>()
    var row = ArrayList<Int>()
    var width = 0
    widths.forEachIndexed { index, value ->
        val chip = minOf(value, available)
        if (row.isNotEmpty() && width + gap + chip > available) {
            rows += row
            row = ArrayList()
            width = 0
        }
        width += (if (row.isEmpty()) 0 else gap) + chip
        row += index
    }
    if (row.isNotEmpty()) rows += row
    return rows
}

/** Rows of compact chips that together take the whole width */
internal class CategoryFlow @JvmOverloads constructor(
    context: Context, attrs: android.util.AttributeSet? = null
) : ViewGroup(context, attrs) {
    private val gap = context.chipDp(CHIP_GAP_DP)
    private var rows: List<List<View>> = emptyList()

    init {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = max(0, MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
        val children = ArrayList<View>(childCount)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!child.isVisible) continue
            (child as? CategoryChip)?.fitWords(available)
            child.measure(
                MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            children += child
        }
        val packed = packChipRows(children.map { it.measuredWidth }, available, gap)
        var height = 0
        rows = packed.map { indices -> indices.map { children[it] } }
        rows.forEachIndexed { index, row ->
            val widths = row.map { it.measuredWidth }
            val natural = widths.sum()
            val extra = max(0, available - natural - gap * (row.size - 1))
            val lineHeight = row.maxOf { it.measuredHeight }
            var before = 0
            var cumulative = 0
            row.forEachIndexed { position, child ->
                cumulative += widths[position]
                val after = if (natural > 0) (extra.toLong() * cumulative / natural).toInt()
                    else extra * (position + 1) / row.size
                val width = widths[position] + after - before
                before = after
                child.measure(
                    MeasureSpec.makeMeasureSpec(minOf(width, available), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(lineHeight, MeasureSpec.EXACTLY)
                )
            }
            height += lineHeight + if (index > 0) gap else 0
        }
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            resolveSize(height + paddingTop + paddingBottom, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var y = paddingTop
        for (row in rows) {
            var x = 0
            var lineHeight = 0
            for (child in row) {
                val left = if (rtl) r - l - paddingRight - x - child.measuredWidth else paddingLeft + x
                child.layout(left, y, left + child.measuredWidth, y + child.measuredHeight)
                x += child.measuredWidth + gap
                lineHeight = max(lineHeight, child.measuredHeight)
            }
            y += lineHeight + gap
        }
    }

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams =
        LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}

internal class CategoryChip(context: Context) : AppCompatTextView(context) {
    companion object {
        private fun color(context: Context, attr: Int): Int {
            var result = 0
            context.withStyledAttributes(attrs = intArrayOf(attr)) { result = getColor(0, 0) }
            return result
        }
    }

    private val primary = color(context, androidx.appcompat.R.attr.colorPrimary)
    private val normalText = color(context, R.attr.textColor)
    private val normalCount = color(context, R.attr.grayTextColor)
    private val normalBackground = run {
        val bg = color(context, R.attr.boxItemBackground)
        if (ColorUtils.calculateLuminance(bg) < 0.01)
            ColorUtils.setAlphaComponent(normalText, 28)
        else bg
    }
    private val selectedText =
        if (ColorUtils.calculateLuminance(primary) > 0.45) Color.BLACK else Color.WHITE
    private val baseSize = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics
    )
    private var label = ""
    private var count = ""
    private var bound = false

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, baseSize)
        typeface = Typeface.DEFAULT
        includeFontPadding = false
        gravity = Gravity.CENTER
        minHeight = context.chipDp(22)
        setPadding(context.chipDp(6), context.chipDp(2), context.chipDp(6), context.chipDp(2))
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        isClickable = true
        isFocusable = true
        stateListAnimator = null
    }

    fun content(name: String, count: String): SpannableStringBuilder {
        val text = SpannableStringBuilder(name)
        if (count.isNotEmpty()) {
            text.append("\u00A0 ")
            val start = text.length
            text.append(count.replace(' ', '\u00A0'))
            text.setSpan(
                AbsoluteSizeSpan(
                    TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics
                    ).toInt()
                ), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            val countColor = if (isSelected)
                ColorUtils.setAlphaComponent(selectedText, 185)
            else normalCount
            text.setSpan(ForegroundColorSpan(countColor), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return text
    }

    private var triState = 0

    fun bind(name: String, count: String, selected: Boolean) {
        bindState(name, count, if (selected) 1 else 0)
    }

    /** 0 = neutral, 1 = included (accent), 2 = blocked/excluded (red) */
    fun bindState(name: String, count: String, state: Int) {
        val selected = state == 1
        val blocked = state == 2
        if (bound && label == name && this.count == count && triState == state) return
        bound = true
        label = name
        this.count = count
        triState = state
        isSelected = selected
        setTextSize(TypedValue.COMPLEX_UNIT_PX, baseSize)
        val displayName = if (blocked) "✕ $name" else name
        val fg = when {
            blocked -> android.graphics.Color.WHITE
            selected -> selectedText
            else -> normalText
        }
        val bg = when {
            blocked -> 0xFFC62828.toInt()
            selected -> primary
            else -> normalBackground
        }
        val stroke = when {
            blocked -> 0xFFEF5350.toInt()
            selected -> primary
            else -> ColorUtils.setAlphaComponent(normalText, 35)
        }
        setTextColor(fg)
        text = content(displayName, count)
        val shape = GradientDrawable().apply {
            cornerRadius = context.chipDp(11).toFloat()
            setColor(bg)
            setStroke(max(1, context.chipDp(1)), stroke)
        }
        background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 40)), shape, null
        )
        contentDescription = if (count.isEmpty()) displayName else displayName + ", " + count
    }

    fun preferredWidth(name: String, count: String): Int {
        val probe = TextPaint(paint)
        probe.textSize = baseSize
        val wasSelected = isSelected
        isSelected = false
        val value = content(name, count)
        isSelected = wasSelected
        return ceil(Layout.getDesiredWidth(value, probe)).toInt() + paddingLeft + paddingRight + 1
    }

    /** Only a single word wider than the whole screen has to become smaller */
    fun fitWords(available: Int) {
        val room = available - paddingLeft - paddingRight
        if (room <= 0) return
        val probe = TextPaint(paint)
        probe.textSize = baseSize
        var size = baseSize
        val words = (label + " " + count).split(CHIP_WS_REGEX)
        var widest = 0f
        for (word in words) widest = max(widest, probe.measureText(word))
        if (widest > room) size = baseSize * room / widest * 0.98f
        if (abs(textSize - size) > 0.1f) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
    }

    @Suppress("DEPRECATION")
    private fun setCheckedInfo(info: AccessibilityNodeInfo, checked: Boolean) {
        info.isChecked = checked
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.CheckBox::class.java.name
        info.isCheckable = true
        @Suppress("DEPRECATION")
        val checked = isSelected
        setCheckedInfo(info, checked)
    }
}

private val CHIP_WS_REGEX = Regex("\\s+")

internal fun showGenreChips(
    activity: Activity,
    title: CharSequence,
    genres: List<String>,
    checked: BooleanArray,
    onSave: () -> Unit,
) {
    val flow = CategoryFlow(activity)
    val pad = activity.chipDp(8)
    flow.setPadding(pad, activity.chipDp(6), pad, activity.chipDp(4))
    genres.forEachIndexed { index, name ->
        val chip = CategoryChip(activity)
        chip.bind(name, "", checked[index])
        chip.setOnClickListener {
            checked[index] = !checked[index]
            chip.bind(name, "", checked[index])
        }
        flow.addView(chip)
    }
    val scroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = true
        addView(flow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }
    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
        .setTitle(title)
        .setView(scroll)
        .setPositiveButton(android.R.string.ok) { _, _ -> onSave() }
        .show()
}

/** 3-state chip dialog: 0 = neutral -> 1st tap = included (accent) -> 2nd tap = blocked (red) -> 3rd tap = neutral */
internal fun showGenreChipsTriState(
    activity: Activity,
    title: CharSequence,
    genres: List<String>,
    states: IntArray,
    onSave: () -> Unit,
) {
    val flow = CategoryFlow(activity)
    val pad = activity.chipDp(8)
    flow.setPadding(pad, activity.chipDp(6), pad, activity.chipDp(4))
    genres.forEachIndexed { index, name ->
        val chip = CategoryChip(activity)
        chip.bindState(name, "", states[index])
        chip.setOnClickListener {
            states[index] = (states[index] + 1) % 3
            chip.bindState(name, "", states[index])
        }
        flow.addView(chip)
    }
    val scroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = true
        addView(flow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }
    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
        .setTitle(title)
        .setView(scroll)
        .setPositiveButton(android.R.string.ok) { _, _ -> onSave() }
        .show()
}
