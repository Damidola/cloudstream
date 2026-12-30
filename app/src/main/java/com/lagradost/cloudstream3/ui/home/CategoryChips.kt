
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

/** Rows of compact chips, each as wide as its text */
internal class CategoryFlow(context: Context) : ViewGroup(context) {
    private val gap = context.chipDp(6)

    init {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = max(0, MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
        var x = 0
        var y = 0
        var lineHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!child.isVisible) continue
            (child as? CategoryChip)?.fitWords(available)
            child.measure(
                MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            if (x > 0 && x + gap + child.measuredWidth > available) {
                y += lineHeight + gap
                x = 0
                lineHeight = 0
            }
            x += (if (x > 0) gap else 0) + child.measuredWidth
            lineHeight = max(lineHeight, child.measuredHeight)
        }
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            resolveSize(y + lineHeight + paddingTop + paddingBottom, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val available = r - l - paddingLeft - paddingRight
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var x = 0
        var y = paddingTop
        var lineHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!child.isVisible) continue
            if (x > 0 && x + gap + child.measuredWidth > available) {
                y += lineHeight + gap
                x = 0
                lineHeight = 0
            }
            if (x > 0) x += gap
            val left = if (rtl) r - l - paddingRight - x - child.measuredWidth else paddingLeft + x
            child.layout(left, y, left + child.measuredWidth, y + child.measuredHeight)
            x += child.measuredWidth
            lineHeight = max(lineHeight, child.measuredHeight)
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
        TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics
    )
    private var label = ""
    private var count = ""
    private var bound = false

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, baseSize)
        typeface = Typeface.DEFAULT
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
        minHeight = context.chipDp(30)
        setPadding(context.chipDp(10), context.chipDp(5), context.chipDp(10), context.chipDp(5))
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

    fun bind(name: String, count: String, selected: Boolean) {
        if (bound && label == name && this.count == count && isSelected == selected) return
        bound = true
        label = name
        this.count = count
        isSelected = selected
        setTextSize(TypedValue.COMPLEX_UNIT_PX, baseSize)
        val fg = if (selected) selectedText else normalText
        setTextColor(fg)
        text = content(name, count)
        val shape = GradientDrawable().apply {
            cornerRadius = context.chipDp(16).toFloat()
            setColor(if (selected) primary else normalBackground)
            setStroke(
                max(1, context.chipDp(1)),
                if (selected) primary else ColorUtils.setAlphaComponent(normalText, 35)
            )
        }
        background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 40)), shape, null
        )
        contentDescription = if (count.isEmpty()) name else name + ", " + count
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
        val words = (label + " " + count).split(Regex("\\s+"))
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

internal fun showGenreChips(
    activity: Activity,
    title: CharSequence,
    genres: List<String>,
    checked: BooleanArray,
    onSave: () -> Unit,
) {
    val flow = CategoryFlow(activity)
    val pad = activity.chipDp(16)
    flow.setPadding(pad, activity.chipDp(10), pad, activity.chipDp(6))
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
